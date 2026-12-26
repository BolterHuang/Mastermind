package com.mastermind.dashboard.data.remote.provider

import com.mastermind.dashboard.data.model.AccountConfig
import com.mastermind.dashboard.data.model.ActionResult
import com.mastermind.dashboard.data.model.DailyPoint
import com.mastermind.dashboard.data.model.ExpiryInfo
import com.mastermind.dashboard.data.model.HeaderPair
import com.mastermind.dashboard.data.model.MetricItem
import com.mastermind.dashboard.data.model.MetricTone
import com.mastermind.dashboard.data.model.MetricValue
import com.mastermind.dashboard.data.model.ModelUsage
import com.mastermind.dashboard.data.model.ProviderKind
import com.mastermind.dashboard.data.model.QuickActionId
import com.mastermind.dashboard.data.model.QuotaAccount
import com.mastermind.dashboard.data.model.QuotaBar
import com.mastermind.dashboard.data.model.QuotaSnapshot
import com.mastermind.dashboard.data.model.RefreshOutcome
import com.mastermind.dashboard.data.model.SnapshotStatus
import com.mastermind.dashboard.data.model.StoredCredentials
import com.mastermind.dashboard.data.model.UsageSummary
import com.mastermind.dashboard.data.remote.HttpClient
import com.mastermind.dashboard.data.remote.HttpReply
import com.mastermind.dashboard.data.remote.asBigDecimalOrNull
import com.mastermind.dashboard.data.remote.asBooleanOrNull
import com.mastermind.dashboard.data.remote.asLongOrNull
import com.mastermind.dashboard.data.remote.daysUntil
import com.mastermind.dashboard.data.remote.extractErrorMessage
import com.mastermind.dashboard.data.remote.field
import com.mastermind.dashboard.data.remote.findKey
import com.mastermind.dashboard.data.remote.formatCount
import com.mastermind.dashboard.data.remote.jsonObj
import com.mastermind.dashboard.data.remote.money
import com.mastermind.dashboard.data.remote.parseJsonObjectOrNull
import com.mastermind.dashboard.data.remote.str
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import java.math.BigDecimal
import java.math.RoundingMode

class Sub2ApiRelayAdapter : ProviderAdapter {
    override val kind = ProviderKind.RELAY_SUB2API

    override fun validate(account: QuotaAccount, creds: StoredCredentials): String? {
        if (account.config.baseUrl.isBlank()) return "请填写 Sub2API 站点根地址（https://…）"
        if (creds.apiKey.isBlank() && creds.accessToken.isBlank()) {
            return "请填写 API Key（sk-…），或在 App 内登录站点授权"
        }
        return null
    }

