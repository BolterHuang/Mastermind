package com.mastermind.dashboard.data.remote.provider

import com.mastermind.dashboard.data.model.ActionResult
import com.mastermind.dashboard.data.model.ExpiryInfo
import com.mastermind.dashboard.data.model.HeaderPair
import com.mastermind.dashboard.data.model.MetricItem
import com.mastermind.dashboard.data.model.MetricTone
import com.mastermind.dashboard.data.model.MetricValue
import com.mastermind.dashboard.data.model.ProviderKind
import com.mastermind.dashboard.data.model.QuotaAccount
import com.mastermind.dashboard.data.model.QuotaSnapshot
import com.mastermind.dashboard.data.model.RefreshOutcome
import com.mastermind.dashboard.data.model.SnapshotStatus
import com.mastermind.dashboard.data.model.StoredCredentials
import com.mastermind.dashboard.data.remote.HttpClient
import com.mastermind.dashboard.data.remote.asBigDecimalOrNull
import com.mastermind.dashboard.data.remote.asBooleanOrNull
import com.mastermind.dashboard.data.remote.asLongOrNull
import com.mastermind.dashboard.data.remote.extractErrorMessage
import com.mastermind.dashboard.data.remote.field
import com.mastermind.dashboard.data.remote.findKey
import com.mastermind.dashboard.data.remote.jsonObj
import com.mastermind.dashboard.data.remote.money
import com.mastermind.dashboard.data.remote.parseJsonObjectOrNull
import com.mastermind.dashboard.data.remote.str
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import java.math.BigDecimal
import java.util.Locale

class NewApiRelayAdapter : ProviderAdapter {
    override val kind = ProviderKind.RELAY_NEWAPI

    override fun validate(account: QuotaAccount, creds: StoredCredentials): String? {
        if (account.config.baseUrl.isBlank()) return "请填写中转站根地址（https://…）"
        val hasSystem = creds.accessToken.isNotBlank() && account.config.userId.isNotBlank()
        val hasKey = creds.apiKey.isNotBlank()
        if (!hasSystem && !hasKey) {
            return "请填写「系统访问令牌 + 用户 ID」（查账户钱包）或「sk- 令牌」（查令牌额度）"
        }
        return null
    }

