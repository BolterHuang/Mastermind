package com.mastermind.dashboard.data.remote.provider

import com.mastermind.dashboard.data.model.ActionResult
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
import com.mastermind.dashboard.data.remote.byPath
import com.mastermind.dashboard.data.remote.collectNumericPaths
import com.mastermind.dashboard.data.remote.extractErrorMessage
import com.mastermind.dashboard.data.remote.field
import com.mastermind.dashboard.data.remote.jsonObj
import com.mastermind.dashboard.data.remote.parseJsonOrNull
import java.math.BigDecimal
import java.math.RoundingMode

class CustomRelayAdapter : ProviderAdapter {
    override val kind = ProviderKind.RELAY_CUSTOM

    override fun validate(account: QuotaAccount, creds: StoredCredentials): String? {
        val cfg = account.config
        if (cfg.baseUrl.isBlank()) return "请填写请求 URL（https://…）"
        if (cfg.primaryPath.isBlank()) return "请填写主指标 JSON 字段路径（如 data.balance），可先点「自动探测字段」"
        return null
    }

    override suspend fun refresh(account: QuotaAccount, creds: StoredCredentials): RefreshOutcome {
        val now = System.currentTimeMillis()
        val cfg = account.config
        val headers = resolveHeaders(cfg.customHeaders, creds, account)
        val body = cfg.requestBody.takeIf { it.isNotBlank() } ?: if (cfg.httpMethod.equals("POST", true)) "{}" else null
        return try {
            val resp = HttpClient.execute(
                method = cfg.httpMethod.ifBlank { "GET" },
                url = cfg.baseUrl.trim(),
                headers = headers,
                body = body,
                allowInsecureHttp = cfg.allowInsecureHttp,
            )
            if (!resp.isSuccessful) {
                val status = if (resp.code == 401 || resp.code == 403) SnapshotStatus.AUTH_EXPIRED else SnapshotStatus.NETWORK_ERROR
                return RefreshOutcome(
                    SnapshotSupport.error(account, status, "请求失败（HTTP ${resp.code}）：${extractErrorMessage(resp.body) ?: resp.body.take(160)}"),
                )
            }
            val root = resp.body.parseJsonOrNull()
                ?: return RefreshOutcome(SnapshotSupport.error(account, SnapshotStatus.PARSE_ERROR, "返回不是合法 JSON"))
            val snap = CustomRelayParser.buildSnapshot(account, root, now)
                ?: return RefreshOutcome(
                    SnapshotSupport.error(
                        account, SnapshotStatus.PARSE_ERROR,
                        "路径 `${cfg.primaryPath}` 未取到数值；可用字段示例：" +
                            collectNumericPaths(root).take(6).joinToString("、") { it.first }.ifBlank { "无" },
                    ),
                )
            RefreshOutcome(snap)
        } catch (e: Exception) {
            RefreshOutcome(SnapshotSupport.error(account, SnapshotStatus.NETWORK_ERROR, "请求失败：${e.friendlyMessage()}"))
        }
    }

    override suspend fun runAction(account: QuotaAccount, creds: StoredCredentials, action: com.mastermind.dashboard.data.model.QuickActionId): ActionResult =
        ActionResult(false, "自定义中转站暂不支持该操作")

    companion object {
        val PROBE_PATHS = listOf(
            "/v1/usage",
            "/api/user/self",
            "/v1/user/self",
            "/api/usage",
            "/v1/dashboard/billing/credit_grants",
            "/v1/credits",
            "/api/usage/token/",
            "/api/status",
        )

        fun substitute(template: String, creds: StoredCredentials, account: QuotaAccount): String {
            return template
                .replace("{{apiKey}}", creds.apiKey.trim())
                .replace("{{accessToken}}", creds.accessToken.trim())
                .replace("{{userId}}", account.config.userId.trim())
                .replace("{{pat}}", creds.pat.trim())
                .replace("{{planApiKey}}", creds.planApiKey.trim())
                .replace("{{deviceId}}", account.config.deviceId.trim())
        }

        fun resolveHeaders(templates: List<HeaderPair>, creds: StoredCredentials, account: QuotaAccount): List<HeaderPair> {
            val resolved = templates.filter { it.name.isNotBlank() }.map {
                HeaderPair(it.name.trim(), substitute(it.value, creds, account))
            }.toMutableList()
            if (resolved.none { it.name.equals("Authorization", ignoreCase = true) }) {
                val token = creds.apiKey.ifBlank { creds.accessToken }.trim()
                if (token.isNotBlank()) resolved += HeaderPair("Authorization", "Bearer $token")
            }
            if (account.config.httpMethod.equals("POST", true) && resolved.none { it.name.equals("Content-Type", ignoreCase = true) }) {
                resolved += HeaderPair("Content-Type", "application/json")
            }
            return resolved
        }

        /** 去掉已知查询端点后缀，得到站点根，便于自动探测。 */
        fun rootOf(url: String): String {
            var u = url.trim().trimEnd('/')
            val marker = u.indexOf("://")
            if (marker > 0) {
                val pathStart = u.indexOf('/', marker + 3)
                if (pathStart > 0) {
                    u = u.substring(0, pathStart)
                }
            }
            return u.trimEnd('/')
        }
    }
}

