package com.mastermind.dashboard.data.remote.provider

import com.mastermind.dashboard.data.model.ActionResult
import com.mastermind.dashboard.data.model.DailyPoint
import com.mastermind.dashboard.data.model.ExpiryInfo
import com.mastermind.dashboard.data.model.LedgerEntry
import com.mastermind.dashboard.data.model.HeaderPair
import com.mastermind.dashboard.data.model.MetricItem
import com.mastermind.dashboard.data.model.ModelUsage
import com.mastermind.dashboard.data.model.MetricTone
import com.mastermind.dashboard.data.model.MetricValue
import com.mastermind.dashboard.data.model.PackInfo
import com.mastermind.dashboard.data.model.ProviderKind
import com.mastermind.dashboard.data.model.QuickActionId
import com.mastermind.dashboard.data.model.QuotaAccount
import com.mastermind.dashboard.data.model.QuotaBar
import com.mastermind.dashboard.data.model.QuotaSnapshot
import com.mastermind.dashboard.data.model.RefreshOutcome
import com.mastermind.dashboard.data.model.Region
import com.mastermind.dashboard.data.model.SnapshotStatus
import com.mastermind.dashboard.data.model.StoredCredentials
import com.mastermind.dashboard.data.remote.HttpClient
import com.mastermind.dashboard.data.remote.HttpReply
import com.mastermind.dashboard.data.remote.asBigDecimalOrNull
import com.mastermind.dashboard.data.remote.asBooleanOrNull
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
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.math.BigDecimal
import java.math.RoundingMode
import java.util.Locale

class TraeAdapter : ProviderAdapter {
    override val kind = ProviderKind.TRAE

    override fun validate(account: QuotaAccount, creds: StoredCredentials): String? {
        if (creds.accessToken.isBlank() && creds.refreshToken.isBlank()) {
            return "请先在 App 内完成 Trae 登录授权，或粘贴 accessToken + refreshToken"
        }
        return null
    }