    override suspend fun refresh(account: QuotaAccount, creds: StoredCredentials): RefreshOutcome = coroutineScope {
        val now = System.currentTimeMillis()
        val base = HttpClient.normalizeBaseUrl(account.config.baseUrl)
        val insecure = account.config.allowInsecureHttp
        val notes = mutableListOf<String>()
        var workingCreds = creds
        var partial = false
        var authFailedKey = false
        var anySuccess = false
        var usage: Sub2Usage? = null
        var accountInfo: Sub2AccountInfo? = null
        var checkin: Sub2CheckinStatus? = null
        var sessionValid = false
        var sessionError: String? = null

        // 站点名仅用于展示：与主查询并行且最多等 3 秒，避免站点首页/设置接口卡慢拖垮自动刷新
        val siteNameDeferred = async {
            runCatching { withTimeoutOrNull(3_000) { fetchSiteName(base, insecure) } }.getOrNull()
        }

        if (creds.apiKey.isNotBlank()) {
            try {
                val resp = HttpClient.get(
                    "$base/v1/usage?days=30&timezone=Asia/Shanghai",
                    listOf(HeaderPair("Authorization", "Bearer ${creds.apiKey.trim()}")),
                    insecure,
                )
                if (resp.isSuccessful) {
                    val root = resp.body.parseJsonObjectOrNull()
                    if (root != null) {
                        usage = Sub2ApiParser.parseUsage(root)
                        if (usage != null) anySuccess = true else {
                            partial = true
                            notes += "用量返回字段无法识别"
                        }
                    }
                } else if (resp.code == 401 || resp.code == 403) {
                    authFailedKey = true
                    notes += "API Key 无效：${extractErrorMessage(resp.body) ?: "HTTP ${resp.code}"}"
                } else {
                    partial = true
                    notes += "Key 用量查询失败（HTTP ${resp.code}）"
                }
            } catch (e: Exception) {
                partial = true
                notes += "Key 用量网络错误：${e.friendlyMessage()}"
            }
        }

        if (workingCreds.accessToken.isNotBlank()) {
            val me = callSession(base, insecure, workingCreds, "GET", "/api/v1/auth/me")
            workingCreds = me.creds
            if (me.ok && me.data != null) {
                sessionValid = true
                accountInfo = Sub2ApiParser.parseAccountInfo(me.data)
                anySuccess = true
                val st = callSession(base, insecure, workingCreds, "GET", "/api/v1/user/checkin")
                workingCreds = st.creds
                if (st.ok && st.data != null) {
                    checkin = Sub2ApiParser.parseCheckinStatus(st.data)
                } else if (st.authExpired) {
                    sessionValid = false
                    sessionError = "网页登录态已过期"
                }
            } else {
                sessionValid = false
                sessionError = if (me.authExpired) "网页登录态已过期，账户余额与签到不可用" else (me.error ?: "账户信息查询失败")
                notes += sessionError!!
            }
        }

        if (!anySuccess) {
            val status = if (authFailedKey && workingCreds.accessToken.isBlank() || (!sessionValid && workingCreds.accessToken.isNotBlank() && authFailedKey)) {
                SnapshotStatus.AUTH_EXPIRED
            } else if (sessionError != null || authFailedKey) SnapshotStatus.AUTH_EXPIRED else SnapshotStatus.NETWORK_ERROR
            return@coroutineScope RefreshOutcome(
                SnapshotSupport.error(account, status, notes.firstOrNull() ?: "Sub2API 查询失败"),
                updatedCredentials = workingCreds.takeIf { it != creds },
            )
        }

        val snap = Sub2ApiParser.buildSnapshot(
            account = account,
            usage = usage,
            accountInfo = accountInfo,
            checkin = checkin,
            sessionValid = sessionValid,
            siteName = siteNameDeferred.await(),
            status = if (partial || notes.isNotEmpty()) SnapshotStatus.PARTIAL else SnapshotStatus.OK,
            staleNote = notes.takeIf { it.isNotEmpty() }?.joinToString("；"),
            lastSuccessAt = now,
            now = now,
        )
        RefreshOutcome(snap, updatedCredentials = workingCreds.takeIf { it != creds })
    }

    override suspend fun runAction(account: QuotaAccount, creds: StoredCredentials, action: QuickActionId): ActionResult {
        if (action != QuickActionId.CHECKIN) return ActionResult(false, "不支持的操作")
        if (creds.accessToken.isBlank()) return ActionResult(false, "请先在 App 内登录站点后再签到")
        val base = HttpClient.normalizeBaseUrl(account.config.baseUrl)
        return try {
            val resp = callSession(base, account.config.allowInsecureHttp, creds, "POST", "/api/v1/user/checkin")
            val newCreds = resp.creds
            if (resp.authExpired) {
                return ActionResult(false, "登录态已过期，请重新登录授权", newCreds.takeIf { it != creds })
            }
            if (resp.ok) {
                val msg = extractErrorMessage(resp.rawBody)?.takeIf { it.isNotBlank() }
                val dataMsg = resp.data?.str("message")
                val reward = resp.data?.field("points")?.asBigDecimalOrNull()
                    ?: resp.data?.field("reward")?.asBigDecimalOrNull()
                    ?: resp.data?.field("credits")?.asBigDecimalOrNull()
                val text = buildString {
                    append(dataMsg ?: msg ?: "签到成功")
                    if (reward != null && reward > BigDecimal.ZERO) append("（+${reward.money(2)}）")
                }
                ActionResult(true, text, newCreds.takeIf { it != creds })
            } else {
                val msg = resp.error ?: "签到失败"
                val already = listOf("已签到", "已签", "已经签到", "already", "checked").any { msg.contains(it, ignoreCase = true) }
                ActionResult(already, if (already) "今日已签到" else "签到失败：$msg", newCreds.takeIf { it != creds })
            }
        } catch (e: Exception) {
            ActionResult(false, "签到请求失败：${e.friendlyMessage()}")
        }
    }