    override suspend fun refresh(account: QuotaAccount, creds: StoredCredentials): RefreshOutcome = coroutineScope {
        val now = System.currentTimeMillis()
        val base = HttpClient.normalizeBaseUrl(account.config.baseUrl)
        val insecure = account.config.allowInsecureHttp
        if (base.isBlank()) {
            return@coroutineScope RefreshOutcome(SnapshotSupport.error(account, SnapshotStatus.AUTH_EXPIRED, "缺少站点地址"))
        }
        // 站点名只是展示信息：最多等 3 秒且与主查询并行，避免 /api/status 卡死拖垮整次余额刷新
        val siteNameDeferred = async {
            runCatching {
                withTimeoutOrNull(3_000) {
                    val statusResp = HttpClient.get("$base/api/status", allowInsecureHttp = insecure)
                    if (statusResp.isSuccessful) {
                        val root = statusResp.body.parseJsonObjectOrNull()
                        val data = root?.field("data")
                        data?.str("system_name") ?: data?.str("site_name") ?: root?.str("system_name")
                    } else {
                        null
                    }
                }
            }.getOrNull()
        }

        val hasSystem = creds.accessToken.isNotBlank() && account.config.userId.isNotBlank()
        var staleNote: String? = null
        var status = SnapshotStatus.OK
        var lastError: String? = null
        var authFailed = false

        if (hasSystem) {
            try {
                val resp = HttpClient.get(
                    "$base/api/user/self",
                    listOf(
                        HeaderPair("Authorization", "Bearer ${creds.accessToken.trim()}"),
                        HeaderPair("New-Api-User", account.config.userId.trim()),
                    ),
                    allowInsecureHttp = insecure,
                )
                if (resp.isSuccessful) {
                    val root = resp.body.parseJsonObjectOrNull()
                    val data = root?.field("data")?.jsonObj()
                    val success = root?.field("success")?.asBooleanOrNull()
                    if (data != null && success != false) {
                        val siteName = siteNameDeferred.await()
                        val snap = NewApiParser.buildAccountSnapshot(
                            account, data, siteName, now, lastSuccessAt = now,
                        )
                        if (snap != null) return@coroutineScope RefreshOutcome(snap)
                        lastError = "无法解析账户 quota 字段"
                    } else {
                        lastError = extractErrorMessage(resp.body) ?: "接口返回异常"
                        if (resp.body.contains("未登录") || resp.body.contains("无权") || resp.body.contains("token", true)) {
                            authFailed = true
                        }
                    }
                } else if (resp.code == 401 || resp.code == 403) {
                    authFailed = true
                    lastError = extractErrorMessage(resp.body) ?: "系统访问令牌无效（HTTP ${resp.code}）"
                } else {
                    lastError = extractErrorMessage(resp.body) ?: "HTTP ${resp.code}"
                }
            } catch (e: Exception) {
                lastError = e.friendlyMessage()
            }
            if (!authFailed) status = SnapshotStatus.PARTIAL
            staleNote = "账户钱包查询失败：$lastError"
        }

        if (creds.apiKey.isNotBlank()) {
            try {
                val resp = tryKeyUsage(base, creds.apiKey, insecure)
                if (resp.isSuccessful) {
                    val root = resp.body.parseJsonObjectOrNull()
                    val data = root?.field("data")?.jsonObj()
                    val success = root?.field("success")?.asBooleanOrNull()
                    if (data != null && success != false) {
                        val siteName = siteNameDeferred.await()
                        val snap = NewApiParser.buildTokenSnapshot(account, data, siteName, now)
                        if (snap != null) return@coroutineScope RefreshOutcome(snap)
                        lastError = "无法解析令牌 quota 字段"
                    }
                    authFailed = resp.body.contains("token", true) || resp.body.contains("无权")
                    lastError = extractErrorMessage(resp.body) ?: "接口返回异常"
                } else if (resp.code == 401 || resp.code == 403) {
                    authFailed = true
                    lastError = extractErrorMessage(resp.body) ?: "sk- 令牌无效（HTTP ${resp.code}）"
                } else if (resp.code == 404) {
                    lastError = "站点未提供令牌额度查询接口（/api/usage/token/）"
                } else {
                    lastError = extractErrorMessage(resp.body) ?: "HTTP ${resp.code}"
                }
            } catch (e: Exception) {
                lastError = e.friendlyMessage()
            }
        }

        val finalStatus = if (authFailed) SnapshotStatus.AUTH_EXPIRED else SnapshotStatus.NETWORK_ERROR
        RefreshOutcome(SnapshotSupport.error(account, finalStatus, staleNote ?: "查询失败：${lastError ?: "未知错误"}"))
    }

    private suspend fun tryKeyUsage(base: String, key: String, insecure: Boolean): com.mastermind.dashboard.data.remote.HttpReply {
        val headers = listOf(HeaderPair("Authorization", "Bearer $key"))
        val first = HttpClient.get("$base/api/usage/token/", headers, insecure)
        if (first.code == 404) {
            val second = HttpClient.get("$base/api/token/", headers, insecure)
            if (second.code != 404) return second
            val third = HttpClient.get("$base/api/usage/token", headers, insecure)
            if (third.code != 404) return third
        }
        return first
    }

    override suspend fun runAction(account: QuotaAccount, creds: StoredCredentials, action: com.mastermind.dashboard.data.model.QuickActionId): ActionResult =
        ActionResult(false, "New API 中转站暂不支持该操作")
}

object NewApiParser {
    private fun divisorOf(account: QuotaAccount): BigDecimal =
        account.config.quotaDivisor.toBigDecimalOrNull()?.takeIf { it > BigDecimal.ZERO } ?: BigDecimal(500000)

    private fun currencyOf(account: QuotaAccount): String =
        account.config.currencySymbol.ifBlank { "¥" }

