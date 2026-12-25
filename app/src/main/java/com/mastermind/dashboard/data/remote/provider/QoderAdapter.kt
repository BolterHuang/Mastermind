package com.mastermind.dashboard.data.remote.provider

import com.mastermind.dashboard.data.model.ActionResult
import com.mastermind.dashboard.data.model.MetricItem
import com.mastermind.dashboard.data.model.MetricTone
import com.mastermind.dashboard.data.model.MetricValue
import com.mastermind.dashboard.data.model.PackInfo
import com.mastermind.dashboard.data.model.ProviderKind
import com.mastermind.dashboard.data.model.QuotaAccount
import com.mastermind.dashboard.data.model.QuotaBar
import com.mastermind.dashboard.data.model.QuotaSnapshot
import com.mastermind.dashboard.data.model.RefreshOutcome
import com.mastermind.dashboard.data.model.Region
import com.mastermind.dashboard.data.model.SnapshotStatus
import com.mastermind.dashboard.data.model.StoredCredentials
import com.mastermind.dashboard.data.remote.AppJson
import com.mastermind.dashboard.data.remote.HttpClient
import com.mastermind.dashboard.data.remote.HttpReply
import com.mastermind.dashboard.data.remote.asBigDecimalOrNull
import com.mastermind.dashboard.data.remote.asLongOrNull
import com.mastermind.dashboard.data.remote.extractErrorMessage
import com.mastermind.dashboard.data.remote.field
import com.mastermind.dashboard.data.remote.findKey
import com.mastermind.dashboard.data.remote.formatCount
import com.mastermind.dashboard.data.remote.jsonObj
import com.mastermind.dashboard.data.remote.parseJsonObjectOrNull
import com.mastermind.dashboard.data.remote.parseTimeToMillis
import com.mastermind.dashboard.data.remote.str
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import java.math.BigDecimal
import java.math.RoundingMode

class QoderAdapter : ProviderAdapter {
    override val kind = ProviderKind.QODER

    override fun validate(account: QuotaAccount, creds: StoredCredentials): String? {
        if (creds.pat.isBlank() && creds.jobToken.isBlank()) return "请填写 Qoder 官方 Personal Access Token（PAT）"
        return null
    }

