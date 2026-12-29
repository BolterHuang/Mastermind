package com.mastermind.dashboard.data.remote.provider

import com.mastermind.dashboard.data.model.AccountConfig
import com.mastermind.dashboard.data.model.ActionResult
import com.mastermind.dashboard.data.model.DailyPoint
import com.mastermind.dashboard.data.model.HeaderPair
import com.mastermind.dashboard.data.model.MetricItem
import com.mastermind.dashboard.data.model.MetricTone
import com.mastermind.dashboard.data.model.MetricValue
import com.mastermind.dashboard.data.model.ModelUsage
import com.mastermind.dashboard.data.model.ProviderKind
import com.mastermind.dashboard.data.model.QuotaAccount
import com.mastermind.dashboard.data.model.QuotaBar
import com.mastermind.dashboard.data.model.QuotaSnapshot
import com.mastermind.dashboard.data.model.QuickActionId
import com.mastermind.dashboard.data.model.Region
import com.mastermind.dashboard.data.model.RefreshOutcome
import com.mastermind.dashboard.data.model.SnapshotStatus
import com.mastermind.dashboard.data.model.StoredCredentials
import com.mastermind.dashboard.data.model.UsageSummary
import com.mastermind.dashboard.data.remote.HttpClient
import com.mastermind.dashboard.data.remote.HttpReply
import com.mastermind.dashboard.data.remote.asBigDecimalOrNull
import com.mastermind.dashboard.data.remote.asBooleanOrNull
import com.mastermind.dashboard.data.remote.asLongOrNull
import com.mastermind.dashboard.data.remote.extractErrorMessage
import com.mastermind.dashboard.data.remote.field
import com.mastermind.dashboard.data.remote.formatCount
import com.mastermind.dashboard.data.remote.jsonArray
import com.mastermind.dashboard.data.remote.jsonObj
import com.mastermind.dashboard.data.remote.obj
import com.mastermind.dashboard.data.remote.parseJsonObjectOrNull
import com.mastermind.dashboard.data.remote.parseTimeToMillis
import com.mastermind.dashboard.data.remote.str
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.math.BigDecimal
import java.math.RoundingMode
import java.text.SimpleDateFormat
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Date
import java.util.Locale

/**
 * Kimi 适配器：支持三类凭证（可自由组合，与官方平台口径一致）：
 * 1) Kimi 开放平台 API Key（sk-…）：GET https://api.moonshot.cn/v1/users/me/balance → 可用 / 现金 / 代金券余额。
 * 2) 开放平台网页登录令牌（localStorage `token` + `rtoken`，经 `/api/v1/organizations/{oid}/...` 拉取）：
 *    - daily-bills：按日消费（现金 + 代金券实扣），T+1 07:00（UTC+8）出昨日账单；
 *    - product-bills：近 30 个已出账自然日按产品 / 模型聚合的消费金额；
 *    - requests：逐笔请求（pt/rt/ct Tokens、模型 ID），补充按日与按模型的 Tokens 与调用次数。
 * 3) Kimi Code 套餐 Key：GET https://api.kimi.com/coding/v1/usages → 5 小时 / 周 / 月额度窗口。
 *
 * 若主 Key 框粘贴的是 Kimi Code 套餐 Key（开放平台余额返回 401/403 且无单独套餐 Key），自动按套餐 Key 兜底。
 */
class KimiAdapter : ProviderAdapter {
    override val kind = ProviderKind.KIMI

    override fun defaultConfig(): AccountConfig = AccountConfig(
        webUrl = openPlatformWebUrl(Region.CN),
    )

    override fun validate(account: QuotaAccount, creds: StoredCredentials): String? {
        if (creds.apiKey.isBlank() && creds.planApiKey.isBlank() && creds.accessToken.isBlank()) {
            return "请填写开放平台 API Key、Kimi Code 套餐 Key，或点击「登录 Kimi 开放平台」获取用量明细"
        }
        return null
    }

    private val refreshMutex = Mutex()