    fun buildAccountSnapshot(
        account: QuotaAccount,
        data: JsonObject,
        siteName: String?,
        now: Long,
        lastSuccessAt: Long,
    ): QuotaSnapshot? {
        val divisor = divisorOf(account)
        val currency = currencyOf(account)
        val quota = data.field("quota")?.asBigDecimalOrNull() ?: return null
        val used = data.field("used_quota")?.asBigDecimalOrNull() ?: BigDecimal.ZERO
        val unlimited = data.field("unlimited_quota")?.asBooleanOrNull() == true
        val amount = quota.divide(divisor, 6, java.math.RoundingMode.HALF_UP)
        val usedAmount = used.divide(divisor, 6, java.math.RoundingMode.HALF_UP)
        val breakdown = mutableListOf<MetricItem>()
        breakdown += MetricItem("历史已用", "$currency${usedAmount.money(2)}")
        breakdown += MetricItem("原始 quota", quota.stripTrailingZeros().toPlainString(), MetricTone.MUTED)
        (data.str("group") ?: data.str("group_name"))?.takeIf { it.isNotBlank() }?.let {
            breakdown += MetricItem("分组", it)
        }
        data.str("username")?.takeIf { it.isNotBlank() }?.let {
            breakdown += MetricItem("账号", it, MetricTone.MUTED)
        }
        val requestCount = data.field("request_count")?.asLongOrNull()
        if (requestCount != null) breakdown += MetricItem("请求次数", requestCount.toString())

        val expiresAtRaw = data.field("expires_at")?.asLongOrNull()
        val expiry = if (expiresAtRaw != null && expiresAtRaw > 0L && expiresAtRaw < 4_000_000_000_000L) {
            val ms = if (expiresAtRaw > 100_000_000_000L) expiresAtRaw else expiresAtRaw * 1000L
            if (ms > now) ExpiryInfo("账户到期", ms, ((ms - now) / 86_400_000.0).let { Math.ceil(it).toInt() }) else null
        } else null

        return QuotaSnapshot(
            accountId = account.id,
            title = account.label.ifBlank { siteName ?: "New API 中转站" },
            subtitle = siteName ?: "New API / One API",
            primary = if (unlimited) MetricValue(null, currency, "无限额度")
            else MetricValue(amount.toPlainString(), currency, "账户余额"),
            breakdown = breakdown,
            nearestExpiry = expiry,
            status = SnapshotStatus.OK,
            fetchedAt = now,
            lastSuccessAt = lastSuccessAt,
            detailNote = "金额 = quota ÷ ${divisor.stripTrailingZeros().toPlainString()}（系统访问令牌 · 整个账户钱包）",
        )
    }

    fun buildTokenSnapshot(
        account: QuotaAccount,
        data: JsonObject,
        siteName: String?,
        now: Long,
    ): QuotaSnapshot? {
        val divisor = divisorOf(account)
        val currency = currencyOf(account)
        val remainRaw = data.field("quota")?.asBigDecimalOrNull()
            ?: data.field("remain_quota")?.asBigDecimalOrNull()
            ?: data.field("remaining")?.asBigDecimalOrNull()
            ?: return null
        val used = data.field("used_quota")?.asBigDecimalOrNull()
        val unlimited = data.field("unlimited_quota")?.asBooleanOrNull() == true
        val amount = remainRaw.divide(divisor, 6, java.math.RoundingMode.HALF_UP)
        val breakdown = mutableListOf<MetricItem>()
        if (used != null) breakdown += MetricItem("已用额度", "$currency${used.divide(divisor, 6, java.math.RoundingMode.HALF_UP).money(2)}")
        data.str("name")?.takeIf { it.isNotBlank() }?.let { breakdown += MetricItem("令牌名称", it) }
        data.str("group")?.takeIf { it.isNotBlank() }?.let { breakdown += MetricItem("分组", it) }
        val expiresRaw = data.field("expires_at")?.asLongOrNull()
        val expiry = if (expiresRaw != null && expiresRaw > 0L && expiresRaw < 4_000_000_000_000L) {
            val ms = if (expiresRaw > 100_000_000_000L) expiresRaw else expiresRaw * 1000L
            if (ms > now) ExpiryInfo("令牌到期", ms, ((ms - now) / 86_400_000.0).let { Math.ceil(it).toInt() }) else null
        } else null
        return QuotaSnapshot(
            accountId = account.id,
            title = account.label.ifBlank { siteName ?: "New API 中转站" },
            subtitle = listOfNotNull(siteName, "令牌额度（非账户钱包）").joinToString(" · "),
            primary = if (unlimited) MetricValue(null, currency, "令牌无限额度")
            else MetricValue(amount.toPlainString(), currency, "令牌剩余额度"),
            breakdown = breakdown,
            nearestExpiry = expiry,
            status = SnapshotStatus.OK,
            fetchedAt = now,
            lastSuccessAt = now,
            detailNote = "按 sk- 令牌视角查询，金额 = quota ÷ ${divisor.stripTrailingZeros().toPlainString()}",
        )
    }
}