    override suspend fun refresh(account: QuotaAccount, creds: StoredCredentials): RefreshOutcome {
        val now = System.currentTimeMillis()
        val region = if (account.region == Region.GLOBAL) Region.GLOBAL else Region.CN
        val openApi = if (region == Region.GLOBAL) "https://openapi.qoder.sh" else "https://openapi.qoder.com.cn"
        if (creds.pat.isBlank() && creds.jobToken.isBlank()) {
            return RefreshOutcome(SnapshotSupport.error(account, SnapshotStatus.AUTH_EXPIRED, "缺少 Qoder PAT，请填写或到官网生成"))
        }
        var working = creds
        val notes = mutableListOf<String>()
        var partial = false

        // 先用 PAT 换 jobToken（若无 jobToken 或即将过期：提前 5 分钟）
        val needExchange = creds.jobToken.isBlank() ||
            (creds.jobTokenExpiresAt in 1..(now + 5 * 60_000L))
        if (needExchange && creds.pat.isNotBlank()) {
            val ex = exchangePat(openApi, creds)
            if (ex.first != null) {
                working = ex.first!!
                notes += "已自动续期 Job Token"
            } else {
                val err = ex.second ?: "PAT 兑换 Job Token 失败"
                if (creds.jobToken.isBlank() || creds.jobTokenExpiresAt in 1..now) {
                    return RefreshOutcome(
                        SnapshotSupport.error(account, classifyAuthError(ex.third), "PAT 兑换失败：$err"),
                        updatedCredentials = null,
                    )
                }
                partial = true
                notes += "PAT 自动续期失败（$err），暂用旧 Job Token"
            }
        }

        val call = fetchUsage(openApi, working.jobToken)
        var reply = call.reply
        var usedPath = "/api/v2/quota/usage"
        if (reply.code == 401 || reply.code == 403) {
            // 旧 jobToken 失效：用 PAT 再换一次
            if (working.pat.isNotBlank()) {
                val retry = exchangePat(openApi, working)
                if (retry.first != null) {
                    working = retry.first!!
                    reply = fetchUsage(openApi, working.jobToken).reply
                }
            }
        }
        if (reply.code == 401 || reply.code == 403) {
            return RefreshOutcome(
                SnapshotSupport.error(account, SnapshotStatus.AUTH_EXPIRED, "Job Token 无效或已过期：${reply.body.take(200)}"),
                updatedCredentials = working.takeIf { it != creds },
            )
        }
        if (!reply.isSuccessful) {
            return RefreshOutcome(
                SnapshotSupport.error(account, SnapshotStatus.NETWORK_ERROR, "Qoder 用量查询失败：${extractErrorMessage(reply.body) ?: "HTTP ${reply.code}"}"),
                updatedCredentials = working.takeIf { it != creds },
            )
        }
        var root = reply.body.parseJsonObjectOrNull()
        var dataEl: JsonElement? = root?.let { it.field("data") ?: it }
        if (root != null && root.field("userQuota") == null && root.field("addOnQuota") == null) {
            val fallback = freshUsageFallback(openApi, working, region)
            if (fallback.first != null) {
                root = fallback.first
                usedPath = fallback.second
            }
        }
        val quota = QoderParser.parse(root)
            ?: return RefreshOutcome(
                SnapshotSupport.error(account, SnapshotStatus.PARSE_ERROR, "无法解析 Qoder 额度字段（响应缺少 userQuota / addOnQuota）"),
                updatedCredentials = working.takeIf { it != creds },
            )

        val snap = QoderParser.buildSnapshot(
            account = account,
            quota = quota,
            region = region,
            status = if (partial) SnapshotStatus.PARTIAL else SnapshotStatus.OK,
            staleNote = notes.takeIf { it.isNotEmpty() }?.joinToString("；"),
            lastSuccessAt = now,
            now = now,
            endpointNote = usedPath,
        )
        return RefreshOutcome(snap, updatedCredentials = working.takeIf { it != creds })
    }

    override suspend fun runAction(account: QuotaAccount, creds: StoredCredentials, action: com.mastermind.dashboard.data.model.QuickActionId): ActionResult =
        ActionResult(false, "Qoder 暂不支持该操作")

    private fun classifyAuthError(code: Int): SnapshotStatus =
        if (code in 400..499) SnapshotStatus.AUTH_EXPIRED else SnapshotStatus.NETWORK_ERROR

    /** 返回 Triple(新凭据?, 错误消息?, HTTP code) */
    private suspend fun exchangePat(openApi: String, creds: StoredCredentials): Triple<StoredCredentials?, String?, Int> {
        return try {
            val patEsc = creds.pat.trim().replace("\\", "\\\\").replace("\"", "\\\"")
            val body = "{\"personal_token\":\"$patEsc\"}"
            val resp = HttpClient.postJson("$openApi/api/v1/jobToken/exchange", body = body)
            if (!resp.isSuccessful) {
                return Triple(null, extractErrorMessage(resp.body) ?: "HTTP ${resp.code}", resp.code)
            }
            val root = resp.body.parseJsonObjectOrNull()
            val payload = (root?.field("data") ?: root)?.jsonObj()
            val token = payload?.let { p ->
                p.str("token") ?: p.str("device_token") ?: p.str("access_token") ?: p.str("jobToken")
            }
            if (token.isNullOrBlank()) return Triple(null, "响应缺少 token 字段", resp.code)
            val expiresAt = parseExpiry(payload, System.currentTimeMillis())
            Triple(
                creds.copy(jobToken = token, jobTokenExpiresAt = expiresAt),
                null,
                resp.code,
            )
        } catch (e: Exception) {
            Triple(null, e.friendlyMessage(), 0)
        }
    }

    private fun parseExpiry(payload: JsonObject?, now: Long): Long {
        if (payload == null) return now + 30 * 60_000L
        payload.field("expires_at")?.let { v ->
            parseTimeToMillis(v)?.let { return it }
        }
        payload.field("expiresAt")?.let { v ->
            parseTimeToMillis(v)?.let { return it }
        }
        payload.field("expires_in")?.asLongOrNull()?.let { sec ->
            return now + sec * 1000L
        }
        return now + 30 * 60_000L
    }