    override suspend fun refresh(account: QuotaAccount, creds: StoredCredentials): RefreshOutcome {
        val now = System.currentTimeMillis()
        if (account.region == Region.GLOBAL) {
            return RefreshOutcome(
                SnapshotSupport.error(account, SnapshotStatus.NETWORK_ERROR, "Trae 国际版接口尚未启用，首版仅支持国内个人版"),
            )
        }
        if (creds.accessToken.isBlank() && creds.refreshToken.isBlank()) {
            return RefreshOutcome(SnapshotSupport.error(account, SnapshotStatus.AUTH_EXPIRED, "缺少 Trae 授权，请重新登录"))
        }
        var working = creds
        val notes = mutableListOf<String>()
        var partial = false

        // accessToken 缺失或 5 分钟内过期 → 先用 refreshToken 换新
        if ((creds.accessToken.isBlank() || (creds.expiresAt in 1..(now + 5 * 60_000L))) && creds.refreshToken.isNotBlank()) {
            val refreshed = exchangeToken(account, creds)
            if (refreshed.first != null) {
                working = refreshed.first!!
                notes += "已自动续期 Trae Token"
            } else {
                val err = refreshed.second ?: "RefreshToken 换新失败"
                if (creds.accessToken.isBlank()) {
                    return RefreshOutcome(
                        SnapshotSupport.error(account, SnapshotStatus.AUTH_EXPIRED, "Trae 授权已过期：$err"),
                    )
                }
                partial = true
                notes += "Token 续期失败（$err），暂用旧 Token"
            }
        }

        val deviceId = account.config.deviceId.ifBlank { creds.deviceId }.ifBlank { working.deviceId }
        val entBody = """{"require_usage":true,"full_data":true}"""
        val primaryPath = "/trae/api/v2/pay/user_current_entitlement_list"
        val fallbackPath = "/trae/api/v2/pay/ide_user_ent_usage"
        var reply: HttpReply = traePost(account, working, primaryPath, deviceId, entBody)
        if (reply.code == 401 || reply.code == 403) {
            if (working.refreshToken.isNotBlank()) {
                val refreshed = exchangeToken(account, working)
                if (refreshed.first != null) {
                    working = refreshed.first!!
                    reply = traePost(account, working, primaryPath, deviceId, entBody)
                }
            }
        }
        val usedCreds = working.takeIf { it != creds }
        if (reply.code == 401 || reply.code == 403) {
            return RefreshOutcome(
                SnapshotSupport.error(account, SnapshotStatus.AUTH_EXPIRED, "Trae 授权已失效，请重新登录授权", credsHint = true),
                updatedCredentials = usedCreds,
            )
        }

        fun usableRoot(r: HttpReply): JsonObject? {
            if (!r.isSuccessful) return null
            val obj = r.body.parseJsonObjectOrNull() ?: return null
            val code = TraeParser.codeOf(obj)
            if (code != null && code != 0L) return null
            return obj.takeIf { TraeParser.parseUsage(it) != null }
        }

        var root = usableRoot(reply)
        var usedPath = primaryPath
        if (root == null) {
            // 兜底旧接口（如旧计费模式账号）
            val fb = traePost(account, working, fallbackPath, deviceId, entBody)
            if (fb.isSuccessful) {
                val fbRoot = usableRoot(fb)
                if (fbRoot != null) {
                    root = fbRoot
                    usedPath = fallbackPath
                    reply = fb
                }
            }
        }
        if (root == null) {
            if (!reply.isSuccessful) {
                return RefreshOutcome(
                    SnapshotSupport.error(account, SnapshotStatus.NETWORK_ERROR, "Trae 查询失败：${extractErrorMessage(reply.body) ?: "HTTP ${reply.code}"}"),
                    updatedCredentials = usedCreds,
                )
            }
            val code = reply.body.parseJsonObjectOrNull()?.let { TraeParser.codeOf(it) }
            if (code != null && code != 0L) {
                return RefreshOutcome(
                    SnapshotSupport.error(account, SnapshotStatus.AUTH_EXPIRED, "Trae 返回错误（code=$code）：${reply.body.parseJsonObjectOrNull()?.let { TraeParser.messageOf(it) } ?: ""}"),
                    updatedCredentials = usedCreds,
                )
            }
            return RefreshOutcome(SnapshotSupport.error(account, SnapshotStatus.PARSE_ERROR, "无法解析 Trae 积分权益包列表"), updatedCredentials = usedCreds)
        }
        val data = TraeParser.parseUsage(root)
            ?: return RefreshOutcome(SnapshotSupport.error(account, SnapshotStatus.PARSE_ERROR, "无法解析 Trae 积分字段"), updatedCredentials = usedCreds)
        val billingNote = if (usedPath != primaryPath) "已回退旧版权益接口；主数值按有效积分包剩余求和" else null

        // 签到状态（失败仅降级，不影响主积分）
        var checkinStatus: TraeParser.CheckinStatus? = null
        try {
            val st = traePost(account, working, "/trae/api/v2/ug/checkin_credits/status", deviceId)
            if (st.isSuccessful) {
                checkinStatus = st.body.parseJsonObjectOrNull()?.let { TraeParser.parseCheckinStatus(it) }
            } else {
                partial = true
                notes += "签到状态查询失败（HTTP ${st.code}）"
            }
        } catch (e: Exception) {
            partial = true
            notes += "签到状态网络错误：${e.friendlyMessage()}"
        }

        // 逐笔积分消耗（支出）与积分发放（收入）流水：附加信息，失败不将主积分标为 PARTIAL
        val ledger = mutableListOf<LedgerEntry>()
        val extraNotes = mutableListOf<String>()
        val shanghaiTz = java.util.TimeZone.getTimeZone("Asia/Shanghai")
        val dateFmt = java.text.SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).apply {
            timeZone = shanghaiTz
        }
        // 1) 国区官方 v3 消耗明细接口 query_user_usage_primary：
        //    官方 sort_order 取 "desc"/"asc"（非 timeDesc），纯游标分页（首页不带 cursor/page_num，翻页带 cursor），
        //    默认全部来源与类型（不带 source_product / primary_aggregation_type），items 在响应顶层或 data 内。
        try {
            val endDate = java.util.Date(now)
            val startDate = java.util.Date(now - 29L * 86_400_000L)
            val primaryPath = "/trae/api/v1/pay/query_user_usage_primary"
            val v3CollectedList = mutableListOf<LedgerEntry>()
            var v3ErrNote: String? = null
            // 第一次按官方默认（全部类型）查询；若首页直接报错，降级补 source_product=1 再试一次
            for (withSource in listOf(false, true)) {
                v3CollectedList.clear()
                var cursor: String? = null
                var stopLoop = false
                for (page in 1..25) {
                    val pageCursor = cursor
                    val body = buildJsonObject {
                        put("start_date", JsonPrimitive(dateFmt.format(startDate)))
                        put("end_date", JsonPrimitive(dateFmt.format(endDate)))
                        if (withSource) put("source_product", JsonPrimitive(1))
                        put("sort_order", JsonPrimitive("desc"))
                        put("page_size", JsonPrimitive(20))
                        if (!pageCursor.isNullOrBlank()) put("cursor", JsonPrimitive(pageCursor))
                    }.toString()
                    val uResp = traePost(account, working, primaryPath, deviceId, body)
                    val uRoot = uResp.body.parseJsonObjectOrNull()
                    val code = uRoot?.let { TraeParser.codeOf(it) }
                    val bizErr = code != null && code != 0L
                    if (!uResp.isSuccessful || bizErr || uRoot == null) {
                        v3ErrNote = if (bizErr) {
                            "新版消耗接口返回错误（code=$code）"
                        } else {
                            "新版消耗接口请求失败（HTTP ${uResp.code}）"
                        }
                        stopLoop = true
                        break
                    }
                    v3CollectedList += TraeParser.parsePrimaryUsage(uRoot)
                    val rawCount = TraeParser.primaryItemCount(uRoot)
                    val hasMore = TraeParser.primaryHasMore(uRoot)
                    val nextCursor = TraeParser.primaryNextCursor(uRoot)
                    if (!hasMore || rawCount == 0) {
                        stopLoop = true
                        break
                    }
                    if (nextCursor.isNullOrBlank() || nextCursor == pageCursor) {
                        // 无新游标时停止，避免死循环重复拉同一页
                        stopLoop = true
                        break
                    }
                    cursor = nextCursor
                }
                v3ErrNote = if (stopLoop && v3CollectedList.isEmpty()) v3ErrNote else null
                if (v3CollectedList.isNotEmpty()) break
            }
            ledger += v3CollectedList
            if (v3CollectedList.isEmpty() && v3ErrNote != null) {
                extraNotes += v3ErrNote
            }
        } catch (e: Exception) {
            extraNotes += "新版消耗流水网络错误：${e.friendlyMessage()}"
        }

