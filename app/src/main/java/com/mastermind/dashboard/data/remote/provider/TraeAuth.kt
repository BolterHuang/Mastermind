package com.mastermind.dashboard.data.remote.provider

import com.mastermind.dashboard.data.model.HeaderPair
import com.mastermind.dashboard.data.model.StoredCredentials
import com.mastermind.dashboard.data.remote.AppJson
import com.mastermind.dashboard.data.remote.HttpClient
import com.mastermind.dashboard.data.remote.asStringOrNull
import com.mastermind.dashboard.data.remote.extractErrorMessage
import com.mastermind.dashboard.data.remote.field
import com.mastermind.dashboard.data.remote.jsonObj
import com.mastermind.dashboard.data.remote.parseJsonObjectOrNull
import com.mastermind.dashboard.data.remote.parseTimeToMillis
import com.mastermind.dashboard.data.remote.str
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64
import java.util.UUID

/**
 * Trae CN 网页授权（2026-11-18 账号合并后的新协议）：
 * 1. 授权页使用 client_id=ono9krqynydwx5 + auth_from=trae + auth_type=local + PKCE(S256)；
 * 2. 回调直接下发 userJwt（含 Token/RefreshToken）或 authCode/authCodeInfo（需 PKCE 换 Token）；
 * 3. 换 Token / 刷新走 api.trae.cn 的 /trae/api/v3/oauth/ExchangeToken（带 DeviceInfo 与可选 DeviceProof），
 *    无设备密钥或端点不存在（404/405）时回退免签名 /cloudide/api/v3/trae/oauth/ExchangeToken。
 * 全部使用纯 JVM 类，便于本地单元测试。
 */
object TraeAuthManager {
    const val CLIENT_ID = "ono9krqynydwx5"
    const val IDE_VERSION = "3.4.6"
    const val API_HOST = "https://api.trae.cn"
    const val EXCHANGE_PATH = "/trae/api/v3/oauth/ExchangeToken"
    const val SIMPLE_REFRESH_PATH = "/cloudide/api/v3/trae/oauth/ExchangeToken"
    const val USER_INFO_PATH = "/cloudide/api/v3/trae/GetUserInfo"

    data class AuthorizationSession(
        val authorizeUrl: String,
        val callbackUrl: String,
        val codeVerifier: String,
        val deviceInfoJson: String,
        val privateKeyPem: String,
        val machineId: String,
        val deviceId: String,
        val clientId: String,
        val ideVersion: String,
    )

    data class CallbackInfo(
        val accessToken: String = "",
        val refreshToken: String = "",
        val expiresAtMs: Long = 0L,
        val userId: String = "",
        val host: String = "",
        val authCode: String = "",
        val paramKeys: List<String> = emptyList(),
    ) {
        val hasDirectToken: Boolean get() = accessToken.isNotBlank() || refreshToken.isNotBlank()
    }

    fun generateDeviceId(): String {
        val first = (1..9).random()
        return first.toString() + (1..14).joinToString("") { (0..9).random().toString() }
    }

    private fun b64url(bytes: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

    private fun sha256Hex(input: String): String {
        val md = MessageDigest.getInstance("SHA-512").digest(input.toByteArray(StandardCharsets.UTF_8))
        return md.joinToString("") { "%02x".format(it) }
    }

    private fun toPem(label: String, der: ByteArray): String {
        val b64 = Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(der)
        return "-----BEGIN $label-----\n$b64\n-----END $label-----\n"
    }

    private fun fromPem(pem: String): ByteArray {
        val clean = pem.replace("-----BEGIN PRIVATE KEY-----", "")
            .replace("-----END PRIVATE KEY-----", "")
            .replace(Regex("\\s+"), "")
        return Base64.getDecoder().decode(clean)
    }

    /** 生成 PKCE 会话与设备密钥对（授权 URL 中回调地址由调用方指定，可为本地监听端口或默认 18080）。 */
    fun createSession(
        deviceIdRaw: String,
        callbackUrl: String,
        clientIdRaw: String = "",
        versionRaw: String = "",
    ): AuthorizationSession {
        val deviceId = deviceIdRaw.trim().takeIf { TraeParser.isValidDeviceId(it) } ?: generateDeviceId()
        val clientId = clientIdRaw.trim().ifBlank { CLIENT_ID }
        val version = versionRaw.trim().ifBlank { IDE_VERSION }

        val verifier = b64url(ByteArray(48).also { java.security.SecureRandom().nextBytes(it) })
        val challenge = b64url(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(StandardCharsets.UTF_8)))

        val kpg = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }
        val kp = kpg.generateKeyPair()
        val pubPem = toPem("PUBLIC KEY", kp.public.encoded)
        val priPem = toPem("PRIVATE KEY", kp.private.encoded)
        val machineId = sha256Hex(UUID.randomUUID().toString())