    private suspend fun fetchSiteName(base: String, insecure: Boolean): String? {
        val resp = HttpClient.get("$base/", allowInsecureHttp = insecure)
        val html = resp.body
        val m = Regex("\"site_name\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"").find(html)
        if (m != null) return m.groupValues[1].replace("\\\"", "\"")
        val pub = HttpClient.get("$base/api/v1/settings/public", allowInsecureHttp = insecure)
        if (pub.isSuccessful) {
            val root = pub.body.parseJsonObjectOrNull()
            return (root?.field("data") ?: root)?.str("site_name")
        }
        return null
    }

    private data class SessionCall(
        val ok: Boolean,
        val authExpired: Boolean,
        val data: JsonObject?,
        val error: String?,
        val rawBody: String,
        val creds: StoredCredentials,
    )

    /** 带 401 自动 refresh 的 Sub2API 会话调用（进程内串行由 adapter 内单次刷新保证）。 */
    private suspend fun callSession(
        base: String,
        insecure: Boolean,
        creds: StoredCredentials,
        method: String,
        path: String,
        body: String? = null,
    ): SessionCall {
        var c = creds
        var resp = sendWithToken(base, insecure, method, path, body, c.accessToken)
        if (resp.code == 401 && c.refreshToken.isNotBlank()) {
            val refreshed = tryRefresh(base, insecure, c)
            if (refreshed != null) {
                c = refreshed
                resp = sendWithToken(base, insecure, method, path, body, c.accessToken)
            }
        }
        if (resp.code == 401 || resp.code == 403) {
            return SessionCall(false, true, null, "HTTP ${resp.code}", resp.body, c)
        }
        if (!resp.isSuccessful) {
            return SessionCall(false, false, null, extractErrorMessage(resp.body) ?: "HTTP ${resp.code}", resp.body, c)
        }
        val root = resp.body.parseJsonObjectOrNull()
        if (root == null) return SessionCall(false, false, null, "返回不是合法 JSON", resp.body, c)
        val code = root.field("code")?.asLongOrNull()
        val ok = code == 0L || code == null
        if (!ok) {
            val msg = root.str("message") ?: "code=$code"
            return SessionCall(false, false, null, msg, resp.body, c)
        }
        val data = (root.field("data") ?: root).jsonObj()
        return SessionCall(true, false, data, null, resp.body, c)
    }

    private suspend fun sendWithToken(
        base: String, insecure: Boolean, method: String, path: String, body: String?, token: String,
    ): HttpReply {
        val headers = listOf(HeaderPair("Authorization", "Bearer $token"))
        return if (method == "POST") {
            HttpClient.postJson("$base$path", headers, body ?: "{}", insecure)
        } else {
            HttpClient.get("$base$path", headers, insecure)
        }
    }

    private suspend fun tryRefresh(base: String, insecure: Boolean, creds: StoredCredentials): StoredCredentials? {
        return try {
            val resp = HttpClient.postJson(
                "$base/api/v1/auth/refresh",
                body = """{"refresh_token":"${creds.refreshToken.replace("\"", "\\\"")}"}""",
                allowInsecureHttp = insecure,
            )
            if (!resp.isSuccessful) return null
            val root = resp.body.parseJsonObjectOrNull() ?: return null
            if (root.field("code")?.asLongOrNull() != 0L) return null
            val data = root.field("data")?.jsonObj() ?: return null
            val newAccess = data.str("access_token")?.takeIf { it.isNotBlank() } ?: return null
            val newRefresh = data.str("refresh_token")?.takeIf { it.isNotBlank() } ?: creds.refreshToken
            val expiresIn = data.field("expires_in")?.asLongOrNull() ?: 0L
            creds.copy(
                accessToken = newAccess,
                refreshToken = newRefresh,
                expiresAt = if (expiresIn > 0) System.currentTimeMillis() + expiresIn * 1000L else 0L,
            )
        } catch (_: Exception) {
            null
        }
    }

    companion object {
        fun defaultConfig(): AccountConfig = AccountConfig(
            baseUrl = "",
            currencySymbol = "$",
        )
    }
}

data class Sub2Quota(
    val limit: BigDecimal?,
    val used: BigDecimal?,
    val remaining: BigDecimal?,
)

data class Sub2RateLimit(
    val window: String,
    val limit: BigDecimal,
    val used: BigDecimal,
    val resetAt: Long?,
)

data class Sub2SubscriptionWindows(
    val dailyUsage: BigDecimal?,
    val dailyLimit: BigDecimal?,
    val weeklyUsage: BigDecimal?,
    val weeklyLimit: BigDecimal?,
    val monthlyUsage: BigDecimal?,
    val monthlyLimit: BigDecimal?,
)

data class Sub2Usage(
    val mode: String = "wallet",
    val planName: String? = null,
    val balance: BigDecimal? = null,
    val quota: Sub2Quota? = null,
    val rateLimits: List<Sub2RateLimit> = emptyList(),
    val subscription: Sub2SubscriptionWindows? = null,
    val expiresAt: Long? = null,
    val daysUntilExpiry: Int? = null,
    val statusText: String? = null,
    val isValid: Boolean = true,
    val daily: List<DailyPoint> = emptyList(),
    val modelUsage: List<ModelUsage> = emptyList(),
    val todayCost: BigDecimal? = null,
    val totalCost: BigDecimal? = null,
    val totalTokens: Long? = null,
)

data class Sub2AccountInfo(
    val balance: BigDecimal? = null,
    val username: String? = null,
    val concurrency: Int? = null,
)

data class Sub2CheckinStatus(
    val alreadyCheckedIn: Boolean = false,
    val consecutiveDays: Int? = null,
    val todayReward: String? = null,
)

object Sub2ApiParser {