        // 2) 兼容旧版逐会话消耗接口：仅在 v3 未取到消耗记录时拉取，避免新旧接口重复记账
        val usagePath = "/trae/api/v1/pay/query_user_usage_group_by_session"
        if (ledger.none { !it.isIncome }) {
            try {
                val zone = java.util.Calendar.getInstance(shanghaiTz)
                zone.timeInMillis = now
                zone.set(java.util.Calendar.HOUR_OF_DAY, 23)
                zone.set(java.util.Calendar.MINUTE, 59)
                zone.set(java.util.Calendar.SECOND, 59)
                val endSec = zone.timeInMillis / 1000L
                zone.set(java.util.Calendar.HOUR_OF_DAY, 0)
                zone.set(java.util.Calendar.MINUTE, 0)
                zone.set(java.util.Calendar.SECOND, 0)
                zone.add(java.util.Calendar.DAY_OF_MONTH, -29)
                val startSec = zone.timeInMillis / 1000L
                var useTyped = true
                val collected = mutableListOf<LedgerEntry>()
                for (page in 1..10) {
                    fun bodyOf(typed: Boolean) = buildJsonObject {
                        put("start_time", JsonPrimitive(startSec))
                        put("end_time", JsonPrimitive(endSec))
                        put("page_size", JsonPrimitive(20))
                        put("page_num", JsonPrimitive(page))
                        if (typed) put("usage_type", buildJsonArray { add(JsonPrimitive(7)) })
                    }.toString()
                    var uResp = traePost(account, working, usagePath, deviceId, bodyOf(useTyped))
                    var uRoot = uResp.body.parseJsonObjectOrNull()
                    var bizErr = uRoot?.let { TraeParser.codeOf(it) }?.let { it != 0L } == true
                    if ((!uResp.isSuccessful || bizErr) && useTyped) {
                        useTyped = false
                        uResp = traePost(account, working, usagePath, deviceId, bodyOf(false))
                        uRoot = uResp.body.parseJsonObjectOrNull()
                        bizErr = uRoot?.let { TraeParser.codeOf(it) }?.let { it != 0L } == true
                    }
                    if (!uResp.isSuccessful || bizErr || uRoot == null) break
                    collected += TraeParser.parseSessionUsage(uRoot)
                    val rawCount = findRawSessionCount(uRoot)
                    if (rawCount < 20) break
                }
                ledger += collected
            } catch (e: Exception) {
                extraNotes += "旧版消耗流水网络错误：${e.friendlyMessage()}"
            }
        }
        try {
            val gResp = traePost(account, working, "/trae/api/v2/pay/credit_grant_records", deviceId, "{}")
            if (gResp.isSuccessful) {
                val gRoot = gResp.body.parseJsonObjectOrNull()
                if (gRoot != null) ledger += TraeParser.parseCreditGrants(gRoot)
            } else {
                extraNotes += "积分发放流水查询失败（HTTP ${gResp.code}）"
            }
        } catch (e: Exception) {
            extraNotes += "积分发放流水网络错误：${e.friendlyMessage()}"
        }