    private data class UsageCall(val reply: HttpReply)

    private suspend fun fetchUsage(openApi: String, jobToken: String): UsageCall {
        val headers = listOf(
            com.mastermind.dashboard.data.model.HeaderPair("Authorization", "Bearer $jobToken"),
            com.mastermind.dashboard.data.model.HeaderPair("Cosy-ClientType", "5"),
            com.mastermind.dashboard.data.model.HeaderPair("Cosy-Version", "1.2.1"),
            com.mastermind.dashboard.data.model.HeaderPair("Cosy-MachineOS", "aarch64_android"),
            com.mastermind.dashboard.data.model.HeaderPair("User-Agent", "qoder/1.2.1"),
        )
        val reply = HttpClient.get("$openApi/api/v2/quota/usage", headers)
        return UsageCall(reply)
    }

    private suspend fun freshUsageFallback(
        openApi: String, creds: StoredCredentials, region: Region,
    ): Pair<JsonObject?, String> {
        return try {
            val headers = listOf(
                com.mastermind.dashboard.data.model.HeaderPair("Authorization", "Bearer ${creds.jobToken}"),
                com.mastermind.dashboard.data.model.HeaderPair("Cosy-ClientType", "5"),
                com.mastermind.dashboard.data.model.HeaderPair("Cosy-Version", "1.2.1"),
                com.mastermind.dashboard.data.model.HeaderPair("Cosy-MachineOS", "aarch64_android"),
                com.mastermind.dashboard.data.model.HeaderPair("User-Agent", "qoder/1.2.1"),
            )
            val resp = HttpClient.get("$openApi/sash/api/v2/me/usage", headers)
            if (!resp.isSuccessful) return null to ""
            val root = resp.body.parseJsonObjectOrNull() ?: return null to ""
            val nested = root.field("qoderUsage")?.jsonObj()
                ?: root.field("data")?.jsonObj()?.field("qoderUsage")?.jsonObj()
                ?: root
            nested to "/sash/api/v2/me/usage"
        } catch (_: Exception) {
            null to ""
        }
    }

    companion object {
        const val SENTINEL_EXPIRY_MS = 253402214400000L

        fun patGuideUrl(region: Region): String =
            if (region == Region.GLOBAL) "https://qoder.com/account/integrations" else "https://qoder.cn/account/integrations"
    }
}

data class QoderBucket(
    val name: String,
    val total: BigDecimal?,
    val used: BigDecimal?,
    val remaining: BigDecimal?,
    val unit: String,
    val expiresAt: Long?,
    val percentage: Float? = null,
    val note: String? = null,
)

data class QoderQuota(
    val unit: String = "credits",
    val userQuota: QoderBucket? = null,
    val addOnQuota: QoderBucket? = null,
    val orgPackage: QoderBucket? = null,
    val dedicatedPackages: List<QoderBucket> = emptyList(),
)

object QoderParser {
    private val SENTINEL = 253402214400000L

    fun isSentinelExpiry(ts: Long?): Boolean {
        if (ts == null) return true
        if (ts >= SENTINEL - 86_400_000L) return true
        // 超过 10 年也视为「长期 / 随订阅刷新」
        return ts > System.currentTimeMillis() + 10L * 365 * 86_400_000L
    }

    fun parse(root: JsonObject?): QoderQuota? {
        if (root == null) return null
        val obj = (root.field("data")?.jsonObj()?.let { d ->
            if (d.field("userQuota") != null || d.field("addOnQuota") != null) d else root
        }) ?: root
        val unit = obj.str("unit") ?: obj.str("quotaUnit")
            ?: obj.field("userQuota")?.jsonObj()?.str("unit") ?: "credits"
        val user = parseBucket(obj.field("userQuota"), "套餐", unit)
        val addOn = parseBucket(obj.field("addOnQuota"), "加购/资源包", unit)
        val org = parseBucket(obj.field("orgResourcePackage"), "组织共享包", unit)
        val dedicated = (obj.field("dedicatedResourcePackages") as? JsonArray)?.mapNotNull { el ->
            parseBucket(el, "专用资源包", unit)
        }.orEmpty()
        if (user == null && addOn == null && org == null && dedicated.isEmpty()) return null
        return QoderQuota(
            unit = unit,
            userQuota = user,
            addOnQuota = addOn,
            orgPackage = org,
            dedicatedPackages = dedicated,
        )
    }