    override suspend fun refresh(account: QuotaAccount, creds: StoredCredentials): RefreshOutcome {
        val now = System.currentTimeMillis()
        val region = if (account.region == Region.GLOBAL) Region.GLOBAL else Region.CN
        val openBase = if (region == Region.GLOBAL) "https://api.moonshot.ai" else "https://api.moonshot.cn"
        val codeBase = if (region == Region.GLOBAL) "https://api.kimi.ai" else "https://api.kimi.com"
        val origin = consoleOrigin(region)
        val currency = if (region == Region.GLOBAL) "$" else "¥"

        var workingCreds = creds
        var balance: KimiBalance? = null
        var coding: KimiCodingUsage? = null
        var partial = false
        var hardStatus: SnapshotStatus? = null
        val notes = mutableListOf<String>()

        val openKey = creds.apiKey.trim()
        val planKey = creds.planApiKey.trim()
        val hasConsole = creds.accessToken.isNotBlank()

        if (openKey.isNotBlank()) {
            val balResult = fetchBalance(openBase, openKey)
            if (balResult.value != null) {
                balance = balResult.value
            } else {
                val authFailed = balResult.authFailed
                if (authFailed && planKey.isBlank()) {
                    val codeTry = fetchCodingUsage(codeBase, openKey)
                    if (codeTry.value != null) {
                        coding = codeTry.value
                        notes += "主 Key 已按 Kimi Code 套餐 Key 识别"
                    } else {
                        partial = true
                        hardStatus = SnapshotStatus.AUTH_EXPIRED
                        notes += "API Key 余额鉴权失败（请核对 Key 类型与区域）"
                    }
                } else {
                    partial = true
                    notes += "开放平台余额查询失败：${balResult.error ?: "未知原因"}"
                }
            }
        }

        if (planKey.isNotBlank()) {
            val codeResult = fetchCodingUsage(codeBase, planKey)
            if (codeResult.value != null) {
                coding = codeResult.value
            } else {
                partial = true
                notes += "Kimi Code 套餐额度查询失败：${codeResult.error ?: "未知原因"}"
            }
        }

        var consoleUsage: KimiConsoleUsage? = null
        if (hasConsole) {
            val cuResult = fetchConsoleUsage(account, origin, workingCreds, region, now)
            if (cuResult.updatedCredentials != null) workingCreds = cuResult.updatedCredentials
            if (cuResult.value != null) {
                consoleUsage = cuResult.value
            } else {
                partial = true
                if (cuResult.authFailed && hardStatus == null) hardStatus = SnapshotStatus.AUTH_EXPIRED
                notes += if (cuResult.authFailed) {
                    "网页用量令牌已失效，请进编辑页点「重新登录 Kimi 开放平台」重新获取"
                } else {
                    "网页用量明细拉取失败：${cuResult.error ?: "未知原因"}"
                }
            }
        } else if (balance != null || coding != null) {
            // 有 API Key 但未登录网页会话：像 DeepSeek 一样给出明确提示（明细页对应板块由数据非空控制）
            if (consoleUsage == null) {
                notes += "未登录开放平台网页会话（登录后明细页可查看按日消费与按模型用量）"
            }
        }

        val hasAnyData = balance != null || coding != null || consoleUsage != null
        if (!hasAnyData) {
            val status = when {
                hardStatus != null -> hardStatus
                openKey.isNotBlank() || planKey.isNotBlank() -> SnapshotStatus.NETWORK_ERROR
                else -> SnapshotStatus.AUTH_EXPIRED
            }
            val msg = notes.filter { it !in listOf("主 Key 已按 Kimi Code 套餐 Key 识别") && !it.startsWith("未登录开放平台网页会话") }
                .joinToString("；").ifBlank { "无法获取 Kimi 额度数据，请检查凭据与网络" }
            return RefreshOutcome(
                SnapshotSupport.error(account, status, msg, credsHint = true),
                updatedCredentials = workingCreds.takeIf { it != creds },
            )
        }

        // 若部分板块失败但整体仍可用，标为 PARTIAL（纯提示性的「未登录网页会话」不降级状态）
        val realPartial = partial || (notes.any { it.contains("失败") || it.contains("失效") })
        val status = if (realPartial) SnapshotStatus.PARTIAL else SnapshotStatus.OK
        val noteText = notes.takeIf { it.isNotEmpty() }?.joinToString("；")

        val snap = KimiParser.buildSnapshot(
            account = account,
            balance = balance,
            coding = coding,
            region = region,
            currency = currency,
            status = status,
            staleNote = noteText,
            now = now,
            daily = consoleUsage?.daily.orEmpty(),
            modelUsage = consoleUsage?.modelUsage.orEmpty(),
            usage = consoleUsage?.usageSummary,
            hasWebSession = hasConsole,
        )
        return RefreshOutcome(snap, updatedCredentials = workingCreds.takeIf { it != creds })
    }

    // ---------------- HTTP 基础调用与网页令牌自动续期 ----------------

    private data class FetchResult<T>(
        val value: T?,
        val authFailed: Boolean = false,
        val error: String? = null,
        val updatedCredentials: StoredCredentials? = null,
    )

    private suspend fun fetchBalance(openBase: String, key: String): FetchResult<KimiBalance> {
        return try {
            val resp = HttpClient.get(
                "$openBase/v1/users/me/balance",
                headers = listOf(HeaderPair("Authorization", "Bearer $key"), HeaderPair("Accept", "application/json")),
            )
            if (!resp.isSuccessful || resp.looksLikeHtml) {
                val msg = extractErrorMessage(resp.body) ?: "HTTP ${resp.code}"
                return FetchResult(null, authFailed = resp.code == 401 || resp.code == 403, error = msg)
            }
            val parsed = KimiParser.parseBalance(resp.body.parseJsonObjectOrNull())
            if (parsed == null) FetchResult(null, error = "返回中缺少 available_balance 字段") else FetchResult(parsed)
        } catch (e: Exception) {
            FetchResult(null, error = e.friendlyMessage())
        }
    }

    private suspend fun fetchCodingUsage(codeBase: String, key: String): FetchResult<KimiCodingUsage> {
        return try {
            val resp: HttpReply = HttpClient.get(
                "$codeBase/coding/v1/usages",
                headers = listOf(HeaderPair("Authorization", "Bearer $key"), HeaderPair("Accept", "application/json")),
            )
            if (!resp.isSuccessful || resp.looksLikeHtml) {
                val msg = extractErrorMessage(resp.body) ?: "HTTP ${resp.code}"
                return FetchResult(null, authFailed = resp.code == 401 || resp.code == 403, error = msg)
            }
            val parsed = KimiParser.parseCodingUsage(resp.body.parseJsonObjectOrNull())
            if (parsed == null || parsed.windows.isEmpty()) {
                FetchResult(null, error = "返回中未识别到额度窗口（可能非会员或未开通 Kimi Code）")
            } else {
                FetchResult(parsed)
            }
        } catch (e: Exception) {
            FetchResult(null, error = e.friendlyMessage())
        }
    }

    private class ConsoleAuthException : Exception("console auth expired")

    private fun isAuthReply(resp: HttpReply): Boolean {
        if (resp.code == 401 || resp.code == 403) return true
        val obj = resp.body.parseJsonObjectOrNull() ?: return false
        val code = obj.field("code")?.asLongOrNull() ?: return false
        return code == 401L || code == 20001L
    }