        val mergedLedger = ledger.distinctBy { "${it.isIncome}|${it.title}|${it.amount}|${it.timestampMs}|${it.subtitle}" }
        val built = TraeParser.buildSnapshot(
            account = account,
            data = data,
            checkin = checkinStatus,
            status = if (partial || notes.isNotEmpty()) SnapshotStatus.PARTIAL else SnapshotStatus.OK,
            staleNote = listOfNotNull(billingNote, notes.takeIf { it.isNotEmpty() }?.joinToString("；")).takeIf { it.isNotEmpty() }?.joinToString("；"),
            lastSuccessAt = now,
            now = now,
            ledger = mergedLedger.sortedByDescending { it.timestampMs ?: 0L },
        )
        val detail = listOfNotNull(
            built.detailNote,
            extraNotes.takeIf { it.isNotEmpty() }?.joinToString("；")?.let { "收支流水补充说明：$it" },
        ).joinToString(" · ")
        return RefreshOutcome(built.copy(detailNote = detail), updatedCredentials = usedCreds)
    }

    override suspend fun runAction(account: QuotaAccount, creds: StoredCredentials, action: QuickActionId): ActionResult {
        if (action != QuickActionId.CHECKIN) return ActionResult(false, "不支持的操作")
        val now = System.currentTimeMillis()
        var working = creds
        if ((creds.accessToken.isBlank() || creds.expiresAt in 1..(now + 5 * 60_000L)) && creds.refreshToken.isNotBlank()) {
            val refreshed = exchangeToken(account, creds)
            if (refreshed.first == null) return ActionResult(false, "授权已过期且续期失败：${refreshed.second ?: "请重新登录"}")
            working = refreshed.first!!
        }
        val deviceId = account.config.deviceId.ifBlank { working.deviceId }
        if (!TraeParser.isValidDeviceId(deviceId)) {
            return ActionResult(false, "设备号无效（需 12~20 位纯数字），请重新登录授权以生成设备号", working.takeIf { it != creds })
        }
        return try {
            val st = traePost(account, working, "/trae/api/v2/ug/checkin_credits/status", deviceId)
            val stRoot = st.body.parseJsonObjectOrNull()
            val status = stRoot?.let { TraeParser.parseCheckinStatus(it) }
            if (status?.enable == false) {
                return ActionResult(false, "当前账号未开启签到活动", working.takeIf { it != creds })
            }
            if (status?.checkedIn == true) {
                return ActionResult(true, "今日已签到" + (status.credits?.let { "（今日 +${formatCount(it, 0)} 积分）" } ?: ""), working.takeIf { it != creds })
            }
            val resp = traePost(account, working, "/trae/api/v2/ug/checkin_credits/claim", deviceId)
            if (resp.code == 401 || resp.code == 403) {
                return ActionResult(false, "授权已失效，请重新登录", working.takeIf { it != creds })
            }
            val root = resp.body.parseJsonObjectOrNull()
            val code = root?.let { TraeParser.codeOf(it) }
            val msg = root?.let { TraeParser.messageOf(it) }
            return when {
                resp.isSuccessful && code == 0L -> {
                    val credits = root?.findKey("credits")?.asBigDecimalOrNull()
                    ActionResult(true, "签到成功" + (credits?.let { "（+${formatCount(it, 0)} 积分）" } ?: ""), working.takeIf { it != creds })
                }
                code == 9074L -> ActionResult(false, "设备校验失败（code 9074）：请重新登录授权绑定新设备号后再签到", working.takeIf { it != creds })
                code != null && msg?.contains("已签") == true -> ActionResult(true, "今日已签到", working.takeIf { it != creds })
                else -> ActionResult(false, "签到未确认成功（code=${code ?: resp.code}）：${msg ?: "请稍后在 App 中查看积分是否到账"}", working.takeIf { it != creds })
            }
        } catch (e: Exception) {
            ActionResult(false, "签到请求失败：${e.friendlyMessage()}", working.takeIf { it != creds })
        }
    }

    private fun findRawSessionCount(root: JsonObject): Int {
        val direct = (root.field("user_usage_group_by_sessions") as? JsonArray)?.size
        if (direct != null) return direct
        return root.field("data")?.jsonObj()?.let { (it.field("user_usage_group_by_sessions") as? JsonArray)?.size } ?: 0
    }

    private suspend fun traePost(account: QuotaAccount, creds: StoredCredentials, path: String, deviceId: String, body: String? = null): HttpReply {
        val version = account.config.clientVersion.ifBlank { DEFAULT_VERSION }
        val token = creds.accessToken.takeIf { it.isNotBlank() } ?: creds.refreshToken
        val headers = listOf(
            HeaderPair("Authorization", "Cloud-IDE-JWT $token"),
            HeaderPair("X-Cloudide-Token", token),
            HeaderPair("X-Ide-Token", token),
            HeaderPair("Content-Type", "application/json"),
            HeaderPair("Accept", "application/json"),
            HeaderPair("User-Agent", "Trae/$version"),
            HeaderPair("X-User-Region", "CN"),
            HeaderPair("x-device-id", deviceId),
        )
        // 注意：Authorization 前缀是 Cloud-IDE-JWT 而不是 Bearer
        val reqBody = body ?: if (path.contains("ent_usage") || path.contains("user_current_entitlement_list")) """{"require_usage":true,"full_data":true}""" else "{}"
        return HttpClient.postJson("https://api.trae.cn$path", headers, reqBody)
    }

    /** 返回 Pair(新凭据?, 错误消息?) */
    private suspend fun exchangeToken(account: QuotaAccount, creds: StoredCredentials): Pair<StoredCredentials?, String?> {
        return TraeAuthManager.exchangeRefreshToken(
            clientIdRaw = account.config.clientId,
            versionRaw = account.config.clientVersion,
            refreshToken = creds.refreshToken,
            existing = creds,
        )
    }

    companion object {
        const val DEFAULT_CLIENT_ID = TraeAuthManager.CLIENT_ID
        const val DEFAULT_VERSION = TraeAuthManager.IDE_VERSION
        const val OAUTH_CALLBACK = "http://127.0.0.1:18080/authorize"

        fun authorizationUrl(deviceId: String, clientId: String = DEFAULT_CLIENT_ID): String {
            val cid = clientId.trim().ifBlank { DEFAULT_CLIENT_ID }
            return TraeAuthManager.createSession(deviceId, OAUTH_CALLBACK, cid).authorizeUrl
        }

        fun generateDeviceId(): String = TraeAuthManager.generateDeviceId()
    }
}

/** 供 App 内 WebView OAuth 回调与 Adapter 共用的 RefreshToken/Code 换 Token 实现。 */
object TraeAuthHelper {
    suspend fun exchangeRefreshToken(
        clientIdRaw: String,
        versionRaw: String,
        refreshToken: String,
        existing: StoredCredentials,
    ): Pair<StoredCredentials?, String?> = TraeAuthManager.exchangeRefreshToken(clientIdRaw, versionRaw, refreshToken, existing)
}

data class TraePack(
    val name: String,
    val creditsLimit: BigDecimal?,
    val expireAtMs: Long?,
    val isCheckinPack: Boolean,
    val groupType: String? = null,
    val creditsUsed: BigDecimal? = null,
    val remaining: BigDecimal? = null,
    val isHidden: Boolean = false,
    val entStatus: Long? = null,
    val countableInBalance: Boolean = false,
)