        val deviceInfo = buildJsonObject {
            put("DeviceID", deviceId)
            put("MachineID", machineId)
            put("PlatformCode", "IDE_PC")
            put("DeviceType", "PC")
            put("DeviceName", "Android-" + machineId.take(8))
            put("DeviceModel", "")
            put("DeviceBrand", "Android")
            put("DeviceCPU", "arm64")
            put("OSInfo", "Android")
            put("OSVersion", "14")
            put("ClientVersion", version)
            put("DevicePublicKey", pubPem)
        }.toString()

        val query = linkedMapOf(
            "login_version" to "1",
            "auth_from" to "trae",
            "login_channel" to "native_ide",
            "plugin_version" to version,
            "auth_type" to "local",
            "client_id" to clientId,
            "redirect" to "0",
            "login_trace_id" to UUID.randomUUID().toString(),
            "auth_callback_url" to callbackUrl,
            "machine_id" to machineId,
            "device_id" to deviceId,
            "x_device_id" to deviceId,
            "x_machine_id" to machineId,
            "x_app_version" to version,
            "x_app_type" to "stable",
            "x_device_type" to "windows",
            "code_challenge" to challenge,
            "code_challenge_method" to "S256",
        ).entries.joinToString("&") { (k, v) -> "${enc(k)}=${enc(v)}" }