    private suspend fun consoleGet(url: String, creds: StoredCredentials, origin: String, region: Region): HttpReply {
        val headers = buildList {
            add(HeaderPair("Authorization", "Bearer ${creds.accessToken.trim()}"))
            add(HeaderPair("Accept", "application/json, text/plain, */*"))
            add(HeaderPair("X-Language", if (region == Region.GLOBAL) "en-US" else "zh-CN"))
            if (creds.userAgent.isNotBlank()) add(HeaderPair("User-Agent", creds.userAgent))
            add(HeaderPair("Referer", "$origin/console/fee-detail"))
            if (creds.cookie.isNotBlank()) add(HeaderPair("Cookie", creds.cookie))
        }
        return HttpClient.get(url, headers)
    }

    private suspend fun callWithRefresh(
        origin: String,
        region: Region,
        initialCreds: StoredCredentials,
        urlBuilder: (String) -> String,
    ): Pair<HttpReply, StoredCredentials> {
        var working = initialCreds
        var resp = consoleGet(urlBuilder(working.accessToken), working, origin, region)
        if (isAuthReply(resp) && working.refreshToken.isNotBlank()) {
            val refreshed = refreshAccessToken(origin, working)
            if (refreshed != null) {
                working = refreshed
                resp = consoleGet(urlBuilder(working.accessToken), working, origin, region)
            }
        }
        return resp to working
    }

    private suspend fun refreshAccessToken(origin: String, creds: StoredCredentials): StoredCredentials? {
        return refreshMutex.withLock {
            try {
                val url = "$origin/proxy/usercenter?endpoint=refreshToken"
                val headers = buildList {
                    add(HeaderPair("Msh-Authorization", creds.refreshToken.trim()))
                    add(HeaderPair("Accept", "application/json"))
                    if (creds.userAgent.isNotBlank()) add(HeaderPair("User-Agent", creds.userAgent))
                    if (creds.cookie.isNotBlank()) add(HeaderPair("Cookie", creds.cookie))
                }
                val resp = HttpClient.postJson(url, headers = headers, body = "{}")
                if (!resp.isSuccessful) return null
                val root = resp.body.parseJsonObjectOrNull() ?: return null
                if (root.field("code") != null && root.field("code")?.asLongOrNull() != 0L) return null
                val data = root.obj("data") ?: root
                val newAccess = data.str("access_token") ?: data.str("accessToken") ?: return null
                if (newAccess.isBlank()) return null
                val newRefresh = data.str("refresh_token") ?: data.str("refreshToken") ?: creds.refreshToken
                val expMs = runCatching {
                    val payload = newAccess.split('.').getOrNull(1)
                    val decoded = String(android.util.Base64.decode(payload, android.util.Base64.URL_SAFE or android.util.Base64.NO_PADDING or android.util.Base64.NO_WRAP), Charsets.UTF_8)
                    decoded.parseJsonObjectOrNull()?.field("exp")?.asLongOrNull()?.times(1000L) ?: 0L
                }.getOrDefault(0L)
                creds.copy(accessToken = newAccess, refreshToken = newRefresh, expiresAt = expMs)
            } catch (e: Exception) {
                null
            }
        }
    }

    private fun describeBillFailure(label: String, resp: HttpReply): String {
        if (!resp.isSuccessful) {
            val msg = extractErrorMessage(resp.body) ?: "请求失败"
            return "$label：$msg（HTTP ${resp.code}）"
        }
        // HTTP 200 但解析失败：读取真实业务 code / message，绝不把 HTTP 200 当成错误原因展示
        val root = resp.body.parseJsonObjectOrNull()
        val bizCode = root?.field("code")?.asLongOrNull()
        val msg = root?.str("message") ?: root?.str("msg") ?: root?.obj("error")?.str("message")
        return when {
            bizCode != null && bizCode != 0L -> "$label：接口返回业务码 $bizCode" + (if (!msg.isNullOrBlank()) "（$msg）" else "")
            !msg.isNullOrBlank() -> "$label：$msg"
            else -> "$label：返回内容为空或不是可识别的账单列表"
        }
    }

    private fun buildUrl(origin: String, path: String, params: List<Pair<String, String>>): String {
        val builder = (origin + path).toHttpUrl().newBuilder()
        for ((k, v) in params) builder.addQueryParameter(k, v)
        return builder.build().toString()
    }