data class TraeUsage(
    val totalAmount: BigDecimal,
    val packs: List<TraePack>,
    val remainingAmount: BigDecimal? = null,
    val totalUsedAmount: BigDecimal? = null,
)

object TraeParser {
    fun isValidDeviceId(deviceId: String): Boolean = deviceId.matches(Regex("^\\d{12,20}$"))

    fun codeOf(root: JsonObject): Long? {
        root.field("code")?.asLongOrNull()?.let { return it }
        root.field("status_code")?.asLongOrNull()?.let { return it }
        return null
    }

    fun messageOf(root: JsonObject): String? =
        root.str("message") ?: root.str("msg") ?: root.str("error_msg") ?: root.str("error")

    private fun unwrap(root: JsonObject): JsonObject {
        val keys = listOf("data", "result", "Result", "Data")
        var cur = root
        repeat(2) {
            if (cur.field("usage_summary") != null || cur.field("user_entitlement_pack_list") != null) return cur
            val next = keys.firstNotNullOfOrNull { cur.field(it)?.jsonObj() } ?: return cur
            cur = next
        }
        return cur
    }

    fun parseUsage(root: JsonObject): TraeUsage? {
        val data = unwrap(root)
        val summary = data.findKey("usage_summary", "usageSummary")?.jsonObj()
        val summaryTotal = summary?.field("total_amount")?.asBigDecimalOrNull()
            ?: summary?.field("totalAmount")?.asBigDecimalOrNull()
            ?: data.findKey("total_amount")?.asBigDecimalOrNull()
        val packArr = data.findKey("user_entitlement_pack_list", "entitlement_pack_list") as? JsonArray
        if (summaryTotal == null && packArr == null) return null

        val packs = packArr?.mapNotNull { el ->
            val o = el.jsonObj() ?: return@mapNotNull null
            val ent = o.field("entitlement_base_info")?.jsonObj()
            val name = o.str("display_desc") ?: o.str("group_name") ?: o.str("name") ?: "权益包"
            val groupType = o.str("group_type") ?: o.field("group_type")?.toString()?.trim('"')
            val productType = ent?.field("product_type")?.asLongOrNull() ?: ent?.str("product_type")?.toLongOrNull()
            // 官方 rr() 口径：套餐包(product_type=2)取 package_extra.quota，其余优先 subscription_extra.quota，再回退 quota
            val productExtra = ent?.field("product_extra")?.jsonObj() ?: o.field("product_extra")?.jsonObj()
            val pkgQuota = (productExtra?.field("package_extra")?.jsonObj() ?: ent?.field("package_extra")?.jsonObj())
                ?.field("quota")?.jsonObj()
            val subQuota = (productExtra?.field("subscription_extra")?.jsonObj() ?: ent?.field("subscription_extra")?.jsonObj())
                ?.field("quota")?.jsonObj()
            val quota = if (productType == 2L) {
                pkgQuota ?: (ent?.field("quota") as? JsonObject)
            } else {
                subQuota ?: (ent?.field("quota") as? JsonObject)
            } ?: o.field("quota")?.jsonObj()
            val creditsLimit = quota?.field("credits_limit")?.asBigDecimalOrNull()
            val limit = creditsLimit ?: quota?.field("total_credits")?.asBigDecimalOrNull()
            val used = o.field("usage")?.jsonObj()?.let { u ->
                u.field("credits_amount")?.asBigDecimalOrNull() ?: u.field("used_credits_amount")?.asBigDecimalOrNull()
            } ?: o.field("used_credits_amount")?.asBigDecimalOrNull()
            val remaining = creditsLimit?.let { lim ->
                if (lim < BigDecimal.ZERO) null else (lim - (used ?: BigDecimal.ZERO)).max(BigDecimal.ZERO)
            }
            val isHidden = o.field("is_hide")?.asBooleanOrNull() ?: false
            val entStatus = ent?.field("ent_status")?.asLongOrNull() ?: o.field("ent_status")?.asLongOrNull()
            val countable = creditsLimit != null && creditsLimit > BigDecimal.ZERO && !isHidden && entStatus != 2L
            val expireRaw = ent?.field("end_time") ?: o.field("expire_time") ?: o.field("expireTime") ?: o.field("expire_time_ms")
            val expireMs = parseTimeToMillis(expireRaw)?.takeIf { it > 0 && it < 253402214400000L - 86_400_000L }
            TraePack(
                name = name,
                creditsLimit = limit,
                expireAtMs = expireMs,
                isCheckinPack = groupType == "1" || name.contains("签到"),
                groupType = groupType,
                creditsUsed = used,
                remaining = remaining,
                isHidden = isHidden,
                entStatus = entStatus,
                countableInBalance = countable,
            )
        }.orEmpty()

        // 官方客户端积分剩余口径：有效积分包 remaining = max(credits_limit - usage.credits_amount, 0) 求和
        val countablePacks = packs.filter { it.countableInBalance && it.remaining != null }
        val packRemainingSum = countablePacks.sumOf { it.remaining!! }
        val consumed = summary?.field("consumed_amount")?.asBigDecimalOrNull()
        val summaryRemaining = summaryTotal?.let { tot ->
            if (consumed != null) (tot - consumed).max(BigDecimal.ZERO) else null
        }
        val remainingAmount = when {
            countablePacks.isNotEmpty() -> packRemainingSum
            summaryRemaining != null -> summaryRemaining
            summaryTotal != null -> summaryTotal
            else -> packRemainingSum
        }
        val usedSum = countablePacks.mapNotNull { it.creditsUsed }.takeIf { it.isNotEmpty() }?.fold(BigDecimal.ZERO) { a, b -> a + b } ?: consumed
        return TraeUsage(
            totalAmount = summaryTotal ?: remainingAmount,
            packs = packs,
            remainingAmount = remainingAmount,
            totalUsedAmount = usedSum,
        )
    }