    private fun parseBucket(el: JsonElement?, name: String, unitDefault: String): QoderBucket? {
        val o = el?.jsonObj() ?: return null
        val total = firstDec(o, "total", "totalQuota", "total_credits", "cap", "limit", "quota", "totalUsage")
        val used = firstDec(o, "used", "usedQuota", "used_credits", "consumed")
        val remaining = firstDec(o, "remaining", "remainingQuota", "remaining_credits", "left", "available")
            ?: if (total != null && used != null) total - used else null
        if (total == null && used == null && remaining == null) return null
        val unit = o.str("unit") ?: o.str("quotaUnit") ?: unitDefault
        val expRaw = o.field("expiresAt") ?: o.field("expires_at") ?: o.field("expireTime") ?: o.field("expire_time")
        val exp = parseTimeToMillis(expRaw)?.takeUnless { isSentinelExpiry(it) }
        val pct = firstDec(o, "percentage", "percent", "usagePercentage")?.toFloat()
        val note = o.str("displayName") ?: o.str("name") ?: o.str("planName")
        return QoderBucket(
            name = note?.takeIf { it.isNotBlank() }?.let { if (name.contains("资源包")) "$name · $it" else "$name（$it）" } ?: name,
            total = total, used = used, remaining = remaining, unit = unit, expiresAt = exp, percentage = pct,
        )
    }

    private fun firstDec(o: JsonObject, vararg keys: String): BigDecimal? {
        for (k in keys) o.field(k)?.asBigDecimalOrNull()?.let { return it }
        return null
    }