    private suspend fun fetchConsoleUsage(
        account: QuotaAccount,
        origin: String,
        startCreds: StoredCredentials,
        region: Region,
        now: Long,
    ): FetchResult<KimiConsoleUsage> {
        val currency = if (region == Region.GLOBAL) "$" else "¥"
        var workingCreds = startCreds
        return try {
            // 1) user-info 拿组织列表与默认组织 ID（鉴权失败先尝试 refreshToken 续期再重试）
            val userInfoCall = callWithRefresh(origin, region, workingCreds, { token -> "$origin/api/v1/settings/user-info" })
            workingCreds = userInfoCall.second
            val uiResp = userInfoCall.first
            if (isAuthReply(uiResp)) {
                return FetchResult(null, authFailed = true, error = "HTTP ${uiResp.code}", updatedCredentials = workingCreds.takeIf { it != startCreds })
            }
            if (!uiResp.isSuccessful) {
                return FetchResult(null, error = "user-info HTTP ${uiResp.code}", updatedCredentials = workingCreds.takeIf { it != startCreds })
            }
            val uiRoot = uiResp.body.parseJsonObjectOrNull()
            val code = uiRoot?.field("code")?.asLongOrNull()
            if (uiRoot != null && code != null && code != 0L) {
                return FetchResult(null, error = uiRoot.str("message") ?: "user-info code=$code", updatedCredentials = workingCreds.takeIf { it != startCreds })
            }
            val oid = KimiConsoleParser.parseOrgId(uiRoot, account.config.organizationId)
                ?: return FetchResult(null, error = "未在用户组织中识别到组织 ID（user-info）", updatedCredentials = workingCreds.takeIf { it != startCreds })

            // 2) 近 30 个已出账自然日（UTC+8 昨天往前推 30 天；官方 T+1 07:00 出账，前端也会把 end 钳到昨天）
            val zone = KimiConsoleParser.BILLING_ZONE
            val todayCn = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
            val startDay = todayCn.minusDays(30)
            val endDay = todayCn.minusDays(1)
            val startMs = startDay.atStartOfDay(zone).toInstant().toEpochMilli()
            val endMs = endDay.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli() - 1L

            val (dailyReply, productReply, reqAgg) = coroutineScope {
                val credsSnapshot = workingCreds
                val dailyDef = async {
                    callWithRefresh(origin, region, credsSnapshot, { token ->
                        buildUrl(origin, "/api/v1/organizations/$oid/daily-bills", listOf("start" to "$startMs", "end" to "$endMs"))
                    })
                }
                val prodDef = async {
                    callWithRefresh(origin, region, credsSnapshot, { token ->
                        buildUrl(origin, "/api/v1/organizations/$oid/product-bills", listOf("start" to "$startMs", "end" to "$endMs"))
                    })
                }
                val reqDef = async {
                    fetchRequestStats(origin, oid, startMs, endMs, credsSnapshot, region)
                }
                val d = dailyDef.await()
                val p = prodDef.await()
                val r = reqDef.await()
                if (d.second != credsSnapshot) workingCreds = d.second
                else if (p.second != credsSnapshot) workingCreds = p.second
                else if (r.updatedCredentials != null && r.updatedCredentials != credsSnapshot) workingCreds = r.updatedCredentials
                Triple(d.first, p.first, r)
            }

            val dailyBills = if (dailyReply.isSuccessful && !isAuthReply(dailyReply)) KimiConsoleParser.parseDailyBills(dailyReply.body.parseJsonObjectOrNull()) else null
            val productBills = if (productReply.isSuccessful && !isAuthReply(productReply)) KimiConsoleParser.parseProductBills(productReply.body.parseJsonObjectOrNull()) else null
            if (dailyBills == null && productBills == null) {
                val authBad = isAuthReply(dailyReply) || isAuthReply(productReply)
                val reason = listOf(
                    describeBillFailure("日账单", dailyReply),
                    describeBillFailure("模型账单", productReply),
                ).joinToString("；")
                return FetchResult(
                    null,
                    authFailed = authBad,
                    error = reason,
                    updatedCredentials = workingCreds.takeIf { it != startCreds },
                )
            }

            val usage = KimiConsoleParser.buildUsage(
                dailyBills = dailyBills.orEmpty(),
                productBills = productBills.orEmpty(),
                reqAgg = reqAgg.stats,
                currency = currency,
                startDay = startDay,
                endDay = endDay,
                requestsTruncated = reqAgg.truncated,
            )
            FetchResult(usage, updatedCredentials = workingCreds.takeIf { it != startCreds })
        } catch (e: Exception) {
            FetchResult(null, error = e.friendlyMessage(), updatedCredentials = workingCreds.takeIf { it != startCreds })
        }
    }

    private data class ReqFetchResult(
        val stats: KimiRequestStats,
        val truncated: Boolean,
        val updatedCredentials: StoredCredentials? = null,
    )

    private suspend fun fetchRequestStats(
        origin: String,
        oid: String,
        startMs: Long,
        endMs: Long,
        creds: StoredCredentials,
        region: Region,
    ): ReqFetchResult {
        var working = creds
        val agg = KimiRequestStats()
        var cursor = ""
        var truncated = false
        return try {
            for (page in 0 until MAX_REQUEST_PAGES) {
                val params = mutableListOf("start" to "$startMs", "end" to "$endMs", "desc" to "true", "limit" to "100")
                if (cursor.isNotBlank()) params += "cursor" to cursor
                val url = buildUrl(origin, "/api/v1/organizations/$oid/requests", params)
                val (resp, newCreds) = callWithRefresh(origin, region, working, { token -> url })
                working = newCreds
                if (!resp.isSuccessful || isAuthReply(resp)) break
                val parsed = KimiConsoleParser.parseRequestsPage(resp.body.parseJsonObjectOrNull()) ?: break
                agg.merge(parsed.first)
                val nextCursor = parsed.second
                val hasMore = parsed.third
                if (!hasMore || nextCursor.isNullOrBlank()) {
                    return ReqFetchResult(agg, truncated = false, updatedCredentials = working.takeIf { it != creds })
                }
                cursor = nextCursor
                if (page == MAX_REQUEST_PAGES - 1) truncated = true
            }
            // 满页退出循环说明可能还有未加载页；若中途请求失败但已有部分数据，不标截断而保留已聚合部分
            ReqFetchResult(agg, truncated = truncated || cursor.isNotBlank(), updatedCredentials = working.takeIf { it != creds })
        } catch (e: Exception) {
            ReqFetchResult(agg, truncated = false, updatedCredentials = working.takeIf { it != creds })
        }
    }

    override suspend fun runAction(account: QuotaAccount, creds: StoredCredentials, action: QuickActionId): ActionResult =
        ActionResult(false, "Kimi 不支持签到操作")

    companion object {
        private const val MAX_REQUEST_PAGES = 8

        fun openPlatformWebUrl(region: Region): String =
            if (region == Region.GLOBAL) "https://platform.kimi.ai/" else "https://platform.kimi.com/"

        fun loginUrl(region: Region): String =
            if (region == Region.GLOBAL) "https://platform.kimi.ai/login" else "https://platform.kimi.com/login"

        fun consoleOrigin(region: Region): String =
            if (region == Region.GLOBAL) "https://platform.kimi.ai" else "https://platform.kimi.com"
    }
}

