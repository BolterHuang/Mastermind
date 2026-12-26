package com.mastermind.dashboard.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.mastermind.dashboard.BuildConfig
import com.mastermind.dashboard.MastermindApp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data class UpToDate(val latestTag: String) : UpdateState
    data class Downloading(
        val version: String,
        val progress: Float,
        val receivedBytes: Long,
        val totalBytes: Long,
    ) : UpdateState
    data class ReadyToInstall(val version: String, val apkPath: String, val sizeBytes: Long) : UpdateState
    data class Failed(val message: String) : UpdateState
}

/**
 * 自动更新：通过 gh-proxy.com 加速访问 GitHub Releases，
 * 比对当前版本号与最新 release tag，发现新版自动下载 APK 并引导安装。
 */
object UpdateManager {
    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state: StateFlow<UpdateState> = _state.asStateFlow()

    private val metaClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .callTimeout(25, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    private val downloadClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    /**
     * 用户每次打开 App（MainActivity 回到前台）时调用：立即检测 GitHub 最新版本，发现新版自动下载。
     * 不做定时/后台检测；正在检测、下载中或已下载待安装时直接忽略，避免重复请求。
     */
    fun checkAutomatically(context: Context) {
        val cur = _state.value
        if (cur is UpdateState.Checking || cur is UpdateState.Downloading || cur is UpdateState.ReadyToInstall) return
        android.util.Log.i(TAG, "foreground-check start current=${BuildConfig.VERSION_NAME}")
        checkAndMaybeDownload(context.applicationContext)
    }

    /** 手动检查更新（设置页点击）；若已下载完成则由调用方走 install 或再次点击直接安装。 */
    fun checkNow(context: Context) {
        val ctx = context.applicationContext
        val cur = _state.value
        if (cur is UpdateState.Checking || cur is UpdateState.Downloading) return
        if (cur is UpdateState.ReadyToInstall) {
            install(ctx, cur.apkPath)
            return
        }
        checkAndMaybeDownload(ctx)
    }

    fun resetState() {
        _state.value = UpdateState.Idle
    }

    private fun checkAndMaybeDownload(context: Context) {
        val ctx = context.applicationContext
        _state.value = UpdateState.Checking
        MastermindApp.appScope.launch(Dispatchers.IO) {
            try {
                val releases = fetchReleases()
                val release = releases.firstOrNull { UpdateLogic.pickApkAsset(it) != null }
                if (release == null) {
                    _state.value = UpdateState.Failed("未找到可下载的安装包")
                    return@launch
                }
                if (!UpdateLogic.isNewerVersion(release.tag, BuildConfig.VERSION_NAME)) {
                    android.util.Log.i(TAG, "foreground-check result=up-to-date latest=${release.tag}")
                    _state.value = UpdateState.UpToDate(release.tag)
                    return@launch
                }
                val asset = UpdateLogic.pickApkAsset(release)!!
                val version = UpdateLogic.normalizeVersion(release.tag).ifBlank { "latest" }
                val cached = apkFileFor(ctx, version)
                // 上次已下载完成但进程被回收时直接复用，避免重复耗流量走代理下载
                val file = if (
                    cached.exists() && isZipApk(cached) &&
                    (asset.size <= 0L || cached.length() == asset.size)
                ) {
                    cached
                } else {
                    android.util.Log.i(TAG, "foreground-check newer=${release.tag} downloading")
                    downloadApk(ctx, version, asset)
                }
                android.util.Log.i(TAG, "foreground-check result=ready version=$version")
                _state.value = UpdateState.ReadyToInstall(version, file.absolutePath, file.length())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.i(TAG, "foreground-check result=failed ${e.message}")
                _state.value = UpdateState.Failed(e.message?.takeIf { it.isNotBlank() } ?: "检查更新失败")
            }
        }
    }

    private fun fetchReleases(): List<GitHubRelease> {
        val urls = listOf(
            UpdateLogic.PROXY_PREFIX + UpdateLogic.RELEASES_API,
            UpdateLogic.RELEASES_API,
        )
        var lastError: Exception? = null
        for (url in urls) {
            try {
                val req = Request.Builder()
                    .url(url)
                    .header("User-Agent", "Mastermind-Android/${BuildConfig.VERSION_NAME}")
                    .header("Accept", "application/vnd.github+json")
                    .build()
                metaClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) error("检查更新失败（HTTP ${resp.code}）")
                    val body = resp.body?.string() ?: error("响应为空")
                    val releases = UpdateLogic.parseReleases(body)
                    if (releases.isEmpty()) error("发布列表为空")
                    return releases
                }
            } catch (e: Exception) {
                lastError = e
            }
        }
        throw lastError ?: IllegalStateException("检查更新失败")
    }

    private fun apkFileFor(context: Context, version: String): File {
        val dir = File(context.cacheDir, "updates").apply { mkdirs() }
        val safeName = version.replace(Regex("[^A-Za-z0-9._-]"), "_")
        return File(dir, "Mastermind-$safeName.apk")
    }

    private fun downloadApk(context: Context, version: String, asset: ReleaseAsset): File {
        val dir = File(context.cacheDir, "updates").apply { mkdirs() }
        val safeName = version.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val outFile = File(dir, "Mastermind-$safeName.apk")
        val tmp = File(dir, "Mastermind-$safeName.apk.part")
        val urls = listOf(UpdateLogic.proxyUrl(asset.downloadUrl), asset.downloadUrl)
        var lastError: Exception? = null
        for (url in urls) {
            try {
                tmp.delete()
                val req = Request.Builder()
                    .url(url)
                    .header("User-Agent", "Mastermind-Android/${BuildConfig.VERSION_NAME}")
                    .header("Accept", "*/*")
                    .build()
                _state.value = UpdateState.Downloading(version, 0f, 0L, asset.size)
                downloadClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) error("下载失败（HTTP ${resp.code}）")
                    val body = resp.body ?: error("下载响应为空")
                    val total = body.contentLength().takeIf { it > 0 } ?: asset.size
                    var received = 0L
                    var lastUiAt = 0L
                    body.byteStream().use { input ->
                        tmp.outputStream().use { output ->
                            val buf = ByteArray(64 * 1024)
                            while (true) {
                                val n = input.read(buf)
                                if (n < 0) break
                                output.write(buf, 0, n)
                                received += n
                                val now = System.currentTimeMillis()
                                if (now - lastUiAt >= 150 || (total > 0 && received >= total)) {
                                    lastUiAt = now
                                    val p = if (total > 0) (received.toFloat() / total).coerceIn(0f, 1f) else 0f
                                    _state.value = UpdateState.Downloading(version, p, received, total)
                                }
                            }
                        }
                    }
                    if (received < MIN_APK_BYTES) error("安装包不完整（$received 字节）")
                    if (total > 0 && received != total) error("安装包大小不一致（$received/$total）")
                }
                if (!isZipApk(tmp)) error("下载内容不是有效 APK")
                if (outFile.exists()) outFile.delete()
                if (!tmp.renameTo(outFile)) {
                    tmp.copyTo(outFile, overwrite = true)
                    tmp.delete()
                }
                dir.listFiles()?.filter { it != outFile }?.forEach { runCatching { it.delete() } }
                return outFile
            } catch (e: Exception) {
                lastError = e
                tmp.delete()
            }
        }
        throw lastError ?: IllegalStateException("下载失败")
    }

    private fun isZipApk(file: File): Boolean {
        if (!file.exists() || file.length() < MIN_APK_BYTES) return false
        return runCatching {
            file.inputStream().use { input ->
                val head = ByteArray(2)
                input.read(head) == 2 && head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte()
            }
        }.getOrDefault(false)
    }

    /** 唤起系统安装器；未授予「安装未知应用」权限时跳到授权页并返回 false。 */
    fun install(context: Context, apkPath: String): Boolean {
        val ctx = context.applicationContext
        val file = File(apkPath)
        if (!file.exists() || !file.isFile) {
            _state.value = UpdateState.Failed("安装包不存在，请重新检查更新")
            return false
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !ctx.packageManager.canRequestPackageInstalls()) {
            runCatching {
                ctx.startActivity(
                    Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            }
            return false
        }
        return runCatching {
            val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", file)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            ctx.startActivity(intent)
            true
        }.getOrElse {
            _state.value = UpdateState.Failed("无法唤起安装器：${it.message ?: "未知错误"}")
            false
        }
    }

    /** 仅用于 debug 验证：无视版本比较，直接走 gh-proxy 下载最新 release 的 APK，返回结果描述。 */
    suspend fun debugDownloadLatestApk(context: Context): String {
        val releases = fetchReleases()
        val release = releases.firstOrNull { UpdateLogic.pickApkAsset(it) != null }
            ?: return "no_release"
        val asset = UpdateLogic.pickApkAsset(release)!!
        val version = "debug-${UpdateLogic.normalizeVersion(release.tag)}"
        val file = downloadApk(context.applicationContext, version, asset)
        _state.value = UpdateState.ReadyToInstall(version, file.absolutePath, file.length())
        return "tag=${release.tag} size=${file.length()} path=${file.absolutePath} sha256Ready=${file.length() == asset.size || asset.size == 0L}"
    }

    /** 仅用于 debug 验证：把已下载的 APK 直接置为「待安装」状态，用于检查安装弹窗与唤起安装器。 */
    fun debugSetReady(context: Context) {
        val file = File(File(context.applicationContext.cacheDir, "updates"), "Mastermind-debug-1.10.apk")
        if (!file.exists()) {
            _state.value = UpdateState.Failed("缺少测试安装包，请先执行 update_download")
            return
        }
        _state.value = UpdateState.ReadyToInstall("1.11.0-test", file.absolutePath, file.length())
    }

    fun debugLatestReleaseInfo(): String {
        return runCatching {
            val release = fetchReleases().firstOrNull { UpdateLogic.pickApkAsset(it) != null }
                ?: return "no_release"
            val asset = UpdateLogic.pickApkAsset(release)!!
            "tag=${release.tag} asset=${asset.name} size=${asset.size} newer=${UpdateLogic.isNewerVersion(release.tag, BuildConfig.VERSION_NAME)} current=${BuildConfig.VERSION_NAME}"
        }.getOrElse { "error=${it.message}" }
    }

    private const val MIN_APK_BYTES = 50_000L
    private const val TAG = "MastermindUpdate"
}