    fun parseUsage(root: JsonObject): Sub2Usage? {
        val obj = (root.field("data") ?: root).jsonObj() ?: return null
        // 必须至少命中一个业务字段，避免把错误 JSON 当成功
        val known = listOf("mode", "quota", "balance", "subscription", "rate_limits", "planName", "plan_name", "daily_usage")
        if (known.none { obj.field(it) != null }) {
            // 有些环境包裹 data.usage
            val nested = obj.field("usage")?.jsonObj() ?: return null
            return parseUsage(nested)
        }
        val mode = obj.str("mode") ?: if (obj.field("quota") != null) "quota_limited" else "wallet"
        val quotaObj = obj.field("quota")?.jsonObj()
        val quota = if (quotaObj != null) Sub2Quota(
            limit = quotaObj.field("limit")?.asBigDecimalOrNull(),
            used = quotaObj.field("used")?.asBigDecimalOrNull(),
            remaining = quotaObj.field("remaining")?.asBigDecimalOrNull(),
        ) else null
        val rateLimits = (obj.field("rate_limits") as? JsonArray)?.mapNotNull { el ->
            val o = el.jsonObj() ?: return@mapNotNull null
            val limit = o.field("limit")?.asBigDecimalOrNull() ?: return@mapNotNull null
            Sub2RateLimit(
                window = o.str("window") ?: "window",
                limit = limit,
                used = o.field("used")?.asBigDecimalOrNull() ?: BigDecimal.ZERO,
                resetAt = com.mastermind.dashboard.data.remote.parseTimeToMillis(o.field("reset_at")),
            )
        }.orEmpty()
        val subObj = obj.field("subscription")?.jsonObj()
        val sub = if (subObj != null) Sub2SubscriptionWindows(
            dailyUsage = subObj.field("daily_usage_usd")?.asBigDecimalOrNull(),
            dailyLimit = subObj.field("daily_limit_usd")?.asBigDecimalOrNull(),
            weeklyUsage = subObj.field("weekly_usage_usd")?.asBigDecimalOrNull(),
            weeklyLimit = subObj.field("weekly_limit_usd")?.asBigDecimalOrNull(),
            monthlyUsage = subObj.field("monthly_usage_usd")?.asBigDecimalOrNull(),
            monthlyLimit = subObj.field("monthly_limit_usd")?.asBigDecimalOrNull(),
        ) else null
        val dailyRaw = obj.field("daily_usage") as? JsonArray
        val daily = dailyRaw?.mapNotNull { parseDailyPoint(it) }.orEmpty()
        val models = (obj.field("model_stats") as? JsonArray)?.mapNotNull { parseModelStat(it) }.orEmpty()
        val today = java.time.LocalDate.now().toString()
        val todayCost = daily.firstOrNull { it.day == today }?.cost?.toBigDecimalOrNull()
            ?: daily.lastOrNull()?.cost?.toBigDecimalOrNull()
        val totalCost = daily.mapNotNull { it.cost.toBigDecimalOrNull() }.fold(BigDecimal.ZERO) { a, b -> a + b }
            .takeIf { daily.isNotEmpty() }
        val totalTokens = daily.sumOf { it.tokens ?: 0L }.takeIf { daily.isNotEmpty() }
        return Sub2Usage(
            mode = mode,
            planName = obj.str("planName") ?: obj.str("plan_name"),
            balance = obj.field("balance")?.asBigDecimalOrNull(),
            quota = quota,
            rateLimits = rateLimits,
            subscription = sub,
            expiresAt = com.mastermind.dashboard.data.remote.parseTimeToMillis(obj.field("expires_at")),
            daysUntilExpiry = obj.field("days_until_expiry")?.asLongOrNull()?.toInt(),
            statusText = obj.str("status"),
            isValid = obj.field("isValid")?.asBooleanOrNull() ?: obj.field("is_valid")?.asBooleanOrNull() ?: true,
            daily = daily,
            modelUsage = models,
            todayCost = todayCost,
            totalCost = totalCost,
            totalTokens = totalTokens,
        )
    }