data class KimiBalance(
    val available: BigDecimal,
    val voucher: BigDecimal,
    val cash: BigDecimal,
)

data class KimiWindow(
    val key: String,
    val label: String,
    val limit: BigDecimal?,
    val used: BigDecimal?,
    val remaining: BigDecimal?,
    val usedRatio: Float?,
    val resetAtMs: Long?,
) {
    fun usedFraction(): Float? {
        val l = limit
        if (l != null && l.compareTo(BigDecimal.ZERO) > 0) {
            val u = used ?: l.subtract(remaining ?: BigDecimal.ZERO).coerceAtLeast(BigDecimal.ZERO)
            return u.divide(l, 4, RoundingMode.HALF_UP).toFloat().coerceIn(0f, 1f)
        }
        return usedRatio?.coerceIn(0f, 1f)
    }

    fun remainingPercentText(): String? {
        val usedFrac = usedFraction() ?: return null
        val remPct = ((1.0 - usedFrac.toDouble()) * 100.0).coerceIn(0.0, 100.0)
        return BigDecimal.valueOf(remPct).setScale(1, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
    }
}

data class KimiCodingUsage(
    val membershipLabel: String?,
    val windows: List<KimiWindow>,
)

data class KimiDailyBill(val day: String, val total: BigDecimal)
data class KimiProductBill(val product: String, val productType: String?, val total: BigDecimal)

data class KimiRequestStats(
    val dayTokens: MutableMap<String, Long> = mutableMapOf(),
    val dayCalls: MutableMap<String, Long> = mutableMapOf(),
    val modelTokens: MutableMap<String, Long> = mutableMapOf(),
    val modelCalls: MutableMap<String, Long> = mutableMapOf(),
) {
    fun merge(other: KimiRequestStats) {
        other.dayTokens.forEach { (k, v) -> dayTokens[k] = (dayTokens[k] ?: 0L) + v }
        other.dayCalls.forEach { (k, v) -> dayCalls[k] = (dayCalls[k] ?: 0L) + v }
        other.modelTokens.forEach { (k, v) -> modelTokens[k] = (modelTokens[k] ?: 0L) + v }
        other.modelCalls.forEach { (k, v) -> modelCalls[k] = (modelCalls[k] ?: 0L) + v }
    }
}

data class KimiConsoleUsage(
    val daily: List<DailyPoint>,
    val modelUsage: List<ModelUsage>,
    val usageSummary: UsageSummary,
)

/**
 * 开放平台网页账单接口解析器（纯 JVM 可测）。
 * 口径来自控制台 fee-detail 前端实现：
 * - 外层信封 {code:0, data:...}；data 对 daily/product 直接为数组；
 * - 金额单位毫分：1 元 = 100000 毫分（recharge_fee + voucher_fee 为实扣合计）；
 * - 时间参数为 UTC+8 自然日的毫秒时间戳（左闭右开区间以结束日 23:59:59.999 表示）。
 */
object KimiConsoleParser {
    val BILLING_ZONE: ZoneId = ZoneId.of("Asia/Shanghai")
    private val FEE_DIVISOR = BigDecimal(100000)

    fun parseOrgId(root: JsonObject?, preferredId: String = ""): String? {
        if (root == null) return null
        val data = root.obj("data") ?: root
        val orgs = data.field("organizations")?.jsonArray() ?: return null
        val items = orgs.mapNotNull { it.jsonObj() }
        fun idOf(o: JsonObject): String? = o.obj("organization")?.str("id") ?: o.str("id")
        if (preferredId.isNotBlank()) {
            items.firstOrNull { idOf(it) == preferredId }?.let { return idOf(it) }
        }
        return items.firstOrNull()?.let { idOf(it) }
    }

    private fun rowsOf(root: JsonObject?): List<JsonObject> {
        if (root == null) return emptyList()
        val dataEl = root.field("data") ?: root
        val arr: JsonArray? = dataEl.jsonArray()
            ?: dataEl.jsonObj()?.let { d -> d.field("items")?.jsonArray() ?: d.field("list")?.jsonArray() ?: d.field("data")?.jsonArray() }
        return arr?.mapNotNull { it.jsonObj() }.orEmpty()
    }

    private fun moneyOf(o: JsonObject, snake: String, camel: String): BigDecimal {
        val raw = o.field(snake)?.asBigDecimalOrNull() ?: o.field(camel)?.asBigDecimalOrNull() ?: BigDecimal.ZERO
        return raw.divide(FEE_DIVISOR).stripTrailingZeros()
    }

    /**
     * 校验账单接口信封并返回记录列表：
     * - 业务 code 非 0 → null（真失败，由调用方展示 code/message）；
     * - code == 0 且 data 为 null（充值未消费/无账单时后端常返回 null）或空数组 [] → 空列表（正常无数据，不报错）；
     * - data 为数组 → 数组元素列表；data 为对象则尝试取 items / list / data 数组。
     */
    private fun billRowsOrNull(root: JsonObject?): List<JsonObject>? {
        if (root == null) return null
        val code = root.field("code")?.asLongOrNull()
        if (code != null && code != 0L) return null
        val dataEl = root.field("data")
        if (dataEl == null || dataEl is kotlinx.serialization.json.JsonNull) return emptyList()
        dataEl.jsonArray()?.let { arr -> return arr.mapNotNull { it.jsonObj() } }
        val obj = dataEl.jsonObj() ?: return null
        val inner = obj.field("items")?.jsonArray() ?: obj.field("list")?.jsonArray() ?: obj.field("data")?.jsonArray()
        return inner?.mapNotNull { it.jsonObj() } ?: emptyList()
    }

    fun parseDailyBills(root: JsonObject?): List<KimiDailyBill>? {
        val rows = billRowsOrNull(root) ?: return null
        return rows.mapNotNull { o ->
            val dayRaw = o.field("date")
            val dayStr = (dayRaw?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }?.trim()).orEmpty()
            val day: String = when {
                Regex("^\\d{4}-\\d{2}-\\d{2}").containsMatchIn(dayStr) -> dayStr.take(10)
                else -> parseTimeToMillis(dayRaw)?.let {
                    Instant.ofEpochMilli(it).atZone(BILLING_ZONE).toLocalDate().toString()
                } ?: return@mapNotNull null
            }
            val total = moneyOf(o, "recharge_fee", "rechargeFee").add(moneyOf(o, "voucher_fee", "voucherFee"))
            KimiDailyBill(day = day, total = total)
        }
    }

    fun parseProductBills(root: JsonObject?): List<KimiProductBill>? {
        val rows = billRowsOrNull(root) ?: return null
        return rows.mapNotNull { o ->
            val product = o.str("product") ?: o.str("model") ?: return@mapNotNull null
            if (product.isBlank()) return@mapNotNull null
            val total = moneyOf(o, "recharge_fee", "rechargeFee").add(moneyOf(o, "voucher_fee", "voucherFee"))
            KimiProductBill(product = product, productType = o.str("product_type") ?: o.str("productType"), total = total)
        }
    }

    /** 返回 Triple(本页 Token/调用聚合, nextCursor, hasMore)。 */
    fun parseRequestsPage(root: JsonObject?): Triple<KimiRequestStats, String?, Boolean>? {
        if (root == null) return null
        val data = root.obj("data") ?: return null
        val arr = data.field("requests")?.jsonArray() ?: return null
        val stats = KimiRequestStats()
        for (el in arr) {
            val o = el.jsonObj() ?: continue
            val model = o.str("model_id") ?: o.str("model") ?: "unknown"
            val pt = o.field("pt")?.asLongOrNull() ?: o.field("input_tokens")?.asLongOrNull()
            val rt = o.field("rt")?.asLongOrNull() ?: o.field("output_tokens")?.asLongOrNull()
            val tokens = when {
                pt != null || rt != null -> (pt ?: 0L) + (rt ?: 0L)
                else -> o.field("total_tokens")?.asLongOrNull() ?: o.field("tokens")?.asLongOrNull()
            }
            val tsMs = parseTimeToMillis(o.field("time") ?: o.field("created_at")) ?: continue
            val day = Instant.ofEpochMilli(tsMs).atZone(BILLING_ZONE).toLocalDate().toString()
            if (tokens != null && tokens > 0L) {
                stats.dayTokens[day] = (stats.dayTokens[day] ?: 0L) + tokens
                stats.modelTokens[model] = (stats.modelTokens[model] ?: 0L) + tokens
            }
            stats.dayCalls[day] = (stats.dayCalls[day] ?: 0L) + 1L
            stats.modelCalls[model] = (stats.modelCalls[model] ?: 0L) + 1L
        }
        val hasMore = data.field("hasMore")?.asBooleanOrNull() ?: data.field("has_more")?.asBooleanOrNull() ?: false
        val nextCursor = (data.field("nextCursor") ?: data.field("next_cursor"))?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }?.takeIf { it.isNotBlank() }
        return Triple(stats, nextCursor, hasMore)
    }

    fun buildUsage(
        dailyBills: List<KimiDailyBill>,
        productBills: List<KimiProductBill>,
        reqAgg: KimiRequestStats,
        currency: String,
        startDay: LocalDate,
        endDay: LocalDate,
        requestsTruncated: Boolean,
    ): KimiConsoleUsage {
        val billByDay = dailyBills.associateBy { it.day }
        val allDays = (billByDay.keys + reqAgg.dayTokens.keys + reqAgg.dayCalls.keys)
            .filter { !it.isNullOrBlank() }
            .toSortedSet()
        val daily = allDays.map { day ->
            DailyPoint(
                day = day,
                cost = (billByDay[day]?.total ?: BigDecimal.ZERO).toPlainString(),
                tokens = reqAgg.dayTokens[day],
                calls = reqAgg.dayCalls[day]?.takeIf { it > 0L },
            )
        }

        val costByModel = linkedMapOf<String, BigDecimal>()
        for (p in productBills) {
            costByModel[p.product] = (costByModel[p.product] ?: BigDecimal.ZERO).add(p.total)
        }
        val allModels = (costByModel.keys + reqAgg.modelCalls.keys + reqAgg.modelTokens.keys)
        val models = allModels.map { name ->
            ModelUsage(
                name = name,
                cost = (costByModel[name] ?: BigDecimal.ZERO).stripTrailingZeros().toPlainString(),
                tokens = reqAgg.modelTokens[name],
                calls = reqAgg.modelCalls[name]?.takeIf { it > 0L },
            )
        }.sortedWith(compareByDescending<ModelUsage> { it.cost.toBigDecimalOrNull() ?: BigDecimal.ZERO }.thenByDescending { it.tokens ?: 0L })

        val totalCost = dailyBills.fold(BigDecimal.ZERO) { acc, b -> acc.add(b.total) }
        val yesterdayKey = endDay.toString()
        val yesterdayCost = billByDay[yesterdayKey]?.total
        val totalTokens = reqAgg.dayTokens.values.fold(0L) { a, b -> a + b }

        val summary = UsageSummary(
            todayCost = yesterdayCost?.let { MetricValue(it.toPlainString(), currency, "昨日消费") },
            monthCost = MetricValue(totalCost.toPlainString(), currency, "近 30 天消费"),
            todayTokens = reqAgg.dayTokens[yesterdayKey],
            monthTokens = if (totalTokens > 0L) totalTokens else null,
            note = "账单 T+1 出账：近 30 天为 ${startDay} 至 ${endDay}（UTC+8 自然日）",
        )
        return KimiConsoleUsage(daily = daily, modelUsage = models, usageSummary = summary)
    }
}