data class ProbeCandidate(
    val path: String,
    val value: String,
)

data class ProbeResult(
    val endpoint: String,
    val candidates: List<ProbeCandidate>,
    val error: String? = null,
)

object CustomRelayParser {
    fun buildSnapshot(account: QuotaAccount, root: kotlinx.serialization.json.JsonElement, now: Long): QuotaSnapshot? {
        val cfg = account.config
        val raw = root.byPath(cfg.primaryPath)?.asBigDecimalOrNull() ?: return null
        val divisor = cfg.divisor.toBigDecimalOrNull()?.takeIf { it != BigDecimal.ZERO } ?: BigDecimal.ONE
        val multiplier = cfg.multiplier.toBigDecimalOrNull() ?: BigDecimal.ONE
        val amount = raw.multiply(multiplier).divide(divisor, 8, RoundingMode.HALF_UP)
            .setScale(cfg.decimalPlaces.coerceIn(0, 6), RoundingMode.HALF_UP)
        val symbol = cfg.currencySymbol.ifBlank { "¥" }
        val breakdown = mutableListOf<MetricItem>()
        breakdown += MetricItem("原始值", raw.stripTrailingZeros().toPlainString(), MetricTone.MUTED)
        cfg.usedPath.takeIf { it.isNotBlank() }?.let { path ->
            root.byPath(path)?.asBigDecimalOrNull()?.let { usedRaw ->
                val used = usedRaw.multiply(multiplier).divide(divisor, 8, RoundingMode.HALF_UP)
                    .setScale(cfg.decimalPlaces.coerceIn(0, 6), RoundingMode.HALF_UP)
                breakdown += MetricItem("已用", "$symbol${used.toPlainString()}")
            }
        }
        breakdown += MetricItem("换算", "×${multiplier.stripTrailingZeros().toPlainString()} ÷ ${divisor.stripTrailingZeros().toPlainString()}", MetricTone.MUTED)
        return QuotaSnapshot(
            accountId = account.id,
            title = account.label.ifBlank { HttpClient.baseHost(cfg.baseUrl) },
            subtitle = "自定义中转站 · ${HttpClient.baseHost(cfg.baseUrl)}",
            primary = MetricValue(amount.toPlainString(), symbol, "余额"),
            breakdown = breakdown,
            status = SnapshotStatus.OK,
            fetchedAt = now,
            lastSuccessAt = now,
            detailNote = "字段 ${cfg.primaryPath} × ${cfg.multiplier} ÷ ${cfg.divisor}",
        )
    }

    /** 顺序探测常见余额接口并列出候选数值字段，供用户一键选择。 */
    suspend fun probe(account: QuotaAccount, creds: StoredCredentials): List<ProbeResult> {
        val cfg = account.config
        val root = CustomRelayAdapter.rootOf(cfg.baseUrl)
        val headers = CustomRelayAdapter.resolveHeaders(cfg.customHeaders, creds, account)
        val out = mutableListOf<ProbeResult>()
        for (path in CustomRelayAdapter.PROBE_PATHS) {
            try {
                val resp = HttpClient.get(root + path, headers, cfg.allowInsecureHttp)
                if (!resp.isSuccessful) {
                    out += ProbeResult(root + path, emptyList(), "HTTP ${resp.code}")
                    continue
                }
                val json = resp.body.parseJsonOrNull()
                if (json == null) {
                    out += ProbeResult(root + path, emptyList(), "返回不是 JSON")
                    continue
                }
                val nums = collectNumericPaths(json).take(40).map { (p, v) ->
                    ProbeCandidate(p, v.stripTrailingZeros().toPlainString())
                }
                out += ProbeResult(root + path, nums, if (nums.isEmpty()) "无可选数值字段" else null)
            } catch (e: Exception) {
                out += ProbeResult(root + path, emptyList(), e.friendlyMessage())
            }
        }
        return out
    }
}