    data class CheckinStatus(val enable: Boolean?, val checkedIn: Boolean?, val credits: BigDecimal?)

    fun parseCheckinStatus(root: JsonObject): CheckinStatus? {
        val data = unwrap(root)
        val src = data.findKey("checked_in", "checkedIn", "enable", "checked")?.let { el ->
            // 找到包含这些字段的对象
            data.field("data")?.jsonObj()?.takeIf { it.field("checked_in") != null || it.field("enable") != null }
                ?: data.takeIf { it.field("checked_in") != null || it.field("enable") != null || it.field("checkedIn") != null }
        } ?: data
        val enable = (src.field("enable") ?: src.findKey("enable"))?.asBooleanOrNull()
        val checked = (src.field("checked_in") ?: src.field("checkedIn") ?: src.field("checked"))
            ?.asBooleanOrNull() ?: src.findKey("checked_in")?.asBooleanOrNull()
        val credits = (src.field("credits") ?: src.findKey("credits"))?.asBigDecimalOrNull()
        if (enable == null && checked == null && credits == null) return null
        return CheckinStatus(enable, checked, credits)
    }

    private fun findKeyArray(el: JsonElement?, key: String, depth: Int = 0): JsonArray? {
        if (el == null || depth > 5) return null
        if (el is JsonObject) {
            el[key]?.let { if (it is JsonArray) return it }
            el.entries.firstOrNull { it.key.equals(key, ignoreCase = true) && it.value is JsonArray }
                ?.let { return it.value as JsonArray }
            for ((_, v) in el) {
                if (v is JsonObject) findKeyArray(v, key, depth + 1)?.let { return it }
            }
        }
        return null
    }

    private fun dataObjOf(root: JsonObject): JsonObject? =
        root.field("data")?.jsonObj() ?: root.field("result")?.jsonObj()

    private fun primaryArrOf(root: JsonObject): JsonArray? =
        (root.field("items") as? JsonArray)
            ?: (dataObjOf(root)?.field("items") as? JsonArray)

    fun primaryItemCount(root: JsonObject): Int = primaryArrOf(root)?.size ?: 0

    fun primaryHasMore(root: JsonObject): Boolean {
        val src = if (root.field("has_more") != null) root else (dataObjOf(root) ?: root)
        return src.field("has_more")?.asBooleanOrNull() ?: false
    }

    fun primaryNextCursor(root: JsonObject): String? {
        val src = if (root.field("next_cursor") != null) root else (dataObjOf(root) ?: root)
        return src.str("next_cursor")?.takeIf { it.isNotBlank() }
    }

    /** 官方国区 v3 消耗明细 query_user_usage_primary：items[].usage_amount 为消耗量，固定记为支出。 */
    fun parsePrimaryUsage(root: JsonObject): List<LedgerEntry> {
        val arr = primaryArrOf(root) ?: return emptyList()
        val out = mutableListOf<LedgerEntry>()
        for (item in arr) {
            val o = item.jsonObj() ?: continue
            val used = o.field("usage_amount")?.asBigDecimalOrNull()
                ?: o.field("credits_amount")?.asBigDecimalOrNull()
                ?: o.field("credits")?.asBigDecimalOrNull()
                ?: continue
            if (used.compareTo(BigDecimal.ZERO) == 0) continue
            val models = (o.field("models") as? JsonArray)?.mapNotNull { m ->
                (m as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() && it != "null" }
                    ?: m.jsonObj()?.let { it.str("model_display_name") ?: it.str("model") }
            }?.filter { it.isNotBlank() }?.distinct().orEmpty()
            val name = o.str("primary_display_name")?.takeIf { it.isNotBlank() }
                ?: o.str("secondary_display_name")?.takeIf { it.isNotBlank() }
                ?: o.str("name")?.takeIf { it.isNotBlank() }
                ?: o.str("project_name")?.takeIf { it.isNotBlank() }
            val sources = (o.field("billing_sources") as? JsonArray)?.mapNotNull {
                (it as? JsonPrimitive)?.content?.takeIf { s -> s.isNotBlank() }
            }.orEmpty().map { if (it == "trae") "Trae" else if (it == "doubao") "豆包" else it }
            val subtitle = listOfNotNull(
                models.takeIf { it.isNotEmpty() }?.joinToString(" / ")?.take(40),
                name?.takeIf { models.isNotEmpty() }?.take(24),
                sources.takeIf { it.isNotEmpty() }?.joinToString("/")?.let { "来源 $it" },
            ).joinToString(" · ").ifBlank { null }
            val ts = parseTimeToMillis(o.field("last_occurred_at") ?: o.field("usage_time") ?: o.field("create_time"))
                ?: System.currentTimeMillis()
            out += LedgerEntry(
                title = when {
                    models.isNotEmpty() -> "积分消耗 · ${models.first()}"
                    !name.isNullOrBlank() -> "积分消耗 · $name"
                    else -> "积分消耗"
                },
                amount = used.abs().stripTrailingZeros().toPlainString(),
                isIncome = false,
                timestampMs = ts,
                subtitle = subtitle,
                unit = "积分",
            )
        }
        return out
    }