object KimiParser {
    fun parseBalance(root: JsonObject?): KimiBalance? {
        if (root == null) return null
        if (root.field("status")?.asBooleanOrNull() == false) return null
        val data = root.obj("data") ?: root
        val available = data.field("available_balance")?.asBigDecimalOrNull() ?: return null
        val voucher = data.field("voucher_balance")?.asBigDecimalOrNull() ?: BigDecimal.ZERO
        val cash = data.field("cash_balance")?.asBigDecimalOrNull() ?: available.subtract(voucher)
        return KimiBalance(available = available, voucher = voucher, cash = cash)
    }

    fun parseCodingUsage(root: JsonObject?): KimiCodingUsage? {
        if (root == null) return null
        val data = root.obj("data") ?: root
        val byKey = LinkedHashMap<String, KimiWindow>()

        val limits = data.field("limits")?.jsonArray()
        if (limits != null) {
            for (el in limits) {
                val item = el.jsonObj() ?: continue
                val winObj = item.obj("window")
                val minutes = windowMinutes(winObj)
                val (key, label) = windowLabelFromMinutes(minutes)
                    .let { if (winObj == null) "extra_${byKey.size}" to (item.str("name") ?: "频率窗口") else it }
                val detail = item.obj("detail") ?: item
                val w = parseCountWindow(key, label, detail) ?: continue
                byKey.putIfAbsent(key, w)
            }
        }
        val usageBlock = data.obj("usage")
        if (usageBlock != null && !byKey.containsKey("7d")) {
            parseCountWindow("7d", "每周额度", usageBlock)?.let { byKey["7d"] = it }
        }
        val totalQuota = data.obj("totalQuota")
        if (totalQuota != null && !byKey.containsKey("month_total")) {
            parseCountWindow("month_total", "月度总额度", totalQuota)?.let { byKey["month_total"] = it }
        }

        val usagesEl = data.field("usages")
        when (usagesEl) {
            is JsonObject -> {
                for ((rawKey, el) in usagesEl) {
                    val (key, label) = ratioKeyInfo(rawKey)
                    val w = parseRatioWindow(key, label, el) ?: continue
                    byKey.putIfAbsent(key, w)
                }
            }
            is JsonArray -> {
                for (el in usagesEl) {
                    val o = el.jsonObj() ?: continue
                    val rawKey = o.str("key") ?: o.str("type") ?: o.str("name") ?: o.str("id") ?: continue
                    val (key, label) = ratioKeyInfo(rawKey)
                    val w = parseRatioWindow(key, label, o) ?: continue
                    byKey.putIfAbsent(key, w)
                }
            }
            else -> Unit
        }

        val rawLevel = data.obj("user")?.obj("membership")?.str("level")
            ?: data.obj("membership")?.str("level")
            ?: data.str("membershipLevel")
        val membershipLabel = rawLevel?.let { humanizeMembership(it) }
        if (byKey.isEmpty()) return null
        return KimiCodingUsage(membershipLabel = membershipLabel, windows = byKey.values.toList())
    }

