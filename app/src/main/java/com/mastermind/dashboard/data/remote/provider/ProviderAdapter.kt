package com.mastermind.dashboard.data.remote.provider

import com.mastermind.dashboard.data.model.AccountConfig
import com.mastermind.dashboard.data.model.ActionResult
import com.mastermind.dashboard.data.model.MetricTone
import com.mastermind.dashboard.data.model.ProviderKind
import com.mastermind.dashboard.data.model.QuotaAccount
import com.mastermind.dashboard.data.model.QuotaBar
import com.mastermind.dashboard.data.model.QuotaSnapshot
import com.mastermind.dashboard.data.model.RefreshOutcome
import com.mastermind.dashboard.data.model.SnapshotStatus
import com.mastermind.dashboard.data.model.StoredCredentials
import com.mastermind.dashboard.data.remote.extractErrorCode
import com.mastermind.dashboard.data.remote.extractErrorMessage
import java.math.BigDecimal

interface ProviderAdapter {
    val kind: ProviderKind
    fun defaultConfig(): AccountConfig = AccountConfig()

    /** 表单保存前检查必填凭据；返回 null 表示通过。 */
    fun validate(account: QuotaAccount, creds: StoredCredentials): String? = null

    suspend fun refresh(account: QuotaAccount, creds: StoredCredentials): RefreshOutcome

    suspend fun runAction(
        account: QuotaAccount,
        creds: StoredCredentials,
        action: com.mastermind.dashboard.data.model.QuickActionId,
    ): ActionResult = ActionResult(false, "该平台不支持此操作")
}

object SnapshotSupport {
    fun error(
        account: QuotaAccount,
        status: SnapshotStatus,
        message: String,
        lastSuccessAt: Long = 0L,
        now: Long = System.currentTimeMillis(),
        credsHint: Boolean = false,
    ): QuotaSnapshot = QuotaSnapshot(
        accountId = account.id,
        title = account.label.ifBlank { account.kind.displayName },
        subtitle = account.kind.displayName,
        status = status,
        staleNote = message,
        fetchedAt = now,
        lastSuccessAt = lastSuccessAt,
    )

    /** 把 HTTP 错误归类成快照状态与消息。 */
    fun httpError(
        account: QuotaAccount,
        code: Int,
        body: String,
        html: Boolean,
        lastSuccessAt: Long = 0L,
    ): QuotaSnapshot {
        val msg = extractErrorMessage(body) ?: "HTTP $code"
        val errCode = extractErrorCode(body)
        val status = when {
            html && code in 200..299 -> SnapshotStatus.WAF_BLOCKED
            code == 401 || code == 403 -> SnapshotStatus.AUTH_EXPIRED
            errCode in setOf("40002", "40003", "TOKEN_INVALID", "INVALID_API_KEY", "UNAUTHORIZED") ->
                SnapshotStatus.AUTH_EXPIRED
            else -> SnapshotStatus.NETWORK_ERROR
        }
        val statusLabel = when (status) {
            SnapshotStatus.AUTH_EXPIRED -> "授权已失效，请重新登录/更新凭据"
            SnapshotStatus.WAF_BLOCKED -> "被站点安全防护拦截（WAF），请稍后重试或重新授权"
            else -> "请求失败（HTTP $code）"
        }
        return error(account, status, "$statusLabel：$msg", lastSuccessAt)
    }

    fun barFromUsed(total: BigDecimal?, used: BigDecimal?, label: String, unit: String, caption: String? = null, usedLabel: String = "已用"): QuotaBar? {
        if (total == null || total <= BigDecimal.ZERO) return null
        val u = used ?: BigDecimal.ZERO
        val fraction = (u.divide(total, 4, java.math.RoundingMode.HALF_UP).toFloat()).coerceIn(0f, 1f)
        val tone = when {
            fraction >= 0.95f -> MetricTone.DANGER
            fraction >= 0.8f -> MetricTone.WARN
            else -> MetricTone.NORMAL
        }
        val pct = (fraction * 100).let { if (it % 1f == 0f) it.toInt().toString() else String.format(java.util.Locale.US, "%.1f", it) }
        return QuotaBar(
            label = label,
            progress = fraction,
            text = "$usedLabel ${com.mastermind.dashboard.data.remote.formatCount(u, 2)} / ${com.mastermind.dashboard.data.remote.formatCount(total, 2)} $unit（$pct%）",
            caption = caption,
            tone = tone,
        )
    }

    fun barFromRemaining(total: BigDecimal?, remaining: BigDecimal?, label: String, unit: String, caption: String? = null): QuotaBar? {
        if (total == null || total <= BigDecimal.ZERO || remaining == null) return null
        val used = (total - remaining).coerceAtLeast(BigDecimal.ZERO)
        return barFromUsed(total, used, label, unit, caption)
    }

    fun todayRange(now: Long): Pair<String, String> {
        val zone = java.time.ZoneId.systemDefault()
        val today = java.time.Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        return today.minusDays(6).toString() to today.toString()
    }
}

fun Throwable.friendlyMessage(): String = when (this) {
    is java.net.SocketTimeoutException -> "连接超时，请检查网络或稍后重试"
    is java.net.UnknownHostException -> "无法解析域名，请检查网络"
    is java.net.ConnectException -> "无法连接服务器"
    is javax.net.ssl.SSLException -> "TLS 握手失败"
    else -> message?.takeIf { it.isNotBlank() } ?: javaClass.simpleName
}