    /** 从近 30 天支出流水中聚合按日消耗与按模型用量，供统计明细页展示柱状图与模型排行。 */
    fun buildUsageStats(ledger: List<LedgerEntry>): Pair<List<DailyPoint>, List<ModelUsage>> {
        val expenses = ledger.filter { !it.isIncome && it.timestampMs != null }
        val dayFmt = java.text.SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).apply {
            timeZone = java.util.TimeZone.getTimeZone("Asia/Shanghai")
        }
        val dayMap = sortedMapOf<String, Pair<BigDecimal, Long>>()
        val modelMap = linkedMapOf<String, Pair<BigDecimal, Long>>()
        for (e in expenses) {
            val amt = e.amount.toBigDecimalOrNull()?.abs() ?: continue
            val ts = e.timestampMs ?: continue
            val day = dayFmt.format(java.util.Date(ts))
            val prevDay = dayMap[day] ?: (BigDecimal.ZERO to 0L)
            dayMap[day] = (prevDay.first + amt) to (prevDay.second + 1L)

            val modelName = when {
                e.title.startsWith("积分消耗 · ") -> e.title.removePrefix("积分消耗 · ").trim()
                e.title.startsWith("模型消耗 · ") -> e.title.removePrefix("模型消耗 · ").trim()
                else -> ""
            }.ifBlank { "其他消耗" }
            val prevModel = modelMap[modelName] ?: (BigDecimal.ZERO to 0L)
            modelMap[modelName] = (prevModel.first + amt) to (prevModel.second + 1L)
        }
        val daily = dayMap.map { (day, pair) ->
            DailyPoint(day = day, cost = pair.first.stripTrailingZeros().toPlainString(), calls = pair.second)
        }
        val models = modelMap.entries
            .sortedByDescending { it.value.first }
            .map { (name, pair) ->
                ModelUsage(name = name, cost = pair.first.stripTrailingZeros().toPlainString(), calls = pair.second)
            }
        return daily to models
    }

    /** 逐会话消耗流水（user_usage_group_by_sessions）：扣费统一记为支出（isIncome=false），避免负数被误判为收入。 */
    fun parseSessionUsage(root: JsonObject): List<LedgerEntry> {
        val arr = findKeyArray(root, "user_usage_group_by_sessions") ?: return emptyList()
        val out = mutableListOf<LedgerEntry>()
        for (item in arr) {
            val o = item.jsonObj() ?: continue
            val credits = o.field("credits_float")?.asBigDecimalOrNull()
                ?: o.field("credits")?.asBigDecimalOrNull()
                ?: o.field("amount_float")?.asBigDecimalOrNull() ?: continue
            if (credits.compareTo(BigDecimal.ZERO) == 0) continue
            val details = o.field("usage_group_details") as? JsonArray
            val detailModel = details?.firstNotNullOfOrNull { d ->
                d.jsonObj()?.let { it.str("model_display_name") ?: it.str("model_name") }
            }
            val model = o.str("model_name") ?: o.str("model_display_name") ?: detailModel
            val mode = o.str("mode")?.takeIf { it.isNotBlank() }
            val preview = o.str("user_input_preview")?.replace("\n", " ")?.trim()?.takeIf { it.isNotBlank() }
            val groupCount = details?.size?.takeIf { it > 1 }
            val subtitle = listOfNotNull(
                mode?.let { "模式 $it" },
                groupCount?.let { "${it} 个子模型" },
                preview?.take(40),
            ).joinToString(" · ").ifBlank { null }
            val ts = parseTimeToMillis(o.field("usage_time") ?: o.field("create_time") ?: o.field("timestamp"))
                ?: System.currentTimeMillis()
            out += LedgerEntry(
                title = model?.let { "模型消耗 · $it" } ?: "积分消耗",
                amount = credits.abs().stripTrailingZeros().toPlainString(),
                isIncome = false,
                timestampMs = ts,
                subtitle = subtitle,
                unit = "积分",
            )
        }
        return out
    }

    /** 积分发放流水（credit_grant_records）：quota_credits 为发放额度，映射为收入。 */
    fun parseCreditGrants(root: JsonObject): List<LedgerEntry> {
        val arr = findKeyArray(root, "records") ?: return emptyList()
        val out = mutableListOf<LedgerEntry>()
        for (item in arr) {
            val o = item.jsonObj() ?: continue
            val granted = o.field("quota_credits")?.asBigDecimalOrNull()
                ?: o.field("granted_credits")?.asBigDecimalOrNull() ?: continue
            if (granted.compareTo(BigDecimal.ZERO) == 0) continue
            val name = o.str("name")?.takeIf { it.isNotBlank() } ?: o.str("display_category") ?: "积分发放"
            val remaining = o.field("remaining_credits")?.asBigDecimalOrNull()
            val category = o.str("display_category")?.takeIf { it.isNotBlank() && it != name }
            val subtitle = listOfNotNull(
                remaining?.let { "剩余 ${formatCount(it, 2)} 积分" },
                category,
            ).joinToString(" · ").ifBlank { null }
            val ts = parseTimeToMillis(o.field("granted_at_ms") ?: o.field("create_time"))
            out += LedgerEntry(
                title = name,
                amount = granted.abs().stripTrailingZeros().toPlainString(),
                isIncome = true,
                timestampMs = ts,
                subtitle = subtitle,
                unit = "积分",
            )
        }
        return out
    }

    fun buildSnapshot(
        account: QuotaAccount,
        data: TraeUsage,
        checkin: CheckinStatus?,
        status: SnapshotStatus,
        staleNote: String?,
        lastSuccessAt: Long,
        now: Long = System.currentTimeMillis(),
        ledger: List<LedgerEntry> = emptyList(),
    ): QuotaSnapshot {
        val usageStats = buildUsageStats(ledger)
        val breakdown = mutableListOf<MetricItem>()
        val bars = mutableListOf<QuotaBar>()
        val packs = mutableListOf<PackInfo>()
        val visiblePacks = data.packs.filter { !it.isHidden && it.entStatus != 2L }
        val sorted = visiblePacks.sortedWith(compareBy<TraePack> { it.expireAtMs == null }.thenBy { it.expireAtMs ?: Long.MAX_VALUE })

        var checkinPackNominal: BigDecimal? = null
        for (p in sorted) {
            val expireNote = p.expireAtMs?.let {
                val days = ((it - now) / 86_400_000.0).let { d -> if (d >= 0) Math.ceil(d).toInt() else Math.floor(d).toInt() }
                "${formatDate(it)} 到期（剩 $days 天）"
            } ?: "长期 / 无到期"
            val usageNote = when {
                p.creditsUsed != null && p.creditsLimit != null ->
                    "已用 ${formatCount(p.creditsUsed, 2)} / 总额 ${formatCount(p.creditsLimit, 2)}"
                p.remaining != null -> "当前剩余"
                p.creditsLimit != null -> "名义额度"
                else -> "额度未知"
            }
            packs += PackInfo(
                name = p.name + if (p.isCheckinPack) "（签到包）" else "",
                amount = p.remaining?.stripTrailingZeros()?.toPlainString() ?: formatCount(p.creditsLimit, 0),
                unit = "积分",
                expireAtMs = p.expireAtMs,
                note = "$usageNote · $expireNote",
            )
            if (p.isCheckinPack && p.creditsLimit != null) {
                checkinPackNominal = (checkinPackNominal ?: BigDecimal.ZERO) + p.creditsLimit
            }
        }
        val nearest = sorted.mapNotNull { it.expireAtMs }.minOrNull()?.let { ts ->
            ExpiryInfo(
                label = "最近权益包到期",
                timestampMs = ts,
                daysLeft = ((ts - now) / 86_400_000.0).let { d -> if (d >= 0) Math.ceil(d).toInt() else Math.floor(d).toInt() },
            )
        }
        if (sorted.isNotEmpty()) {
            breakdown += MetricItem("权益包数量", "${sorted.size} 个（名义额度不计入剩余合计）", MetricTone.MUTED)
        }
        checkinPackNominal?.let {
            breakdown += MetricItem("签到包名义额度", "${formatCount(it, 0)} 积分", MetricTone.MUTED)
        }
        if (checkin != null) {
            val parts = buildList {
                add(
                    when {
                        checkin.enable == false -> "签到活动未开启"
                        checkin.checkedIn == true -> "今日已签到"
                        checkin.checkedIn == false -> "今日未签到"
                        else -> "签到状态未知"
                    }
                )
                checkin.credits?.takeIf { it > BigDecimal.ZERO }?.let { add("今日 +${formatCount(it, 0)} 积分") }
            }
            breakdown += MetricItem(
                "每日签到",
                parts.joinToString(" · "),
                when {
                    checkin.enable == false -> MetricTone.MUTED
                    checkin.checkedIn == true -> MetricTone.GOOD
                    else -> MetricTone.NORMAL
                },
            )
        }
        return QuotaSnapshot(
            accountId = account.id,
            title = account.label.ifBlank { "Trae" },
            subtitle = "Trae 国内个人版 · 剩余积分",
            primary = MetricValue((data.remainingAmount ?: data.totalAmount).stripTrailingZeros().toPlainString(), "积分", "剩余积分"),
            breakdown = breakdown,
            bars = bars,
            nearestExpiry = nearest,
            availableActions = if (checkin?.enable == false) emptyList() else listOf(QuickActionId.CHECKIN),
            status = status,
            staleNote = staleNote,
            fetchedAt = now,
            lastSuccessAt = lastSuccessAt,
            packs = packs,
            ledger = ledger,
            daily = usageStats.first,
            modelUsage = usageStats.second,
            detailNote = "剩余积分按有效积分包 max(总额 - 已用, 0) 求和；下方展示近 30 天逐笔消耗、按日消耗与按模型用量汇总",
        )
    }

    private fun formatDate(ms: Long): String =
        java.text.SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(java.util.Date(ms))
}