    private fun normalizeDay(o: JsonObject): String? {
        val raw = (o.field("date") ?: o.field("day") ?: o.field("usage_date"))?.let { it.toString().trim('"') } ?: return null
        Regex("(\\d{4}-\\d{2}-\\d{2})").find(raw)?.let { return it.groupValues[1] }
        return com.mastermind.dashboard.data.remote.parseTimeToMillis(o.field("date") ?: o.field("day"))?.let { ms ->
            java.time.Instant.ofEpochMilli(ms).atZone(java.time.ZoneId.systemDefault()).toLocalDate().toString()
        }
    }

    private fun parseDailyPoint(el: JsonElement): DailyPoint? {
        val o = el.jsonObj() ?: return null
        val day = normalizeDay(o) ?: return null
        val cost = listOf("cost_usd", "usage_usd", "actual_cost", "cost", "amount", "total_cost")
            .firstNotNullOfOrNull { k -> o.field(k)?.asBigDecimalOrNull() } ?: BigDecimal.ZERO
        val tokens = listOf("tokens", "total_tokens", "token_count").firstNotNullOfOrNull { k -> o.field(k)?.asLongOrNull() }
        val calls = listOf("requests", "request_count", "calls").firstNotNullOfOrNull { k -> o.field(k)?.asLongOrNull() }
        return DailyPoint(day = day, cost = cost.toPlainString(), tokens = tokens, calls = calls)
    }

    private fun parseModelStat(el: JsonElement): ModelUsage? {
        val o = el.jsonObj() ?: return null
        val name = o.str("model") ?: o.str("name") ?: o.str("model_name") ?: return null
        val cost = listOf("cost_usd", "actual_cost", "cost", "amount", "total_cost")
            .firstNotNullOfOrNull { k -> o.field(k)?.asBigDecimalOrNull() } ?: BigDecimal.ZERO
        val tokens = listOf("tokens", "total_tokens", "token_count").firstNotNullOfOrNull { k -> o.field(k)?.asLongOrNull() }
        val calls = listOf("requests", "request_count", "calls").firstNotNullOfOrNull { k -> o.field(k)?.asLongOrNull() }
        return ModelUsage(name = name, cost = cost.toPlainString(), tokens = tokens, calls = calls)
    }

    fun parseAccountInfo(data: JsonObject): Sub2AccountInfo = Sub2AccountInfo(
        balance = data.field("balance")?.asBigDecimalOrNull(),
        username = data.str("username") ?: data.str("email"),
        concurrency = data.field("concurrency")?.asLongOrNull()?.toInt(),
    )

    fun parseCheckinStatus(data: JsonObject): Sub2CheckinStatus {
        val obj = (data.field("status") ?: data).jsonObj() ?: data
        val boolKeys = obj.keys.filter { k ->
            val l = k.lowercase()
            (l.contains("check") || l.contains("signed")) && !l.contains("days") && !l.contains("count")
        }
        val checked = boolKeys.firstNotNullOfOrNull { obj.field(it)?.asBooleanOrNull() } ?: false
        val streak = listOf("consecutive_days", "streak", "continuous_days", "checkin_days", "total_days")
            .firstNotNullOfOrNull { obj.field(it)?.asLongOrNull()?.toInt() }
        val reward = listOf("today_reward", "reward", "credits", "points")
            .firstNotNullOfOrNull { obj.field(it)?.asBigDecimalOrNull() }?.money(2)
        return Sub2CheckinStatus(alreadyCheckedIn = checked, consecutiveDays = streak, todayReward = reward)
    }