    fun buildSnapshot(
        account: QuotaAccount,
        quota: QoderQuota,
        region: Region,
        status: SnapshotStatus,
        staleNote: String?,
        lastSuccessAt: Long,
        now: Long = System.currentTimeMillis(),
        endpointNote: String? = null,
    ): QuotaSnapshot {
        val breakdown = mutableListOf<MetricItem>()
        val bars = mutableListOf<QuotaBar>()
        val packs = mutableListOf<PackInfo>()
        val unitLabel = if (quota.unit.equals("credits", true)) "credits" else quota.unit

        fun remainOf(b: QoderBucket): BigDecimal? = b.remaining ?: if (b.total != null && b.used != null) b.total - b.used else null
        fun usedOf(b: QoderBucket): BigDecimal? = b.used ?: if (b.total != null && b.remaining != null) b.total - b.remaining else null

        // 个人可用 = 套餐剩余 + 加购剩余 + 专用包剩余（不含组织共享包避免重复相加）
        val userRemain = quota.userQuota?.let { remainOf(it) }
        val addOnRemain = quota.addOnQuota?.let { remainOf(it) }
        val dedicatedRemain = quota.dedicatedPackages.map { remainOf(it) ?: BigDecimal.ZERO }.fold(BigDecimal.ZERO) { a, b -> a + b }
        val personalTotal: BigDecimal? = listOfNotNull(userRemain, addOnRemain).takeIf { it.isNotEmpty() || quota.dedicatedPackages.isNotEmpty() }
            ?.fold(dedicatedRemain) { a, b -> a + b }

        val breakdown2 = breakdown.also {
            quota.userQuota?.let { b ->
                it += MetricItem("套餐剩余", "${formatCount(userRemain, 2)} / ${formatCount(b.total, 2)} $unitLabel", MetricTone.NORMAL)
            }
            quota.addOnQuota?.let { b ->
                it += MetricItem("加购包剩余", "${formatCount(addOnRemain, 2)} / ${formatCount(b.total, 2)} $unitLabel", MetricTone.GOOD)
            }
            if (quota.orgPackage != null) {
                it += MetricItem("组织共享包（不计入合计）", "${formatCount(remainOf(quota.orgPackage), 2)} $unitLabel", MetricTone.MUTED)
            }
            if (quota.dedicatedPackages.isNotEmpty()) {
                it += MetricItem("专用资源包合计剩余", "${formatCount(dedicatedRemain, 2)} $unitLabel", MetricTone.GOOD)
            }
        }

        fun addBucketBar(b: QoderBucket, title: String, isOrg: Boolean = false) {
            val total = b.total
            val used = usedOf(b)
            val remain = remainOf(b)
            if (total == null || total <= BigDecimal.ZERO) return
            val fraction = ((used ?: BigDecimal.ZERO).divide(total, 4, RoundingMode.HALF_UP).toFloat()).coerceIn(0f, 1f)
            val tone = when {
                fraction >= 0.95f -> MetricTone.DANGER
                fraction >= 0.8f -> MetricTone.WARN
                else -> MetricTone.NORMAL
            }
            val caption = when {
                isOrg -> "组织共享包"
                b.expiresAt != null -> "到期 ${formatDate(b.expiresAt)}"
                else -> "长期有效 / 按订阅周期刷新"
            }
            bars += QuotaBar(
                label = title,
                progress = fraction,
                text = "剩余 ${formatCount(remain, 2)} / ${formatCount(total, 2)} $unitLabel",
                caption = caption,
                tone = tone,
            )
        }

        quota.userQuota?.let { addBucketBar(it, "套餐额度") }
        quota.addOnQuota?.let { addBucketBar(it, "加购 / 资源包") }
        quota.dedicatedPackages.forEachIndexed { index, b ->
            addBucketBar(b, b.note ?: "专用资源包 ${index + 1}")
            packs += PackInfo(
                name = b.note ?: "专用资源包 ${index + 1}",
                amount = formatCount(remainOf(b), 2),
                unit = unitLabel,
                expireAtMs = b.expiresAt,
                note = "上限 ${formatCount(b.total, 2)}",
            )
        }
        quota.addOnQuota?.let { b ->
            packs += PackInfo(
                name = "加购 / 资源包（聚合）",
                amount = formatCount(remainOf(b), 2),
                unit = unitLabel,
                expireAtMs = b.expiresAt,
                note = "上限 ${formatCount(b.total, 2)}",
            )
        }
        quota.userQuota?.let { b ->
            packs += PackInfo(
                name = "套餐额度",
                amount = formatCount(remainOf(b), 2),
                unit = unitLabel,
                expireAtMs = b.expiresAt,
                note = if (b.expiresAt == null && b.total != null) "上限 ${formatCount(b.total, 2)} · 长期有效" else "上限 ${formatCount(b.total, 2)}",
            )
        }

        val expiryCandidates = listOfNotNull(quota.userQuota?.expiresAt) + quota.dedicatedPackages.mapNotNull { it.expiresAt }
        val nearestExpiry = expiryCandidates.minOrNull()?.let { ts ->
            com.mastermind.dashboard.data.model.ExpiryInfo(
                label = "最近到期",
                timestampMs = ts,
                daysLeft = ((ts - now) / 86_400_000.0).let { if (it >= 0) Math.ceil(it).toInt() else Math.floor(it).toInt() },
            )
        }

        return QuotaSnapshot(
            accountId = account.id,
            title = account.label.ifBlank { "Qoder" },
            subtitle = "${region.displayName} · Qoder 个人额度",
            primary = MetricValue(personalTotal?.stripTrailingZeros()?.toPlainString(), unitLabel, "个人可用积分合计"),
            breakdown = breakdown2,
            bars = bars,
            nearestExpiry = nearestExpiry,
            status = status,
            staleNote = staleNote,
            fetchedAt = now,
            lastSuccessAt = lastSuccessAt,
            packs = packs,
            detailNote = buildString {
                append("口径：套餐剩余 + 加购包剩余 + 专用包剩余；已过滤 9999 哨兵到期时间")
                if (endpointNote != null) append(" · 接口 $endpointNote")
            },
        )
    }

    private fun formatDate(ms: Long): String =
        java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.getDefault()).format(java.util.Date(ms))
}
