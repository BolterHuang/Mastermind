package com.mastermind.dashboard.ui

import android.annotation.SuppressLint
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.mastermind.dashboard.BuildConfig
import com.mastermind.dashboard.MastermindApp
import com.mastermind.dashboard.data.model.ProviderKind
import com.mastermind.dashboard.data.model.Region
import com.mastermind.dashboard.data.model.StoredCredentials
import com.mastermind.dashboard.data.remote.HttpClient
import com.mastermind.dashboard.data.remote.asStringOrNull
import com.mastermind.dashboard.data.remote.field
import com.mastermind.dashboard.data.remote.jsonObj
import com.mastermind.dashboard.data.remote.parseJsonObjectOrNull
import com.mastermind.dashboard.data.remote.str
import com.mastermind.dashboard.data.remote.provider.DeepSeekAdapter
import com.mastermind.dashboard.data.remote.provider.QoderAdapter
import com.mastermind.dashboard.data.remote.provider.KimiAdapter
import com.mastermind.dashboard.data.remote.provider.TraeAdapter
import com.mastermind.dashboard.data.remote.provider.TraeAuthManager
import com.mastermind.dashboard.data.remote.provider.TraeLoopbackServer
import com.mastermind.dashboard.data.remote.provider.TraeParser
import com.mastermind.dashboard.ui.theme.AppColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.SmallTopAppBar
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Back
import top.yukonga.miuix.kmp.icon.extended.Share
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlin.coroutines.resume

/** 去掉 Android WebView 特征 "; wv" 与 "Version/x.y" 的标准 Chrome 手机 UA，避免被站点风控判为内嵌爬虫白屏。 */
internal fun cleanMobileUserAgent(raw: String): String =
    raw.replace("; wv", "").replace(Regex("Version/[0-9.]+\\s*"), "")

/** 合并多个域名的 Cookie 字符串并按名称去重，避免同名 Cookie 冲突导致服务端鉴权失败。 */
private fun mergeCookieStrings(vararg sources: String): String {
    val map = LinkedHashMap<String, String>()
    for (src in sources) {
        for (part in src.split(';')) {
            val trimmed = part.trim()
            val eq = trimmed.indexOf('=')
            if (eq <= 0) continue
            val name = trimmed.substring(0, eq).trim()
            if (!map.containsKey(name)) map[name] = trimmed
        }
    }
    return map.values.joinToString("; ")
}