    private fun windowMinutes(window: JsonObject?): Long? {
        val d = window?.field("duration")?.asBigDecimalOrNull()?.toLong() ?: return null
        val unit = window.str("timeUnit")?.uppercase(Locale.ROOT).orEmpty()
        return when {
            unit.contains("MINUTE") -> d
            unit.contains("HOUR") -> d * 60L
            unit.contains("DAY") -> d * 1440L
            unit.contains("SECOND") && d % 60L == 0L -> d / 60L
            else -> null
        }
    }

    private fun windowLabelFromMinutes(m: Long?): Pair<String, String> = when {
        m == 300L -> "5h" to "5 小时窗口"
        m == 10080L -> "7d" to "7 天窗口"
        m != null && m % 1440L == 0L -> "day_${m / 1440L}" to "${m / 1440L} 天窗口"
        m != null && m % 60L == 0L -> "hour_${m / 60L}" to "${m / 60L} 小时窗口"
        m != null -> "min_$m" to "$m 分钟窗口"
        else -> "window" to "频率窗口"
    }

    private fun ratioKeyInfo(rawKey: String): Pair<String, String> = when (rawKey.trim().lowercase(Locale.ROOT)) {
        "limit_5h", "5h" -> "5h" to "5 小时窗口"
        "limit_7d", "limit_week", "weekly", "7d" -> "7d" to "7 天窗口"
        "limit_month_total", "month_total", "monthly" -> "month_total" to "月度总额度"
        "limit_month_code", "month_code" -> "month_code" to "月度编码额度"
        else -> "extra_$rawKey" to rawKey
    }

    private fun firstDec(o: JsonObject, vararg keys: String): BigDecimal? {
        for (k in keys) o.field(k)?.asBigDecimalOrNull()?.let { return it }
        return null
    }

    private fun resetOf(o: JsonObject): Long? =
        parseTimeToMillis(o.field("reset_time") ?: o.field("resetTime") ?: o.field("reset_at") ?: o.field("resetAt"))

    private fun parseCountWindow(key: String, label: String, o: JsonObject): KimiWindow? {
        val limit = firstDec(o, "limit", "total", "cap")
        val used = firstDec(o, "used", "consumed")
        val remaining = firstDec(o, "remaining", "left", "available")
            ?: if (limit != null && used != null) limit.subtract(used) else null
        if (limit == null && used == null && remaining == null) return null
        return KimiWindow(key, label, limit, used, remaining, null, resetOf(o))
    }