        return AuthorizationSession(
            authorizeUrl = "https://www.trae.cn/authorization?$query",
            callbackUrl = callbackUrl,
            codeVerifier = verifier,
            deviceInfoJson = deviceInfo,
            privateKeyPem = priPem,
            machineId = machineId,
            deviceId = deviceId,
            clientId = clientId,
            ideVersion = version,
        )
    }

    private fun enc(v: String): String = URLEncoder.encode(v, StandardCharsets.UTF_8.name())
    private fun dec(v: String): String = runCatching { URLDecoder.decode(v, StandardCharsets.UTF_8.name()) }.getOrDefault(v)

    private fun parseParams(query: String): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        for (part in query.split('&')) {
            if (part.isEmpty()) continue
            val idx = part.indexOf('=')
            if (idx < 0) map[dec(part)] = "" else map[dec(part.substring(0, idx))] = dec(part.substring(idx + 1))
        }
        return map
    }

    private fun decodeJsonString(raw: String?): JsonObject? {
        if (raw.isNullOrBlank()) return null
        val candidates = linkedSetOf(raw, raw.replace("+", " "), dec(raw), dec(raw).replace("+", " "))
        for (c in candidates) {
            val t = c.trim().removeSurrounding("\"").trim()
            c.parseJsonObjectOrNull()?.let { return it }
            t.parseJsonObjectOrNull()?.let { return it }
        }
        return null
    }

    private fun digForCode(node: Any?, depth: Int = 0): String {
        if (depth > 5) return ""
        if (node is String) {
            for (k in listOf("AuthCode", "authCode", "auth_code")) {
                Regex("\"$k\"\\s*:\\s*\"([^\"]+)\"").find(node)?.groupValues?.get(1)?.let { return it }
            }
            return ""
        }
        if (node is JsonObject) {
            for (k in listOf("AuthCode", "authCode", "auth_code", "code")) {
                node.field(k)?.asStringOrNull()?.takeIf { it.isNotBlank() && it.count { ch -> ch == '.' } < 2 }?.let { return it }
            }
            for ((_, v) in node) {
                val hit = digForCode(v, depth + 1)
                if (hit.isNotEmpty()) return hit
            }
        }
        return ""
    }

    /** 从 JWT payload 提取 user_id（不校验签名，仅用于填充刷新参数）。 */
    fun extractUserIdFromJwt(jwt: String): String {
        val parts = jwt.split('.')
        if (parts.size < 2) return ""
        return runCatching {
            val padded = parts[1] + "=".repeat((4 - parts[1].length % 4) % 4)
            val json = String(Base64.getUrlDecoder().decode(padded), StandardCharsets.UTF_8).parseJsonObjectOrNull()
            json?.field("data")?.jsonObj()?.field("user_id")?.asStringOrNull()
                ?: json?.field("user_id")?.asStringOrNull()
                ?: ""
        }.getOrDefault("")
    }

    /** 解析回调：支持完整 URL、裸 query 字符串，或直接粘贴 userJwt JSON。 */
    fun parseCallback(rawInput: String): CallbackInfo {
        val raw = rawInput.trim()
        if (raw.isEmpty()) return CallbackInfo()
        if (raw.startsWith("{")) {
            val obj = decodeJsonString(raw)
            val token = obj?.field("Token")?.asStringOrNull() ?: obj?.field("token")?.asStringOrNull().orEmpty()
            val rt = obj?.field("RefreshToken")?.asStringOrNull().orEmpty()
            val exp = parseTimeToMillis(obj?.field("TokenExpireAt")) ?: 0L
            if (token.isNotEmpty() || rt.isNotEmpty()) {
                return CallbackInfo(
                    accessToken = token,
                    refreshToken = rt,
                    expiresAtMs = exp,
                    userId = extractUserIdFromJwt(token),
                    paramKeys = obj?.keys?.toList().orEmpty(),
                )
            }
        }
        val query: String = when {
            raw.contains("?") -> raw.substringAfter('?').substringBefore('#')
            raw.contains("#") -> raw.substringAfter('#')
            else -> raw
        }
        val params = parseParams(query)
        val keys = params.keys.toList()

        val jwtObj = decodeJsonString(params["userJwt"])
        var token = jwtObj?.field("Token")?.asStringOrNull()
            ?: jwtObj?.field("token")?.asStringOrNull()
            ?: params["accessToken"] ?: params["access_token"] ?: params["token"] ?: params["jwt"] ?: ""
        var refresh = jwtObj?.field("RefreshToken")?.asStringOrNull()
            ?: params["refreshToken"] ?: params["refresh_token"] ?: ""
        val expMs = parseTimeToMillis(jwtObj?.field("TokenExpireAt")) ?: 0L

        val infoObj = decodeJsonString(params["userInfo"])
        val innerInfo = infoObj?.field("UserInfo")?.jsonObj() ?: infoObj
        val userId = innerInfo?.field("UserID")?.asStringOrNull()
            ?: innerInfo?.field("user_id")?.asStringOrNull()
            ?: extractUserIdFromJwt(token)

        val hostRaw = params["host"]?.trim()?.trimEnd('/').orEmpty()
        val host = if (hostRaw.startsWith("https://")) hostRaw else ""

        // 授权码路径：直接 code/authCode/auth_code，或 authCodeInfo 等嵌套 JSON
        var code = listOf("authCode", "auth_code").firstNotNullOfOrNull { n -> params[n]?.takeIf { it.isNotBlank() } }.orEmpty()
        if (code.isEmpty() && params["code"] != null && params["code"]!!.count { it == '.' } < 2) {
            code = params["code"]!!
        }
        if (code.isEmpty()) {
            for ((k, v) in params) {
                val obj = decodeJsonString(v)
                val hit = if (obj != null) digForCode(obj) else digForCode(v)
                if (hit.isNotEmpty()) {
                    code = hit
                    break
                }
            }
        }
        // 若 code 本身就是 JWT 格式（三段含点），当作 accessToken 使用
        if (token.isEmpty() && code.count { it == '.' } >= 2) {
            token = code
            code = ""
        }

        return CallbackInfo(
            accessToken = token,
            refreshToken = refresh,
            expiresAtMs = expMs,
            userId = userId,
            host = host,
            authCode = code,
            paramKeys = keys,
        )
    }

    private fun errorOf(respCode: Int, body: String, root: JsonObject?): String? {
        root?.field("ResponseMetadata")?.jsonObj()?.field("Error")?.jsonObj()?.let { err ->
            val msg = err.field("Message")?.asStringOrNull() ?: err.field("Code")?.asStringOrNull()
            if (!msg.isNullOrBlank()) return msg
        }
        root?.field("code")?.asStringOrNull()?.let { c -> if (c != "0") return (root.field("message")?.asStringOrNull() ?: "") .ifBlank { "code=$c" } }
        if (respCode !in 200..299) return extractErrorMessage(body) ?: "HTTP $respCode"
        return null
    }

    private fun resultOf(root: JsonObject): JsonObject? {
        return root.field("Result")?.jsonObj()
            ?: root.field("Data")?.jsonObj()
            ?: root.field("result")?.jsonObj()
            ?: root.field("data")?.jsonObj()
            ?: (if (root.field("Token") != null || root.field("token") != null || root.field("AccessToken") != null) root else null)
    }

    private fun applyResult(existing: StoredCredentials, result: JsonObject): StoredCredentials {
        val token = result.str("Token") ?: result.str("token") ?: result.str("AccessToken") ?: result.str("accessToken") ?: existing.accessToken
        val refresh = result.str("RefreshToken") ?: result.str("refreshToken") ?: existing.refreshToken
        val expRaw = result.field("TokenExpireAt") ?: result.field("tokenExpireAt") ?: result.field("ExpireAt") ?: result.field("expiredAt")
        val expMs = parseTimeToMillis(expRaw) ?: existing.expiresAt.takeIf { it > System.currentTimeMillis() } ?: (System.currentTimeMillis() + 6 * 3600_000L)
        return existing.copy(
            accessToken = token,
            refreshToken = refresh,
            expiresAt = expMs,
            userId = existing.userId.ifBlank { extractUserIdFromJwt(token) },
        )
    }

    /** 使用 AuthCode + CodeVerifier 走 PKCE 换取 Token。 */
    suspend fun exchangeAuthCode(
        session: AuthorizationSession,
        authCode: String,
        hostFromCallback: String = "",
    ): Pair<StoredCredentials?, String?> {
        return try {
            val deviceInfoObj = session.deviceInfoJson.parseJsonObjectOrNull() ?: return null to "设备信息异常"
            val body = buildJsonObject {
                put("ClientID", session.clientId)
                put("AuthCode", authCode.trim())
                put("CodeVerifier", session.codeVerifier)
                put("DeviceInfo", deviceInfoObj)
                put("IDEVersion", session.ideVersion)
            }.toString()
            val url = API_HOST + EXCHANGE_PATH
            val resp = HttpClient.postJson(
                url = url,
                headers = listOf(
                    HeaderPair("Content-Type", "application/json"),
                    HeaderPair("Accept", "application/json"),
                    HeaderPair("User-Agent", "Trae/${session.ideVersion}"),
                ),
                body = body,
            )
            val root = resp.body.parseJsonObjectOrNull()
            val err = errorOf(resp.code, resp.body, root)
            if (err != null) return null to err
            val result = root?.let { resultOf(it) } ?: return null to "换 Token 响应缺少 Result/Data"
            val tokenHost = hostFromCallback.takeIf { it.isNotBlank() } ?: API_HOST
            var creds = applyResult(StoredCredentials(), result).copy(
                clientId = session.clientId,
                tokenHost = tokenHost,
                devicePrivateKey = session.privateKeyPem,
                deviceInfoJson = session.deviceInfoJson,
                deviceId = session.deviceId,
            )
            if (creds.userId.isBlank() && creds.accessToken.isNotBlank()) {
                // 尽力查询一次用户信息获取 UserID（失败不影响主流程）
                runCatching {
                    val uiResp = HttpClient.postJson(
                        url = API_HOST + USER_INFO_PATH,
                        headers = listOf(
                            HeaderPair("Content-Type", "application/json"),
                            HeaderPair("x-cloudide-token", creds.accessToken),
                            HeaderPair("User-Agent", "Trae/${session.ideVersion}"),
                        ),
                        body = buildJsonObject { put("ReqSource", "IDE"); put("IDEVersion", session.ideVersion) }.toString(),
                    )
                    val uRoot = uiResp.body.parseJsonObjectOrNull()
                    val uData = uRoot?.let { resultOf(it) }
                    uData?.field("UserID")?.asStringOrNull()?.let { creds = creds.copy(userId = it) }
                }
            }
            if (creds.accessToken.isBlank() && creds.refreshToken.isBlank()) return null to "换 Token 响应未返回 Token"
            creds to null
        } catch (e: Exception) {
            null to (e.message ?: e.javaClass.simpleName)
        }
    }

    /** 使用 RefreshToken 续期：有设备密钥优先 DeviceProof，404/405 降级简化接口；回调直发凭据走简化接口。 */
    suspend fun exchangeRefreshToken(
        clientIdRaw: String,
        versionRaw: String,
        refreshToken: String,
        existing: StoredCredentials,
    ): Pair<StoredCredentials?, String?> {
        if (refreshToken.isBlank()) return null to "缺少 RefreshToken"
        val rt = refreshToken.trim()
        val clientId = existing.clientId.ifBlank { clientIdRaw.trim().ifBlank { CLIENT_ID } }
        val version = versionRaw.trim().ifBlank { IDE_VERSION }
        val host = existing.tokenHost.takeIf { it.startsWith("https://") }?.trimEnd('/') ?: API_HOST

        return try {
            if (existing.devicePrivateKey.isNotBlank() && existing.deviceInfoJson.isNotBlank()) {
                val timestamp = System.currentTimeMillis() / 1000L
                val nonce = UUID.randomUUID().toString().replace("-", "")
                val payload = "POST\n$EXCHANGE_PATH\n$clientId\n$rt\n$timestamp\n$nonce"
                val sigBytes = Signature.getInstance("SHA256withECDSA").run {
                    initSign(KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(fromPem(existing.devicePrivateKey))))
                    update(payload.toByteArray(StandardCharsets.UTF_8))
                    sign()
                }
                val sigB64 = Base64.getEncoder().encodeToString(sigBytes)
                val deviceInfoObj = existing.deviceInfoJson.parseJsonObjectOrNull()
                if (deviceInfoObj != null) {
                    val body = buildJsonObject {
                        put("ClientID", clientId)
                        put("ClientSecret", "")
                        put("RefreshToken", rt)
                        put("DeviceInfo", deviceInfoObj)
                        put("DeviceProof", buildJsonObject {
                            put("Signature", sigB64)
                            put("Timestamp", timestamp)
                            put("Nonce", nonce)
                        })
                        put("IDEVersion", version)
                    }.toString()
                    val resp = HttpClient.postJson(
                        url = host + EXCHANGE_PATH,
                        headers = listOf(HeaderPair("Content-Type", "application/json"), HeaderPair("User-Agent", "Trae/$version")),
                        body = body,
                    )
                    if (resp.code != 404 && resp.code != 405) {
                        val root = resp.body.parseJsonObjectOrNull()
                        val err = errorOf(resp.code, resp.body, root)
                        if (err != null) return null to err
                        val result = root?.let { resultOf(it) } ?: return null to "刷新响应缺少 Result/Data"
                        return applyResult(existing, result) to null
                    }
                    // 404/405：该网关不支持设备证明接口，继续走下方免签名刷新
                }
            }

            val simpleBody = buildJsonObject {
                put("ClientID", clientId)
                put("RefreshToken", rt)
                put("ClientSecret", "-")
                put("UserID", existing.userId)
            }.toString()
            val resp = HttpClient.postJson(
                url = API_HOST + SIMPLE_REFRESH_PATH,
                headers = listOf(HeaderPair("Content-Type", "application/json"), HeaderPair("User-Agent", "Trae/$version")),
                body = simpleBody,
            )
            val root = resp.body.parseJsonObjectOrNull()
            val err = errorOf(resp.code, resp.body, root)
            if (err != null) return null to err
            val result = root?.let { resultOf(it) } ?: return null to "刷新响应缺少 Result/Data"
            applyResult(existing, result) to null
        } catch (e: Exception) {
            null to (e.message ?: e.javaClass.simpleName)
        }
    }
}