private fun isTraeLoopbackUrl(url: String): Boolean {
    val l = url.lowercase()
    return l.startsWith("http://127.0.0.1") || l.startsWith("https://127.0.0.1") ||
        l.startsWith("http://localhost") || l.startsWith("https://localhost")
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun AuthWebViewScreen(
    kindName: String,
    accountId: String,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val kind = remember(kindName) { runCatching { ProviderKind.valueOf(kindName) }.getOrDefault(ProviderKind.WORKBUDDY) }
    val account = AuthFlow.draftAccount?.takeIf { it.id == accountId }

    val cleanUa = remember { cleanMobileUserAgent(WebSettings.getDefaultUserAgent(context)) }

    var webView by remember { mutableStateOf<WebView?>(null) }
    var status by remember { mutableStateOf("正在加载页面…") }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var progress by remember { mutableIntStateOf(0) }
    var isLoading by remember { mutableStateOf(true) }
    var lastGoodUrl by remember { mutableStateOf("") }
    var manualText by remember { mutableStateOf("") }
    var showManual by remember { mutableStateOf(false) }
    var useBrowserMode by remember { mutableStateOf(true) } // 仅 Trae 使用：默认走系统浏览器授权，最稳定

    // Trae 本地回环回调与 PKCE 会话（App 内 WebView 与系统浏览器两种模式共用同一回调地址与 PKCE 参数）
    val loopbackHolder = remember { arrayOfNulls<TraeLoopbackServer>(1) }
    var traeSession by remember { mutableStateOf<TraeAuthManager.AuthorizationSession?>(null) }
    var traeCallbackHandled by remember { mutableStateOf(false) }

    val startUrl = remember(kind, account) {
        when (kind) {
            // WorkBuddy 直达登录入口，跳过官网首页与 /app 的重型脚本初始化（否则白屏空等 20 秒）
            ProviderKind.WORKBUDDY -> "https://www.workbuddy.cn/login/?platform=agents&state=0&redirect_uri=https%3A%2F%2Fwww.workbuddy.cn%2Fapp"
            ProviderKind.DEEPSEEK -> "https://platform.deepseek.com/sign_in"
            ProviderKind.KIMI -> KimiAdapter.loginUrl(account?.region ?: Region.CN)
            ProviderKind.RELAY_SUB2API -> {
                val base = HttpClient.normalizeBaseUrl(account?.config?.baseUrl ?: "")
                if (base.isBlank()) "" else "$base/dashboard"
            }
            ProviderKind.TRAE -> {
                val cb = "http://127.0.0.1:18080/authorize"
                TraeAuthManager.createSession(
                    deviceIdRaw = account?.config?.deviceId.orEmpty(),
                    callbackUrl = cb,
                    clientIdRaw = account?.config?.clientId.orEmpty(),
                    versionRaw = account?.config?.clientVersion.orEmpty(),
                ).authorizeUrl
            }
            ProviderKind.QODER -> QoderAdapter.patGuideUrl(account?.region ?: Region.CN)
            else -> account?.config?.webUrl.orEmpty()
        }
    }

    fun currentStartUrl(): String {
        if (kind == ProviderKind.TRAE) {
            traeSession?.authorizeUrl?.let { return it }
        }
        return startUrl
    }

    fun openExternal(url: String) {
        if (url.isBlank()) return
        runCatching {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
            intent.addCategory(Intent.CATEGORY_BROWSABLE)
            context.startActivity(intent)
        }.onFailure {
            error = "未能打开系统浏览器：${it.message ?: "无可用浏览器"}"
        }
    }

    fun openAuthInSystemBrowser() {
        val url = currentStartUrl()
        if (url.isBlank()) return
        openExternal(url)
    }

    /** 只清理本机 WebView 的 Cookie 与存储，绝不调用服务端退出/吊销接口，因此不会作废已保存的其他账号令牌（DeepSeek / Kimi 共用）。 */
    fun clearLocalWebSession(target: WebView? = webView) {
        runCatching { target?.stopLoading() }
        runCatching {
            val cm = CookieManager.getInstance()
            cm.removeAllCookies(null)
            cm.flush()
        }
        runCatching { WebStorage.getInstance().deleteAllData() }
        runCatching { target?.clearCache(true) }
    }

    fun saveAndBack(creds: StoredCredentials, message: String) {
        MastermindApp.repository.credStore.put(accountId, creds)
        AuthFlow.draftCredentials = creds
        AuthFlow.post(AuthResult(accountId, creds, message))
        status = message
        error = null
        onBack()
    }

    fun readClipboardText(): String {
        return runCatching {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val clip = cm.primaryClip
            if (clip != null && clip.itemCount > 0) clip.getItemAt(0).coerceToText(context)?.toString().orEmpty() else ""
        }.getOrDefault("")
    }

    // Trae 统一回调处理（来源可以是：WebView 拦截、本地 HTTP 服务器、手动粘贴链接）
    suspend fun handleTraeCallbackInner(rawUrl: String, isExternal: Boolean) {
        if (kind != ProviderKind.TRAE || traeCallbackHandled || busy) return
        if (rawUrl.isBlank()) return
        busy = true
        error = null
        status = "收到授权回调，正在验证登录态…"
        try {
            val info = TraeAuthManager.parseCallback(rawUrl)
            val base = AuthFlow.draftCredentials
            if (info.authCode.isNotBlank()) {
                val sess = traeSession
                if (sess == null) {
                    error = "授权会话已失效，请关闭本页重新发起 Trae 登录"
                    busy = false
                    return
                }
                status = "已收到授权码，正在用 PKCE 换取 Token…"
                val (exchanged, errMsg) = TraeAuthManager.exchangeAuthCode(sess, info.authCode, info.host)
                if (exchanged != null) {
                    traeCallbackHandled = true
                    val finalCreds = exchanged.copy(
                        userId = info.userId.ifBlank { exchanged.userId },
                        deviceId = base.deviceId.ifBlank { sess.deviceId },
                        apiKey = base.apiKey,
                    )
                    loopbackHolder[0]?.stop()
                    saveAndBack(finalCreds, "已用授权码换取 Trae 登录 Token")
                    return
                } else {
                    error = "授权码换 Token 失败：${errMsg ?: "未知原因"}。可重新登录，或点「粘贴回调链接」重试"
                }
            } else if (info.hasDirectToken) {
                traeCallbackHandled = true
                val token = info.accessToken.ifBlank { base.accessToken }
                val refresh = info.refreshToken.ifBlank { base.refreshToken }
                val expMs = when {
                    info.expiresAtMs > 0 -> info.expiresAtMs
                    token.isNotBlank() -> System.currentTimeMillis() + 6 * 3600_000L
                    else -> base.expiresAt
                }
                val finalCreds = base.copy(
                    accessToken = token,
                    refreshToken = refresh,
                    expiresAt = expMs,
                    userId = info.userId.ifBlank { base.userId },
                    tokenHost = info.host.ifBlank { base.tokenHost },
                    clientId = traeSession?.clientId ?: TraeAuthManager.CLIENT_ID,
                    deviceId = base.deviceId.ifBlank { traeSession?.deviceId.orEmpty() },
                )
                loopbackHolder[0]?.stop()
                saveAndBack(finalCreds, "已获取 Trae 登录凭据（Token 已加密保存）")
                return
            } else {
                val keys = info.paramKeys.joinToString(", ").take(120)
                error = "回调中未识别到 Token 或授权码（参数：$keys）。请确认复制了浏览器地址栏的完整回调链接"
            }
        } catch (e: Exception) {
            error = "处理授权回调失败：${e.message ?: e.javaClass.simpleName}"
        } finally {
            busy = false
        }
    }

    suspend fun traeCallbackEvent(triggerUrl: String, isExternal: Boolean) {
        handleTraeCallbackInner(triggerUrl, isExternal)
    }

    // Trae 启动本地回调服务器并创建正式会话（回调 URL 指向真实监听端口）
    LaunchedEffect(kind) {
        if (kind != ProviderKind.TRAE) return@LaunchedEffect
        val server = TraeLoopbackServer()
        loopbackHolder[0] = server
        val cbUrl = try {
            server.start { hitUrl ->
                scope.launch(Dispatchers.Main) {
                    traeCallbackEvent(triggerUrl = hitUrl, isExternal = true)
                }
            }
        } catch (e: Exception) {
            "http://127.0.0.1:18080/authorize"
        }
        traeSession = TraeAuthManager.createSession(
            deviceIdRaw = account?.config?.deviceId.orEmpty(),
            callbackUrl = cbUrl,
            clientIdRaw = account?.config?.clientId.orEmpty(),
            versionRaw = account?.config?.clientVersion.orEmpty(),
        )
        status = "本地回调监听已就绪（$cbUrl）"
    }

    suspend fun evalJs(js: String): String {
        val view = webView ?: return ""
        return withContext(Dispatchers.Main) {
            suspendCancellableCoroutine { cont ->
                view.evaluateJavascript(js) { raw ->
                    if (cont.isActive) cont.resume(raw ?: "")
                }
            }
        }
    }

    fun decodeJsString(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed == "null") return ""
        return runCatching {
            val el = com.mastermind.dashboard.data.remote.AppJson.parseToJsonElement(trimmed)
            (el as? JsonPrimitive)?.content ?: trimmed
        }.getOrDefault(trimmed)
    }

    fun completeManualPaste() {
        val input = manualText.trim()
        if (input.isBlank()) {
            error = "请先粘贴内容再保存"
            return
        }
        val base = AuthFlow.draftCredentials
        when (kind) {
            ProviderKind.WORKBUDDY -> {
                val cookie = input.removePrefix("Cookie:").removePrefix("cookie:").trim().replace("\n", "").replace("\r", "")
                saveAndBack(base.copy(cookie = cookie, userAgent = cleanUa), "已保存粘贴的 WorkBuddy Cookie")
            }
            ProviderKind.DEEPSEEK -> {
                var token = input
                if (token.startsWith("{")) {
                    val obj = token.parseJsonObjectOrNull()
                    token = obj?.field("value")?.asStringOrNull() ?: obj?.field("token")?.asStringOrNull() ?: token
                }
                token = token.trim().trim('"').removePrefix("Bearer ").trim()
                saveAndBack(base.copy(webToken = token, userAgent = cleanUa), "已保存粘贴的 DeepSeek 网页令牌")
            }
            ProviderKind.QODER -> {
                val pat = input.trim().trim('"').removePrefix("Bearer ").trim()
                saveAndBack(base.copy(pat = pat), "已保存粘贴的 Qoder PAT，返回编辑页后可测试连接")
            }
            ProviderKind.KIMI -> {
                var token = input.trim()
                var refresh = base.refreshToken
                if (token.startsWith("{")) {
                    val obj = token.parseJsonObjectOrNull()
                    token = obj?.str("t") ?: obj?.str("token") ?: obj?.str("access_token") ?: token
                    refresh = obj?.str("r") ?: obj?.str("rtoken") ?: obj?.str("refresh_token") ?: refresh
                }
                token = token.trim().trim('"').removePrefix("Bearer ").trim()
                if (token.isBlank()) {
                    error = "粘贴的 token 为空，请重新粘贴"
                    return
                }
                saveAndBack(base.copy(accessToken = token, refreshToken = refresh, userAgent = cleanUa), "已保存粘贴的 Kimi 用量令牌")
            }
            ProviderKind.RELAY_SUB2API -> {
                saveAndBack(base.copy(accessToken = input.removePrefix("Bearer ").trim()), "已保存粘贴的站点访问令牌")
            }
            ProviderKind.TRAE -> {
                scope.launch { traeCallbackEvent(input, isExternal = false) }
            }
            else -> Unit
        }
    }

    fun onCompleteClick() {
        if (busy) return
        error = null
        when (kind) {
            ProviderKind.QODER -> {
                val target = manualText.trim().ifBlank { readClipboardText().trim() }
                if (target.length >= 10 && !target.startsWith("http") && '\n' !in target) {
                    manualText = target
                    completeManualPaste()
                } else {
                    error = "剪贴板里还没有识别到 PAT：请先复制 PAT，或点「手动粘贴」粘贴进来再保存"
                }
            }
            ProviderKind.TRAE -> {
                if (manualText.isNotBlank()) {
                    completeManualPaste()
                    return
                }
                status = "请在页面完成登录授权，回调会自动识别；若已复制回调链接可直接粘贴"
                if (useBrowserMode) openAuthInSystemBrowser()
            }
            ProviderKind.WORKBUDDY, ProviderKind.DEEPSEEK, ProviderKind.RELAY_SUB2API, ProviderKind.KIMI -> {
                busy = true
                scope.launch {
                    try {
                        when (kind) {
                            ProviderKind.WORKBUDDY -> {
                                val cm = CookieManager.getInstance()
                                val cookie = mergeCookieStrings(
                                    cm.getCookie("https://www.workbuddy.cn").orEmpty(),
                                    cm.getCookie("https://workbuddy.cn").orEmpty(),
                                    cm.getCookie("https://www.workbuddy.cn/app").orEmpty(),
                                )
                                if (cookie.isBlank()) {
                                    error = "未读取到登录 Cookie，请确认页面已登录成功（也可手动粘贴 Cookie）"
                                } else {
                                    val ua = withContext(Dispatchers.Main) { webView?.settings?.userAgentString ?: cleanUa }
                                    saveAndBack(AuthFlow.draftCredentials.copy(cookie = cookie, userAgent = ua), "已获取 WorkBuddy 登录 Cookie")
                                }
                            }
                            ProviderKind.DEEPSEEK -> {
                                val js = "(function(){function g(k){try{return localStorage.getItem(k)||''}catch(e){return ''}}" +
                                    "var raw=g('userToken'),tok='';try{var p=JSON.parse(raw);" +
                                    "if(p&&typeof p==='object'){tok=p.value||p.token||''}else if(typeof p==='string'){tok=p}else{tok=raw}}catch(e){tok=raw}" +
                                    "var dev=g('deepseek-device-id:platform');try{var dp=JSON.parse(dev);if(dp&&typeof dp==='object'&&dp.value){dev=dp.value}}catch(e){}" +
                                    "return JSON.stringify({t:String(tok||''),d:String(dev||'')})})()"
                                val raw = evalJs(js)
                                val inner = decodeJsString(raw)
                                val obj = inner.parseJsonObjectOrNull()
                                val token = DeepSeekAdapter.cleanWebToken(obj?.str("t")?.orEmpty() ?: inner)
                                val deviceId = obj?.str("d")?.trim().orEmpty()
                                val ua = withContext(Dispatchers.Main) { webView?.settings?.userAgentString ?: cleanUa }
                                if (token.isBlank()) {
                                    error = "未找到 userToken，请确认已在 platform.deepseek.com 登录成功后再点完成登录（也可手动粘贴）"
                                } else {
                                    val cm = CookieManager.getInstance()
                                    val cookie = mergeCookieStrings(
                                        cm.getCookie("https://platform.deepseek.com").orEmpty(),
                                        cm.getCookie("https://deepseek.com").orEmpty(),
                                    )
                                    val base = AuthFlow.draftCredentials
                                    val finalCreds = base.copy(
                                        webToken = token,
                                        cookie = cookie.ifBlank { base.cookie },
                                        deviceId = deviceId.ifBlank { base.deviceId },
                                        userAgent = ua,
                                    )
                                    // 提取完成后立即清掉本机登录会话，避免 WebView 后台脚本或后续切号触发服务端退出而吊销此 token
                                    clearLocalWebSession()
                                    saveAndBack(finalCreds, "已获取 DeepSeek 网页用量令牌（已与其他账号会话隔离）")
                                }
                            }
                            ProviderKind.KIMI -> {
                                val js = "(function(){function g(k){try{var v=localStorage.getItem(k)||'';try{if(v.charAt(0)==='\\\"'){v=JSON.parse(v)}}catch(e){}return v}catch(e){return ''}}" +
                                    "return JSON.stringify({t:g('token'),r:g('rtoken')})})()"
                                val raw = evalJs(js)
                                val inner = decodeJsString(raw)
                                val obj = inner.parseJsonObjectOrNull()
                                val token = obj?.str("t")?.trim().orEmpty().trim('"')
                                val refresh = obj?.str("r")?.trim().orEmpty().trim('"')
                                if (token.isBlank()) {
                                    error = "未找到登录令牌（token）：请确认已在 Kimi 开放平台登录成功，并等页面跳转回控制台后再点「完成登录」（也可手动粘贴）"
                                } else {
                                    val ua = withContext(Dispatchers.Main) { webView?.settings?.userAgentString ?: cleanUa }
                                    val base = AuthFlow.draftCredentials
                                    val finalCreds = base.copy(
                                        accessToken = token,
                                        refreshToken = refresh.ifBlank { base.refreshToken },
                                        userAgent = ua,
                                    )
                                    // 与 DeepSeek 相同：提取后清掉本机 WebView 会话，避免后台续期或切号干扰已保存凭据
                                    clearLocalWebSession()
                                    saveAndBack(finalCreds, "已获取 Kimi 开放平台用量令牌（含自动续期凭据）")
                                }
                            }
                            ProviderKind.RELAY_SUB2API -> {
                                val js = "(function(){function c(k){var v=localStorage.getItem(k)||'';try{if(v.charAt(0)==='{'){var o=JSON.parse(v);v=o.value||o.access_token||o.token||o.refresh_token||''}else if(v.charAt(0)==='\\\"'){v=JSON.parse(v)}}catch(e){}return v||''}" +
                                    "return JSON.stringify({a:c('auth_token'),r:c('refresh_token'),e:localStorage.getItem('token_expires_at')||''})})()"
                                val raw = evalJs(js)
                                val inner = decodeJsString(raw)
                                val obj = inner.parseJsonObjectOrNull()
                                fun cleanToken(v: String): String {
                                    var s = v.trim()
                                    if (s.startsWith("\"") && s.endsWith("\"") && s.length >= 2) s = s.substring(1, s.length - 1)
                                    if (s.startsWith("{")) {
                                        s = s.parseJsonObjectOrNull()?.let { o ->
                                            o.field("value")?.toString()?.trim('"')
                                                ?: o.field("access_token")?.toString()?.trim('"')
                                                ?: o.field("token")?.toString()?.trim('"')
                                                ?: ""
                                        }.orEmpty()
                                    }
                                    return s.removePrefix("Bearer ").trim()
                                }
                                val access = cleanToken(obj?.field("a")?.toString()?.trim('"').orEmpty())
                                val refresh = cleanToken(obj?.field("r")?.toString()?.trim('"').orEmpty())
                                val expRaw = obj?.field("e")?.toString()?.trim('"').orEmpty().toLongOrNull()
                                if (access.isBlank()) {
                                    error = "未找到登录态（auth_token），请确认已完成站点登录"
                                } else {
                                    val expires = when {
                                        expRaw == null -> 0L
                                        expRaw > 100_000_000_000L -> expRaw
                                        else -> expRaw * 1000L
                                    }
                                    saveAndBack(AuthFlow.draftCredentials.copy(accessToken = access, refreshToken = refresh, expiresAt = expires), "已获取站点登录会话")
                                }
                            }
                            else -> Unit
                        }
                    } catch (e: Exception) {
                        error = "读取登录态失败：${e.message ?: e.javaClass.simpleName}"
                    } finally {
                        busy = false
                    }
                }
            }
            else -> onBack()
        }
    }

    BackHandler {
        val view = webView
        if (!useBrowserMode || kind != ProviderKind.TRAE) {
            if (view != null && view.canGoBack()) view.goBack() else onBack()
        } else {
            onBack()
        }
    }

    // about:blank 看门狗：部分页面 window.open('about:blank') 会把主 WebView 洗成纯白空页，这里自动恢复
    LaunchedEffect(kind, useBrowserMode) {
        while (true) {
            delay(2500)
            val wv = webView ?: continue
            if (kind == ProviderKind.TRAE && useBrowserMode) continue
            val cur = wv.url
            if (cur.isNullOrBlank() || cur == "about:blank") {
                if (wv.canGoBack()) {
                    wv.goBack()
                } else {
                    val fallback = lastGoodUrl.ifBlank { currentStartUrl() }
                    if (fallback.isNotBlank()) wv.loadUrl(fallback)
                }
            }
        }
    }

    DisposableEffect(kind) {
        onDispose {
            loopbackHolder[0]?.stop()
            loopbackHolder[0] = null
            if (kind == ProviderKind.DEEPSEEK || kind == ProviderKind.KIMI) {
                clearLocalWebSession()
            }
            runCatching { webView?.destroy() }
            webView = null
        }
    }

    Column(
        modifier = Modifier.fillMaxSize().background(MiuixTheme.colorScheme.surface),
        verticalArrangement = Arrangement.Top,
    ) {
        SmallTopAppBar(
            title = "登录授权 · ${kind.displayName.take(14)}",
            navigationIcon = {
                IconButton(onClick = onBack) {
                    Icon(MiuixIcons.Back, contentDescription = "返回")
                }
            },
            actions = {
                TextButton(text = "重载", onClick = {
                    error = null
                    val target = if (kind == ProviderKind.TRAE) currentStartUrl() else (lastGoodUrl.ifBlank { currentStartUrl() })
                    webView?.loadUrl(target)
                    isLoading = true
                    progress = 5
                })
                IconButton(onClick = { openAuthInSystemBrowser() }) {
                    Icon(MiuixIcons.Share, contentDescription = "浏览器打开")
                }
            },
        )


        Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
        if (kind == ProviderKind.TRAE && useBrowserMode) {
            Column(
                modifier = Modifier.fillMaxSize().padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Card(insideMargin = PaddingValues(18.dp)) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("推荐：用系统浏览器完成 Trae 授权", style = MiuixTheme.textStyles.title4, color = MiuixTheme.colorScheme.onSurface)
                        Text(
                            "1. 点击下方「打开浏览器登录 Trae」按钮，在浏览器中用豆包/飞书一键登录或手机号验证码登录。\n" +
                                "2. 登录授权成功后，浏览器会跳回 Mastermind，凭据自动加密保存。\n" +
                                "3. 若浏览器停在「无法访问 127.0.0.1」，别慌——授权其实已经成功了！复制浏览器地址栏里的完整网址，回到本页点下方「粘贴回调链接」粘贴即可自动提取登录态。",
                            style = MiuixTheme.textStyles.body2,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                }
                Button(
                    onClick = { openAuthInSystemBrowser() },
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColorsPrimary(),
                    enabled = !busy,
                ) {
                    Text(if (busy) "正在处理…" else "打开浏览器登录 Trae")
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    TextButton(
                        text = "粘贴回调链接",
                        onClick = {
                            showManual = true
                            val clip = readClipboardText().trim()
                            if (clip.isNotBlank()) manualText = clip
                        },
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        text = "改用 App 内登录",
                        onClick = {
                            useBrowserMode = false
                            isLoading = true
                            progress = 5
                        },
                        modifier = Modifier.weight(1f),
                    )
                }
                if (busy) {
                    Text("正在处理回调，请稍候…", color = AppColors.Good, style = MiuixTheme.textStyles.body2)
                }
            }
        } else if (startUrl.isBlank()) {
            Text(
                "缺少站点地址：请先在编辑页填写站点根地址（https://…）后再登录",
                modifier = Modifier.padding(24.dp),
                color = AppColors.Warn,
            )
        } else {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    WebView.setWebContentsDebuggingEnabled(BuildConfig.DEBUG)
                    // 外层套 FrameLayout，避免 Compose AndroidViewHolder 直接 measure WebView 导致内部视口 vh/% 高度算成 0
                    val frame = FrameLayout(ctx)
                    val wvInstance = WebView(ctx)
                    frame.addView(
                        wvInstance,
                        FrameLayout.LayoutParams(
                            android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                            android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                        ),
                    )
                    wvInstance.apply {
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.databaseEnabled = true
                        settings.loadWithOverviewMode = true
                        settings.useWideViewPort = true
                        settings.mediaPlaybackRequiresUserGesture = false
                        settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                        // 单窗口模式：target="_blank" 链接（如 WorkBuddy「在线使用」）在当前 WebView 直接打开，
                        // 不会弹出新 Activity，也不会因未实现 onCreateWindow 导致点击无反应。
                        settings.setSupportMultipleWindows(false)
                        settings.javaScriptCanOpenWindowsAutomatically = false
                        settings.userAgentString = cleanUa
                        val webViewSelf = this
                        CookieManager.getInstance().apply {
                            setAcceptCookie(true)
                            setAcceptThirdPartyCookies(webViewSelf, true)
                        }
                        webChromeClient = object : WebChromeClient() {
                            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                progress = newProgress
                                if (newProgress in 1..99) isLoading = true else isLoading = false
                            }
                        }
                        webViewClient = object : WebViewClient() {
                            private fun protectWindowOpen(view: WebView?) {
                                view?.evaluateJavascript(
                                    "(function(){try{if(window.__mmOpenHook)return;window.__mmOpenHook=1;" +
                                        "var fw={closed:false,close:function(){},focus:function(){},blur:function(){},postMessage:function(){}};" +
                                        "window.open=function(u,n,s){try{var t=u?String(u):'';" +
                                        "if(t&&t!=='about:blank'&&t.indexOf('javascript:')!==0){var a=new URL(t,location.href).href;" +
                                        "if(a.indexOf('http://')===0||a.indexOf('https://')===0)setTimeout(function(){location.href=a;},30);}}catch(e){}return fw;};" +
                                        "}catch(e){}})();"
                                ) {}
                            }

                            override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                                super.onPageStarted(view, url, favicon)
                                isLoading = true
                                protectWindowOpen(view)
                                if (!url.isNullOrBlank() && url.startsWith("http") && !isTraeLoopbackUrl(url)) {
                                    lastGoodUrl = url
                                }
                                if (kind == ProviderKind.TRAE && url != null && isTraeLoopbackUrl(url)) {
                                    Handler(Looper.getMainLooper()).post {
                                        scope.launch { traeCallbackEvent(url, isExternal = false) }
                                    }
                                }
                            }

                            override fun onPageFinished(view: WebView?, url: String?) {
                                super.onPageFinished(view, url)
                                isLoading = false
                                progress = 100
                                protectWindowOpen(view)
                                if (!url.isNullOrBlank() && url != "about:blank") lastGoodUrl = url
                                status = when {
                                    kind == ProviderKind.TRAE -> "页面已加载，完成登录授权后会自动处理回调"
                                    kind == ProviderKind.WORKBUDDY -> "登录页已加载（推荐「手机号」登录）；完成后点「完成登录」"
                                    kind == ProviderKind.DEEPSEEK -> "DeepSeek 登录页已加载，登录后点「完成登录」"
                                    kind == ProviderKind.KIMI -> "Kimi 登录页已加载，登录并进入控制台后点「完成登录」"
                                    else -> "页面已加载，登录后点击下方按钮"
                                }
                            }

                            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                                val url = request?.url?.toString() ?: return false
                                if (kind == ProviderKind.TRAE && isTraeLoopbackUrl(url)) {
                                    Handler(Looper.getMainLooper()).post {
                                        scope.launch { traeCallbackEvent(url, isExternal = false) }
                                    }
                                    return true
                                }
                                if (!url.startsWith("http://") && !url.startsWith("https://")) {
                                    // 微信/支付宝/QQ 等 App 跳转链接：交给系统拉起对应 App，绝不让 WebView 显示 ERR_UNKNOWN_URL_SCHEME 白屏错误页
                                    runCatching {
                                        val intent = if (url.startsWith("intent://")) {
                                            Intent.parseUri(url, Intent.URI_INTENT_SCHEME)
                                        } else {
                                            Intent(Intent.ACTION_VIEW, Uri.parse(url))
                                        }
                                        intent.addCategory(Intent.CATEGORY_BROWSABLE)
                                        view?.context?.startActivity(intent)
                                    }
                                    return true
                                }
                                return false
                            }

                            override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                                val url = request?.url?.toString()
                                if (kind == ProviderKind.TRAE && url != null && isTraeLoopbackUrl(url)) {
                                    if (request.isForMainFrame) {
                                        view?.post {
                                            scope.launch { traeCallbackEvent(url, isExternal = false) }
                                        }
                                    }
                                    val html = "<html><body style='font-family:sans-serif;padding:24px'>授权已接收，正在返回 Mastermind…</body></html>"
                                    return WebResourceResponse("text/html", "utf-8", html.byteInputStream(Charsets.UTF_8))
                                }
                                return super.shouldInterceptRequest(view, request)
                            }

                            override fun onReceivedError(view: WebView?, request: WebResourceRequest?, webError: WebResourceError?) {
                                super.onReceivedError(view, request, webError)
                                if (request?.isForMainFrame == true) {
                                    val desc = webError?.description?.toString().orEmpty()
                                    if (!desc.contains("ERR_ABORTED")) {
                                        error = "页面加载出错（${webError?.errorCode ?: ""}）：$desc。可点右上角「浏览器打开」改用系统浏览器登录。"
                                    }
                                }
                            }
                        }
                        val initial = when {
                            kind == ProviderKind.TRAE -> currentStartUrl()
                            else -> startUrl
                        }
                            if (kind == ProviderKind.DEEPSEEK || kind == ProviderKind.KIMI) {
                                // 先清空上次登录残留的 Cookie/localStorage 再加载登录页，避免自动沿用上一账号会话或误拿旧 token
                                clearLocalWebSession(this)
                            }
                            lastGoodUrl = initial
                            loadUrl(initial)
                            webView = this
                        }
                        frame
                    },
                )
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(MiuixTheme.colorScheme.surface)
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            error?.let {
                Card(
                    insideMargin = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    Text(it, color = AppColors.Danger, style = MiuixTheme.textStyles.footnote1)
                }
            } ?: run {
                Text(
                    status,
                    style = MiuixTheme.textStyles.footnote2,
                    color = MiuixTheme.colorScheme.onBackgroundVariant,
                    maxLines = 2,
                )
            }

            // 加载进度细条
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(3.dp)
                    .background(MiuixTheme.colorScheme.secondaryContainer, RoundedCornerShape(2.dp)),
            ) {
                if (isLoading || progress in 1..99) {
                    val frac = (if (progress <= 0) 0.08f else progress / 100f).coerceIn(0.05f, 1f)
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(frac)
                            .height(3.dp)
                            .background(MiuixTheme.colorScheme.primary, RoundedCornerShape(2.dp)),
                    )
                }
            }

            if (kind != ProviderKind.TRAE || !useBrowserMode) {
                val hint = when (kind) {
                    ProviderKind.TRAE -> "在下方完成登录；授权完成后会自动识别回调。卡住可切回「浏览器授权」。"
                    ProviderKind.QODER -> "登录生成 PAT 后复制：点「手动粘贴」粘贴；已复制好可直接点「保存 PAT」读剪贴板。"
                    ProviderKind.WORKBUDDY -> "推荐点页面「手机号」验证码登录。首次加载请稍候，登录成功后点「完成登录」。"
                    ProviderKind.DEEPSEEK -> "手机号验证码或密码登录后，点「完成登录」自动提取用量令牌。"
                    ProviderKind.KIMI -> "手机号验证码登录后，等页面跳回控制台再点「完成登录」自动读取令牌。"
                    else -> "登录完成后点「完成登录」，App 自动读取登录态并加密保存。"
                }
                Text(hint, style = MiuixTheme.textStyles.footnote2, color = MiuixTheme.colorScheme.onBackgroundVariant, maxLines = 2)
            }

            if (kind == ProviderKind.TRAE) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        onClick = {
                            useBrowserMode = true
                            openAuthInSystemBrowser()
                        },
                        modifier = Modifier.weight(1f),
                        colors = if (useBrowserMode) ButtonDefaults.buttonColorsPrimary() else ButtonDefaults.buttonColors(),
                        enabled = !busy,
                    ) {
                        Text("浏览器授权")
                    }
                    Button(
                        onClick = {
                            useBrowserMode = false
                            isLoading = true
                            progress = 5
                        },
                        modifier = Modifier.weight(1f),
                        colors = if (!useBrowserMode) ButtonDefaults.buttonColorsPrimary() else ButtonDefaults.buttonColors(),
                        enabled = !busy,
                    ) {
                        Text("App 内授权")
                    }
                }
            }

            if (showManual) {
                MiuixInput(
                    label = when (kind) {
                        ProviderKind.WORKBUDDY -> "粘贴 WorkBuddy Cookie"
                        ProviderKind.DEEPSEEK -> "粘贴 userToken（支持直接粘贴 JSON）"
                        ProviderKind.KIMI -> "粘贴开放平台 token（或含 token/rtoken 的 JSON）"
                        ProviderKind.QODER -> "粘贴 Qoder PAT"
                        ProviderKind.TRAE -> "粘贴回调链接（http://127.0.0.1:…/authorize?…）或 userJwt JSON"
                        ProviderKind.RELAY_SUB2API -> "粘贴站点 auth_token"
                        else -> "手动粘贴凭据"
                    },
                    value = manualText,
                    onValueChange = { manualText = it },
                    placeholder = when (kind) {
                        ProviderKind.TRAE -> "http://127.0.0.1:…/authorize?userJwt=…"
                        ProviderKind.QODER -> "pt-… 或直接粘贴整串 PAT"
                        else -> "粘贴后点击下方保存按钮"
                    },
                    singleLine = false,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    TextButton(
                        text = "读剪贴板",
                        onClick = {
                            val c = readClipboardText().trim()
                            if (c.isNotBlank()) {
                                manualText = c
                                error = null
                            } else {
                                error = "剪贴板为空"
                            }
                        },
                        modifier = Modifier.weight(1f),
                    )
                    Button(
                            onClick = { completeManualPaste() },
                            modifier = Modifier.weight(2f),
                        enabled = !busy,
                        colors = ButtonDefaults.buttonColorsPrimary(),
                    ) {
                        Text(if (kind == ProviderKind.TRAE) "解析回调并保存" else "保存凭据并返回")
                    }
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(text = "取消", onClick = onBack, modifier = Modifier.weight(0.8f), enabled = !busy)
                if (kind != ProviderKind.TRAE || showManual) {
                    TextButton(
                        text = if (showManual) "收起输入" else "手动粘贴",
                        onClick = { showManual = !showManual },
                        modifier = Modifier.weight(1.2f),
                        enabled = !busy,
                    )
                    Button(
                        onClick = { onCompleteClick() },
                        modifier = Modifier.weight(1.2f),
                        enabled = !busy,
                        colors = if (kind != ProviderKind.TRAE) ButtonDefaults.buttonColorsPrimary() else ButtonDefaults.buttonColors(),
                    ) {
                        Text(
                            when (kind) {
                                ProviderKind.QODER -> if (busy) "读取中…" else "保存 PAT"
                                else -> if (busy) "读取中…" else "完成登录"
                            },
                        )
                    }
                }
            }
        }
    }
}
