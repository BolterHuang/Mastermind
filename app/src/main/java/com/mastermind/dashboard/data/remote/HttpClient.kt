package com.mastermind.dashboard.data.remote

import com.mastermind.dashboard.data.model.HeaderPair
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

data class HttpReply(
    val code: Int,
    val body: String,
    val contentType: String?,
    val finalUrl: String,
) {
    val isSuccessful: Boolean get() = code in 200..299
    val looksLikeHtml: Boolean
        get() = (contentType?.contains("html", ignoreCase = true) == true) ||
            body.trimStart().startsWith("<")
}

class HttpException(val code: Int, val reply: HttpReply, message: String) : IOException(message)

object HttpClient {
    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

    private val client: OkHttpClient = OkHttpClient.Builder()
        // 弱网/后台刚退出 Doze 首次 DNS+TLS 建连较慢，单请求超时适度放宽；整账号总预算在 QuotaRepository 控制
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .callTimeout(25, TimeUnit.SECONDS)
        // 安全红线：禁用自动重定向，手动只跟随同源重定向，防止凭据被 302 带到第三方
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    suspend fun execute(
        method: String,
        url: String,
        headers: List<HeaderPair> = emptyList(),
        body: String? = null,
        allowInsecureHttp: Boolean = false,
        maxRedirects: Int = 3,
    ): HttpReply = withContext(Dispatchers.IO) {
        val validated = validateUrl(url, allowInsecureHttp)
        var currentUrl = validated
        var currentMethod = method.uppercase()
        var currentBody = body
        var redirects = 0
        var lastReply: HttpReply? = null

        while (true) {
            val builder = Request.Builder().url(currentUrl)
            var hasUserAgent = false
            var hasAccept = false
            for (h in headers) {
                if (h.name.isBlank()) continue
                if (h.name.equals("User-Agent", ignoreCase = true)) hasUserAgent = true
                if (h.name.equals("Accept", ignoreCase = true)) hasAccept = true
                runCatching { builder.header(h.name, h.value) }
            }
            if (!hasUserAgent) builder.header("User-Agent", "Mastermind/1.0 (Android)")
            if (!hasAccept) builder.header("Accept", "application/json, text/plain, */*")

            val okBody = when {
                currentBody != null && currentMethod != "GET" && currentMethod != "HEAD" ->
                    currentBody.toRequestBody(JSON_MEDIA)
                currentMethod == "POST" || currentMethod == "PUT" || currentMethod == "PATCH" ->
                    "{}".toRequestBody(JSON_MEDIA)
                else -> null
            }
            builder.method(currentMethod, okBody)

            val call = client.newCall(builder.build())
            // 支持协程超时/取消时立即关闭底层网络请求，避免后台广播结束后被挂起请求拖住进程
            val response = kotlinx.coroutines.suspendCancellableCoroutine<okhttp3.Response> { cont ->
                cont.invokeOnCancellation { call.cancel() }
                try {
                    val executed = call.execute()
                    if (cont.isActive) cont.resumeWith(Result.success(executed)) else executed.close()
                } catch (t: Throwable) {
                    cont.resumeWith(Result.failure(t))
                }
            }
            response.use { resp ->
                val text = runCatching { resp.body?.string() ?: "" }.getOrDefault("")
                val reply = HttpReply(
                    code = resp.code,
                    body = text,
                    contentType = resp.header("Content-Type"),
                    finalUrl = resp.request.url.toString(),
                )
                lastReply = reply
                if (resp.code in 301..308 && redirects < maxRedirects) {
                    val location = resp.header("Location")
                    if (!location.isNullOrBlank()) {
                        val next = resp.request.url.resolve(location)?.toString()
                        if (next != null && sameOrigin(resp.request.url.toString(), next)) {
                            currentUrl = validateUrl(next, allowInsecureHttp)
                            redirects++
                            if (resp.code == 301 || resp.code == 302 || resp.code == 303) {
                                if (currentMethod != "HEAD") currentMethod = "GET"
                                currentBody = null
                            }
                            continue
                        }
                    }
                    // 跨源重定向：拒绝跟随并直接返回原响应，避免凭据泄露
                    return@withContext reply
                }
                return@withContext reply
            }
        }
        @Suppress("UNREACHABLE_CODE")
        lastReply ?: error("unreachable")
    }

    suspend fun get(
        url: String,
        headers: List<HeaderPair> = emptyList(),
        allowInsecureHttp: Boolean = false,
    ): HttpReply = execute("GET", url, headers, null, allowInsecureHttp)

    suspend fun postJson(
        url: String,
        headers: List<HeaderPair> = emptyList(),
        body: String = "{}",
        allowInsecureHttp: Boolean = false,
    ): HttpReply = execute("POST", url, headers, body, allowInsecureHttp)

    /** URL 校验：只允许 https（或显式允许的 http），阻止把凭据发到非法 scheme。 */
    fun validateUrl(raw: String, allowInsecureHttp: Boolean = false): String {
        val url = raw.trim()
        require(url.isNotEmpty()) { "URL 不能为空" }
        val schemeOk = url.startsWith("https://", ignoreCase = true) ||
            (allowInsecureHttp && url.startsWith("http://", ignoreCase = true))
        require(schemeOk) { "仅支持 HTTPS 地址（局域网 HTTP 需在高级设置中显式开启）" }
        return url
    }

    fun sameOrigin(a: String, b: String): Boolean {
        return runCatching {
            val ua = a.toHttpUrl()
            val ub = b.toHttpUrl()
            ua.scheme == ub.scheme && ua.host == ub.host && ua.port == ub.port
        }.getOrDefault(false)
    }

    /** 规范化站点根地址：去尾部斜杠，并去掉误粘贴的 /v1、/api 后缀。 */
    fun normalizeBaseUrl(raw: String): String {
        var base = raw.trim().trimEnd('/')
        while (true) {
            val suffix = listOf("/api/v1", "/v1", "/api").firstOrNull { base.endsWith(it, ignoreCase = true) } ?: break
            base = base.dropLast(suffix.length).trimEnd('/')
        }
        return base
    }

    fun baseHost(url: String): String = runCatching {
        url.toHttpUrl().host
    }.getOrDefault(url)
}