    fun buildSnapshot(
        account: QuotaAccount,
        usage: Sub2Usage?,
        accountInfo: Sub2AccountInfo?,
        checkin: Sub2CheckinStatus?,
        sessionValid: Boolean,
        siteName: String?,
        status: SnapshotStatus,
        staleNote: String?,
        lastSuccessAt: Long,
        now: Long = System.currentTimeMillis(),
    ): QuotaSnapshot {
        val usd = "$"
        val breakdown = mutableListOf<MetricItem>()
        val bars = mutableListOf<QuotaBar>()
        var primary: MetricValue? = null
        var subtitle: String? = siteName
        var nearestExpiry: ExpiryInfo? = null

        val quotaPrimary = usage?.let { u ->
            when {
                u.mode == "quota_limited" && u.quota != null -> {
                    val q = u.quota
                    val remaining = q.remaining ?: if (q.limit != null && q.used != null) q.limit - q.used else null
                    if (remaining != null) MetricValue(remaining.toPlainString(), usd, "Key 剩余额度") else null
                }
                u.subscription != null -> {
                    val s = u.subscription
                    val monthlyRemain = if (s.monthlyLimit != null && s.monthlyLimit > BigDecimal.ZERO) {
                        s.monthlyLimit - (s.monthlyUsage ?: BigDecimal.ZERO)
                    } else null
                    monthlyRemain?.let { MetricValue(it.toPlainString(), usd, "本月剩余（订阅）") }
                }
                else -> u.balance?.let { MetricValue(it.toPlainString(), usd, "钱包余额") }
            }
        }

        if (usage != null) {
            val plan = usage.planName
            if (!plan.isNullOrBlank()) {
                subtitle = listOfNotNull(siteName, plan).joinToString(" · ")
            }
            if (usage.subscription != null) {
                val s = usage.subscription
                fun addWindow(label: String, used: BigDecimal?, limit: BigDecimal?, note: String? = null) {
                    if (limit == null || limit <= BigDecimal.ZERO) return
                    val u = used ?: BigDecimal.ZERO
                    val fraction = (u.divide(limit, 4, RoundingMode.HALF_UP).toFloat()).coerceIn(0f, 1f)
                    val remain = (limit - u).coerceAtLeast(BigDecimal.ZERO)
                    val tone = when {
                        fraction >= 0.95f -> MetricTone.DANGER
                        fraction >= 0.8f -> MetricTone.WARN
                        else -> MetricTone.NORMAL
                    }
                    bars += QuotaBar(
                        label = label,
                        progress = fraction,
                        text = "剩余 $usd${remain.money(2)} · 已用 $usd${u.money(2)} / $usd${limit.money(2)}",
                        caption = note,
                        tone = tone,
                    )
                }
                addWindow("每日窗口", s.dailyUsage, s.dailyLimit)
                addWindow("每周窗口", s.weeklyUsage, s.weeklyLimit)
                addWindow("每月窗口", s.monthlyUsage, s.monthlyLimit)
            }
            if (usage.quota != null) {
                val q = usage.quota
                val remaining = q.remaining ?: if (q.limit != null && q.used != null) q.limit - q.used else null
                breakdown += MetricItem("Key 额度剩余", "$usd${remaining?.money(2) ?: "-"}", MetricTone.GOOD)
                if (q.limit != null) {
                    breakdown += MetricItem("Key 已用 / 上限", "$usd${(q.used ?: BigDecimal.ZERO).money(2)} / $usd${q.limit.money(2)}")
                    SnapshotSupport.barFromRemaining(q.limit, remaining, "Key 配额", usd)?.let { bars += it }
                }
            }
            for (rl in usage.rateLimits) {
                if (rl.limit <= BigDecimal.ZERO) continue
                val fraction = (rl.used.divide(rl.limit, 4, RoundingMode.HALF_UP).toFloat()).coerceIn(0f, 1f)
                val label = when (rl.window.lowercase()) {
                    "5h" -> "5 小时窗口"
                    "1d" -> "每日窗口"
                    "7d" -> "7 天窗口"
                    else -> "${rl.window} 窗口"
                }
                val resetText = rl.resetAt?.let { ts ->
                    val mins = ((ts - now) / 60000.0).coerceAtLeast(0.0)
                    if (mins >= 60) "重置约 ${(mins / 60).toInt()} 小时后" else "重置约 ${maxOf(1, mins.toInt())} 分钟后"
                }
                val tone = when {
                    fraction >= 0.95f -> MetricTone.DANGER
                    fraction >= 0.8f -> MetricTone.WARN
                    else -> MetricTone.NORMAL
                }
                bars += QuotaBar(
                    label = label,
                    progress = fraction,
                    text = "已用 $usd${rl.used.money(2)} / $usd${rl.limit.money(2)}",
                    caption = resetText,
                    tone = tone,
                )
            }
            if (usage.mode == "quota_limited" && usage.quota?.limit != null && usage.quota.limit > BigDecimal.ZERO) {
                if (usage.expiresAt != null) {
                    val days = usage.daysUntilExpiry ?: daysUntil(usage.expiresAt, now)
                    nearestExpiry = ExpiryInfo("Key 到期", usage.expiresAt, days)
                }
                if (usage.statusText != null && usage.statusText != "active") {
                    breakdown += MetricItem("Key 状态", usage.statusText, MetricTone.WARN)
                }
                if (!usage.isValid) breakdown += MetricItem("Key 状态", "已失效", MetricTone.DANGER)
            }
            if (usage.balance != null) {
                breakdown += MetricItem("Key 返回的钱包余额", "$usd${usage.balance.money(2)}", MetricTone.MUTED)
            }
        }

        if (accountInfo != null) {
            if (accountInfo.username != null) breakdown += MetricItem("站点账号", accountInfo.username, MetricTone.MUTED)
            if (accountInfo.concurrency != null) breakdown += MetricItem("并发上限", accountInfo.concurrency.toString())
            if (accountInfo.balance != null) {
                breakdown += MetricItem("账户钱包余额", "$usd${accountInfo.balance.money(2)}", MetricTone.GOOD)
                if (quotaPrimary == null || (usage?.mode == "quota_limited")) {
                    primary = if (usage?.mode == "quota_limited" && quotaPrimary != null) quotaPrimary
                    else MetricValue(accountInfo.balance.toPlainString(), usd, "账户钱包余额")
                } else {
                    primary = MetricValue(accountInfo.balance.toPlainString(), usd, "账户钱包余额")
                }
            }
        }
        if (primary == null) primary = quotaPrimary

        if (checkin != null) {
            val days = checkin.consecutiveDays?.let { "连签 $it 天" }
            val text = when {
                checkin.alreadyCheckedIn -> listOfNotNull("今日已签到", days).joinToString(" · ")
                else -> listOfNotNull("今日未签到", days).joinToString(" · ")
            }
            breakdown += MetricItem("每日签到", text, if (checkin.alreadyCheckedIn) MetricTone.GOOD else MetricTone.NORMAL)
        } else if (accountInfo != null) {
            breakdown += MetricItem("每日签到", "可在卡片按钮一键签到", MetricTone.MUTED)
        }

        val daily = usage?.daily.orEmpty().sortedBy { it.day }
        val today = daily.lastOrNull()
        val usageSummary = if (usage != null && (usage.todayCost != null || usage.totalCost != null)) UsageSummary(
            todayCost = usage.todayCost?.let { MetricValue(it.toPlainString(), usd, "今日消费") },
            monthCost = usage.totalCost?.let { MetricValue(it.toPlainString(), usd, "近 30 天消费") },
            todayTokens = today?.tokens,
            monthTokens = usage.totalTokens,
            note = "来自 /v1/usage（近 30 天）",
        ) else null

        if (usage != null) {
            breakdown += MetricItem("查询视角", "Key 用量（/v1/usage）")
        }
        if (checkin == null && accountInfo == null && usage?.mode == "quota_limited" && usage.quota?.remaining != null) {
            // 仅 Key 额度时，无需额外提示
        }

        return QuotaSnapshot(
            accountId = account.id,
            title = account.label.ifBlank { siteName ?: "Sub2API 中转站" },
            subtitle = subtitle ?: "Sub2API",
            primary = primary,
            breakdown = breakdown,
            bars = bars,
            nearestExpiry = nearestExpiry,
            usage = usageSummary,
            availableActions = if (sessionValid) listOf(QuickActionId.CHECKIN) else emptyList(),
            status = status,
            staleNote = staleNote,
            fetchedAt = now,
            lastSuccessAt = lastSuccessAt,
            daily = daily,
            modelUsage = usage?.modelUsage.orEmpty(),
            detailNote = if (sessionValid) "已登录会话：账户余额 + 签到可用" else "仅 API Key 视角（网页登录后可看账户余额与签到）",
        )
    }
}