    private fun parseRatioWindow(key: String, label: String, el: JsonElement?): KimiWindow? {
        val o = el.jsonObj() ?: return null
        val ratioRaw = o.field("used_ratio")?.asBigDecimalOrNull() ?: o.field("usedRatio")?.asBigDecimalOrNull()
        val usedRatio = ratioRaw?.let {
            val d = it.toDouble()
            val frac = if (d > 1.0 && d <= 100.0) d / 100.0 else d
            frac.toFloat().coerceIn(0f, 1f)
        }
        val limit = firstDec(o, "limit", "total")
        val used = firstDec(o, "used")
        val remaining = firstDec(o, "remaining")
        if (usedRatio == null && limit == null && remaining == null) return null
        return KimiWindow(key, label, limit, used, remaining, usedRatio, resetOf(o))
    }

    private fun humanizeMembership(raw: String): String {
        val body = raw.trim().removePrefix("LEVEL_")
        if (body.isEmpty()) return raw
        return body.split('_').filter { it.isNotBlank() }
            .joinToString(" ") { w -> w.lowercase(Locale.ROOT).replaceFirstChar { ch -> ch.uppercaseChar() } }
    }

    private fun money(d: BigDecimal): String = d.setScale(2, RoundingMode.HALF_UP).toPlainString()

    fun buildSnapshot(
        account: QuotaAccount,
        balance: KimiBalance?,
        coding: KimiCodingUsage?,
        region: Region,
        currency: String,
        status: SnapshotStatus,
        staleNote: String?,
        now: Long,
        daily: List<DailyPoint> = emptyList(),
        modelUsage: List<ModelUsage> = emptyList(),
        usage: UsageSummary? = null,
        hasWebSession: Boolean = false,
    ): QuotaSnapshot {
        val breakdown = mutableListOf<MetricItem>()
        val bars = mutableListOf<QuotaBar>()

        if (balance != null) {
            breakdown += MetricItem("现金余额", "$currency${money(balance.cash)}", if (balance.cash < BigDecimal.ZERO) MetricTone.DANGER else MetricTone.NORMAL)
            breakdown += MetricItem("代金券余额", "$currency${money(balance.voucher)}", MetricTone.GOOD)
            if (balance.cash < BigDecimal.ZERO) {
                breakdown += MetricItem("账户状态", "现金余额为负，可用余额仅含代金券", MetricTone.WARN)
            }
        }
        if (usage?.monthCost != null) {
            breakdown += MetricItem("近 30 天消费（已出账）", "$currency${usage.monthCost.amount}", MetricTone.NORMAL)
        }
        if (usage?.todayCost != null) {
            breakdown += MetricItem("昨日消费", "$currency${usage.todayCost.amount}", MetricTone.MUTED)
        }

        coding?.let { c ->
            c.membershipLabel?.let { lvl -> breakdown += MetricItem("Kimi Code 会员", lvl, MetricTone.MUTED) }
            for (w in c.windows) {
                val usedFrac = w.usedFraction() ?: continue
                val pctText = w.remainingPercentText() ?: "-"
                val tone = when {
                    usedFrac >= 0.95f -> MetricTone.DANGER
                    usedFrac >= 0.8f -> MetricTone.WARN
                    else -> MetricTone.NORMAL
                }
                val text: String = if (w.limit != null && (w.remaining != null || w.used != null) && w.limit.compareTo(BigDecimal(100)) != 0) {
                    val rem = w.remaining ?: w.limit.subtract(w.used ?: BigDecimal.ZERO)
                    "剩余 ${formatCount(rem, 2)} / ${formatCount(w.limit, 2)}（剩余 $pctText%）"
                } else {
                    "剩余 $pctText%"
                }
                val caption = buildList {
                    if (w.key == "month_code") add("包含在月度总额度内")
                    w.resetAtMs?.let { ts ->
                        add("重置于 " + SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(ts)))
                    }
                }.takeIf { it.isNotEmpty() }?.joinToString(" · ")
                bars += QuotaBar(label = w.label, progress = usedFrac, text = text, caption = caption, tone = tone)
            }
        }

        val primary: MetricValue = when {
            balance != null -> MetricValue(money(balance.available), currency, "可用余额")
            usage?.monthCost != null -> usage.monthCost
            coding != null -> {
                val first = coding.windows.firstOrNull { it.key == "5h" } ?: coding.windows.first()
                MetricValue(first.remainingPercentText() ?: "0", "%", "${first.label}剩余")
            }
            else -> MetricValue(null, currency, "余额")
        }

        val subtitle = when {
            balance != null && coding != null -> "Kimi 开放平台 + Kimi Code（${region.displayName}）"
            balance != null -> "Kimi 开放平台（${region.displayName}）"
            hasWebSession && usage != null -> "Kimi 开放平台 · 账单明细（${region.displayName}）"
            coding != null -> "Kimi Code 编程套餐（${region.displayName}）"
            else -> "Kimi"
        }

        return QuotaSnapshot(
            accountId = account.id,
            title = account.label.ifBlank { "Kimi" },
            subtitle = subtitle,
            primary = primary,
            breakdown = breakdown,
            bars = bars,
            usage = usage,
            status = status,
            staleNote = staleNote,
            fetchedAt = now,
            lastSuccessAt = now,
            daily = daily,
            modelUsage = modelUsage,
            detailNote = "口径：按日/按模型消费来自开放平台账单（金额 = 现金 + 代金券实扣，单位已换算为元），官方 T+1 早 7:00（UTC+8）出账，因此按日最新一天为昨天；模型 Tokens 与调用次数来自逐笔请求明细。",
        )
    }
}
