package com.mastermind.dashboard.data.remote.provider

import com.mastermind.dashboard.data.model.ActionResult
import com.mastermind.dashboard.data.model.DailyPoint
import com.mastermind.dashboard.data.model.LedgerEntry
import com.mastermind.dashboard.data.model.ExpiryInfo
import com.mastermind.dashboard.data.model.HeaderPair
import com.mastermind.dashboard.data.model.MetricItem
import com.mastermind.dashboard.data.model.MetricTone
import com.mastermind.dashboard.data.model.MetricValue
import com.mastermind.dashboard.data.model.PackInfo
import com.mastermind.dashboard.data.model.ProviderKind
import com.mastermind.dashboard.data.model.QuickActionId
import com.mastermind.dashboard.data.model.QuotaAccount
import com.mastermind.dashboard.data.model.QuotaBar
import com.mastermind.dashboard.data.model.QuotaSnapshot
import com.mastermind.dashboard.data.model.RefreshOutcome
import com.mastermind.dashboard.data.model.SnapshotStatus
import com.mastermind.dashboard.data.model.StoredCredentials
import com.mastermind.dashboard.data.remote.HttpClient
import com.mastermind.dashboard.data.remote.HttpReply
import com.mastermind.dashboard.data.remote.asBigDecimalOrNull
import com.mastermind.dashboard.data.remote.asBooleanOrNull
import com.mastermind.dashboard.data.remote.asLongOrNull
import com.mastermind.dashboard.data.remote.field
import com.mastermind.dashboard.data.remote.findKey
import com.mastermind.dashboard.data.remote.formatCount
import com.mastermind.dashboard.data.remote.jsonObj
import com.mastermind.dashboard.data.remote.parseJsonObjectOrNull
import com.mastermind.dashboard.data.remote.parseTimeToMillis
import com.mastermind.dashboard.data.remote.str
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.math.BigDecimal
import java.math.RoundingMode
import java.util.Locale

class WorkBuddyAdapter : ProviderAdapter {
    override val kind = ProviderKind.WORKBUDDY

    override fun validate(account: QuotaAccount, creds: StoredCredentials): String? {
        if (creds.cookie.isBlank()) return "请先在 App 内登录 WorkBuddy 获取网页会话 Cookie"
        return null
    }

    override suspend fun refresh(account: QuotaAccount, creds: StoredCredentials): RefreshOutcome {
        val now = System.currentTimeMillis()
        if (creds.cookie.isBlank()) {
            return RefreshOutcome(SnapshotSupport.error(account, SnapshotStatus.AUTH_EXPIRED, "缺少 WorkBuddy 登录 Cookie，请点击登录"))
        }
        val notes = java.util.Collections.synchronizedList(mutableListOf<String>())
        val partial = java.util.concurrent.atomic.AtomicBoolean(false)
        var summaryOk = false

        val summaryResp = wbPost(creds, "/billing/meter/get-user-resource-summary")
        if (summaryResp.code == 401 || summaryResp.code == 403) {
            return RefreshOutcome(
                SnapshotSupport.error(account, SnapshotStatus.AUTH_EXPIRED, "WorkBuddy 登录态已过期，请重新登录"),
            )
        }
        if (!summaryResp.isSuccessful) {
            return RefreshOutcome(
                SnapshotSupport.error(account, SnapshotStatus.NETWORK_ERROR, "WorkBuddy 查询失败（HTTP ${summaryResp.code}）"),
            )
        }
        val summaryRoot = summaryResp.body.parseJsonObjectOrNull()
            ?: return RefreshOutcome(SnapshotSupport.error(account, SnapshotStatus.PARSE_ERROR, "返回不是合法 JSON"))
        if (WorkBuddyParser.isAuthFailure(summaryRoot)) {
            return RefreshOutcome(
                SnapshotSupport.error(account, SnapshotStatus.AUTH_EXPIRED, "WorkBuddy 登录态已过期，请重新登录"),
            )
        }
        val summary = WorkBuddyParser.parseSummary(summaryRoot)
        if (summary == null) {
            return RefreshOutcome(
                SnapshotSupport.error(account, SnapshotStatus.PARSE_ERROR, "无法解析 WorkBuddy 积分字段：${WorkBuddyParser.businessMessage(summaryRoot) ?: "缺少 TotalCredits"}"),
            )
        }
        summaryOk = true

        var packs: List<WbPack> = emptyList()
        var resRoot: JsonObject? = null
        var checkin: WorkBuddyParser.WbCheckin? = null
        var dailyUsage: List<DailyPoint> = emptyList()
        var ledger: List<LedgerEntry> = emptyList()
        val extraNotes = java.util.Collections.synchronizedList(mutableListOf<String>())
        val dayFmt = java.text.SimpleDateFormat("yyyy-MM-dd", Locale.US)
        val startDay = dayFmt.format(java.util.Date(now - 29L * 86_400_000L))
        val endDay = dayFmt.format(java.util.Date(now))
        val incomeById = linkedMapOf<String, LedgerEntry>()

        // 后台/弱网下逐接口串行最多可累积 10+ 次请求，单请求稍慢就会吃掉整次刷新预算；
        // 汇总拿到后各附加块互不依赖，改为并行拉取（单块失败仍按原有 PARTIAL + 说明处理，不影响主积分）。
        coroutineScope {
            val packsJob = launch {
                try {
                    val resResp = wbPost(creds, "/billing/meter/get-user-resource")
                    if (resResp.isSuccessful) {
                        val root = resResp.body.parseJsonObjectOrNull()
                        resRoot = root
                        if (root != null) packs = WorkBuddyParser.parseResources(root)
                    } else if (resResp.code == 401) {
                        partial.set(true)
                        notes += "逐笔积分包查询未授权"
                    } else {
                        partial.set(true)
                        notes += "逐笔积分包查询失败（HTTP ${resResp.code}）"
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    partial.set(true)
                    notes += "逐笔积分包网络错误：${e.friendlyMessage()}"
                }
            }

            launch {
                try {
                    val stResp = wbPost(creds, "/v2/billing/meter/checkin-activity-status")
                    if (stResp.isSuccessful) {
                        checkin = stResp.body.parseJsonObjectOrNull()?.let { WorkBuddyParser.parseCheckinStatus(it) }
                    } else {
                        partial.set(true)
                        notes += "签到状态查询失败（HTTP ${stResp.code}）"
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    partial.set(true)
                    notes += "签到状态网络错误：${e.friendlyMessage()}"
                }
            }

            // 单次扣费流水与按日消耗（附加信息：失败不将主积分标为 PARTIAL）
            launch {
                try {
                    val collected = mutableListOf<LedgerEntry>()
                    var failedHttp = false
                    for (page in 1..3) {
                        val pageBody = buildJsonObject {
                            put("startTime", JsonPrimitive("$startDay 00:00:00"))
                            put("endTime", JsonPrimitive("$endDay 23:59:59"))
                            put("pageNum", JsonPrimitive(page))
                            put("pageSize", JsonPrimitive(50))
                        }.toString()
                        val reqResp = wbPost(creds, "/billing/meter/get-user-request-usage", pageBody)
                        val root = if (reqResp.isSuccessful) reqResp.body.parseJsonObjectOrNull() else null
                        if (root == null) {
                            failedHttp = true
                            break
                        }
                        val batch = WorkBuddyParser.parseRequestUsage(root)
                        collected += batch
                        if (batch.size < 50) break
                    }
                    ledger = collected.distinctBy { "${it.title}|${it.amount}|${it.timestampMs}|${it.subtitle}" }
                    if (failedHttp && collected.isEmpty()) {
                        extraNotes += "消耗流水查询失败"
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    extraNotes += "消耗流水网络错误：${e.friendlyMessage()}"
                }
            }

            launch {
                try {
                    val dailyBody = buildJsonObject {
                        put("startTime", JsonPrimitive("$startDay 00:00:00"))
                        put("endTime", JsonPrimitive("$endDay 23:59:59"))
                        put("pageNum", JsonPrimitive(1))
                        put("pageSize", JsonPrimitive(30))
                    }.toString()
                    val dResp = wbPost(creds, "/billing/meter/get-user-daily-usage", dailyBody)
                    if (dResp.isSuccessful) {
                        val root = dResp.body.parseJsonObjectOrNull()
                        if (root != null) dailyUsage = WorkBuddyParser.parseDailyUsage(root)
                    } else {
                        extraNotes += "按日消耗查询失败（HTTP ${dResp.code}）"
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    extraNotes += "按日消耗网络错误：${e.friendlyMessage()}"
                }
            }

            // 收入流水：WorkBuddy 无单独的收入接口，签到/赠送/套餐/活动奖励均以「积分资源包发放」形式入账，
            // 从资源包（含已用完与免费包，按 ResourceId 去重）的发放时间和总额度折算为收入流水；与请求退款回补合并。
            launch {
                try {
                    packsJob.join()
                    WorkBuddyParser.parseResourceGrantsInto(resRoot, now, incomeById)
                    val extraPackBodies = listOf(
                        "/billing/meter/get-user-resource" to "{\"PageNumber\":1,\"PageSize\":100,\"Status\":[0,3]}",
                        "/billing/meter/get-user-resource-free-packages" to "{\"PageNumber\":1,\"PageSize\":100,\"Status\":[0,3]}",
                    )
                    for ((path, body) in extraPackBodies) {
                        try {
                            val r = wbPost(creds, path, body)
                            if (r.isSuccessful) {
                                r.body.parseJsonObjectOrNull()?.let { WorkBuddyParser.parseResourceGrantsInto(it, now, incomeById) }
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            // 单个补充接口失败不影响其他来源
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    extraNotes += "积分发放收入整理异常：${e.friendlyMessage()}"
                }
            }
        }
        if (incomeById.isNotEmpty()) {
            ledger = (incomeById.values.toList() + ledger)
                .distinctBy { "${it.title}|${it.amount}|${it.timestampMs}|${it.isIncome}" }
                .sortedByDescending { it.timestampMs ?: 0L }
        }

        if (!summaryOk) {
            return RefreshOutcome(SnapshotSupport.error(account, SnapshotStatus.PARSE_ERROR, "无法解析 WorkBuddy 积分"))
        }
        val built = WorkBuddyParser.buildSnapshot(
            account = account,
            summary = summary,
            packs = packs,
            checkin = checkin,
            status = if (partial.get() || notes.isNotEmpty()) SnapshotStatus.PARTIAL else SnapshotStatus.OK,
            staleNote = notes.toList().takeIf { it.isNotEmpty() }?.joinToString("；"),
            lastSuccessAt = now,
            now = now,
            daily = dailyUsage,
            ledger = ledger,
        )
        val detail = listOfNotNull(
            built.detailNote,
            extraNotes.toList().takeIf { it.isNotEmpty() }?.joinToString("；")?.let { "流水补充说明：$it" },
        ).joinToString(" · ")
        return RefreshOutcome(built.copy(detailNote = detail))
    }

    override suspend fun runAction(account: QuotaAccount, creds: StoredCredentials, action: QuickActionId): ActionResult {
        if (action != QuickActionId.CHECKIN) return ActionResult(false, "不支持的操作")
        if (creds.cookie.isBlank()) return ActionResult(false, "请先登录 WorkBuddy")
        return try {
            // 先查状态，已签则不重复调用写接口
            val stResp = wbPost(creds, "/v2/billing/meter/checkin-activity-status")
            if (stResp.isSuccessful) {
                val st = stResp.body.parseJsonObjectOrNull()?.let { WorkBuddyParser.parseCheckinStatus(it) }
                if (st?.checkedInToday == true) return ActionResult(true, "今日已签到")
            }
            val resp = wbPost(creds, "/v2/billing/meter/daily-checkin")
            val root = resp.body.parseJsonObjectOrNull()
            val code = WorkBuddyParser.businessCode(root ?: return ActionResult(false, "签到返回为空（HTTP ${resp.code}）"))
            val msg = WorkBuddyParser.businessMessage(root) ?: root.str("msg")
            when {
                resp.code == 401 || resp.code == 403 -> ActionResult(false, "登录态已过期，请重新登录")
                resp.isSuccessful && code == 0L -> {
                    val reward = WorkBuddyParser.findReward(root)
                    ActionResult(true, buildString {
                        append(msg?.takeIf { it.isNotBlank() && !it.equals("ok", true) && !it.equals("success", true) } ?: "签到成功")
                        if (reward != null && reward > BigDecimal.ZERO) append("（+${formatCount(reward, 2)} 积分）")
                    })
                }
                code == 10001L || (msg?.contains("已签到") == true) || (msg?.contains("已签") == true) -> ActionResult(true, "今日已签到")
                else -> ActionResult(false, "签到失败：${msg ?: "code=$code"}")
            }
        } catch (e: Exception) {
            ActionResult(false, "签到请求失败：${e.friendlyMessage()}")
        }
    }

    private suspend fun wbPost(creds: StoredCredentials, path: String, body: String = "{}"): HttpReply {
        val ua = creds.userAgent.ifBlank {
            "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
        }
        val headers = listOf(
            HeaderPair("Cookie", creds.cookie.trim().replace("\n", "").replace("\r", "")),
            HeaderPair("X-Client-Platform", "web"),
            HeaderPair("Content-Type", "application/json"),
            HeaderPair("Accept", "application/json, text/plain, */*"),
            HeaderPair("Language", "zh-CN"),
            HeaderPair("User-Agent", ua),
            HeaderPair("Origin", "https://www.workbuddy.cn"),
            HeaderPair("Referer", "https://www.workbuddy.cn/"),
        )
        return HttpClient.postJson("https://www.workbuddy.cn$path", headers, body)
    }

    companion object {
        const val BASE = "https://www.workbuddy.cn"
    }
}

data class WbGroup(val key: String, val label: String, val credits: BigDecimal)

data class WbSummary(val total: BigDecimal, val groups: List<WbGroup>)

data class WbPack(
    val name: String,
    val remaining: BigDecimal?,
    val expireAt: Long?,
    val note: String? = null,
)

object WorkBuddyParser {
    data class WbCheckin(val checkedInToday: Boolean?, val streakDays: Int?, val rawNote: String? = null)

    fun businessCode(root: JsonObject): Long? {
        val c = root.field("code") ?: root.field("ret") ?: root.field("status")
        return c?.let {
            when (it) {
                is JsonPrimitive -> it.content.toLongOrNull() ?: it.content.toDoubleOrNull()?.toLong()
                else -> null
            }
        }
    }

    fun businessMessage(root: JsonObject): String? =
        root.str("message") ?: root.str("msg") ?: root.str("error") ?: root.findKey("message", "msg")?.str("value")
            ?: (root.findKey("message", "msg") as? JsonPrimitive)?.content

    fun isAuthFailure(root: JsonObject): Boolean {
        val code = businessCode(root)
        val msg = (businessMessage(root) ?: "").lowercase(Locale.ROOT)
        return code == 401L || code == 403L || msg.contains("未登录") || msg.contains("登录已过期") ||
            msg.contains("unauthorized") || msg.contains("token expired") || msg.contains("未授权")
    }

    private fun unwrap(root: JsonObject): JsonObject {
        var current: JsonObject = root
        repeat(3) {
            val data = current.field("data")?.jsonObj()
            if (data != null && (current.field("TotalCredits") == null && data.field("TotalCredits") != null ||
                    data.field("CreditGroups") != null || data.field("Response") != null || data.field("data") != null)) {
                current = data
            } else if (data != null && current.field("TotalCredits") == null) {
                current = data
            } else {
                return current
            }
        }
        return current
    }

    fun parseSummary(root: JsonObject): WbSummary? {
        val data = unwrap(root)
        val total = data.findKey("TotalCredits", "totalCredits", "TotalCredit")?.let {
            when (it) {
                is JsonPrimitive -> it.asBigDecimalOrNull()
                is JsonObject -> it.field("Precise")?.asBigDecimalOrNull() ?: it.field("Value")?.asBigDecimalOrNull()
                else -> null
            }
        }
        val groupsEl = data.findKey("CreditGroups", "creditGroups")
        val groups = parseGroups(groupsEl)
        val finalTotal = total ?: groups.fold(BigDecimal.ZERO) { a, b -> a + b.credits }
        if (total == null && groups.isEmpty()) return null
        return WbSummary(finalTotal, groups)
    }

    private fun parseGroups(el: JsonElement?): List<WbGroup> {
        if (el == null) return emptyList()
        val result = mutableListOf<WbGroup>()
        fun add(key: String, credits: BigDecimal?) {
            if (credits == null) return
            val label = when (key.lowercase(Locale.ROOT)) {
                "plan_base" -> "套餐基础"
                "plan_bonus" -> "套餐赠送"
                "addon", "add_on" -> "加量包"
                "benefit" -> "活动/签到奖励"
                else -> key
            }
            result += WbGroup(key, label, credits)
        }
        when (el) {
            is JsonArray -> for (item in el) {
                val o = item.jsonObj() ?: continue
                val key = o.str("Key") ?: o.str("GroupKey") ?: o.str("Group") ?: o.str("GroupName")
                    ?: o.str("Name") ?: o.str("name") ?: "other"
                val credits = listOf("Credits", "TotalCredits", "Amount", "Value", "Credit", "Precise", "credits")
                    .firstNotNullOfOrNull { k ->
                        val v = o.field(k)
                        when (v) {
                            is JsonPrimitive -> v.asBigDecimalOrNull()
                            is JsonObject -> v.field("Precise")?.asBigDecimalOrNull() ?: v.field("Value")?.asBigDecimalOrNull()
                            else -> null
                        }
                    }
                add(key, credits)
            }
            is JsonObject -> for ((key, v) in el) {
                val credits = when (v) {
                    is JsonPrimitive -> v.asBigDecimalOrNull()
                    is JsonObject -> listOf("Credits", "Amount", "Value", "Precise")
                        .firstNotNullOfOrNull { k -> v.field(k)?.asBigDecimalOrNull() }
                    else -> null
                }
                add(key, credits)
            }
            else -> Unit
        }
        return result
    }

    private fun preciseValue(o: JsonObject, candidates: List<String>): BigDecimal? {
        // 1) 直接候选字段（含 Precise 变体）
        for (k in candidates) {
            for (variant in listOf("${k}Precise", "${k}_precise", k)) {
                o.field(variant)?.let { v ->
                    val dec = when (v) {
                        is JsonPrimitive -> v.asBigDecimalOrNull()
                        is JsonObject -> v.field("Precise")?.asBigDecimalOrNull()
                            ?: v.field("precise")?.asBigDecimalOrNull()
                            ?: v.field("Value")?.asBigDecimalOrNull()
                        else -> null
                    }
                    if (dec != null) return dec
                }
            }
        }
        // 2) 任意 *Precise 数值字段
        o.entries.firstOrNull { it.key.endsWith("Precise", ignoreCase = true) && it.value.asBigDecimalOrNull() != null }
            ?.let { return it.value.asBigDecimalOrNull() }
        return null
    }

    private fun extractAccountsArray(root: JsonObject?): JsonArray? {
        val data = unwrap(root ?: return null)
        var accounts = data.findKey("Accounts") as? JsonArray
        if (accounts == null) {
            val resp = data.field("Response")?.jsonObj() ?: data.field("response")?.jsonObj()
            val nested = resp?.field("Data")?.jsonObj() ?: resp?.field("data")?.jsonObj()
            accounts = (nested?.field("Accounts") ?: data.field("List") ?: data.field("Items") ?: data.field("Resources")) as? JsonArray
        }
        if (accounts == null) {
            val anyArray = data.findKey("List", "Items", "Resources", "Records")
            if (anyArray is JsonArray && anyArray.firstOrNull()?.jsonObj()?.let {
                    it.field("ExpiredTime") != null || it.field("CycleEndTime") != null || it.field("DeductionEndTime") != null
                } == true
            ) {
                accounts = anyArray
            }
        }
        return accounts
    }

    fun parseResources(root: JsonObject): List<WbPack> {
        val accounts = extractAccountsArray(root) ?: return emptyList()
        val list = mutableListOf<WbPack>()
        for (item in accounts) {
            val o = item.jsonObj() ?: continue
            val name = attributeName(o) ?: o.str("PackageName") ?: o.str("Name") ?: o.str("ResourceName") ?: o.str("Title") ?: "积分包"
            val remaining = preciseValue(o, listOf("Remaining", "Balance", "Amount", "Avail"))
                ?: preciseValue(o, listOf("Credits", "TotalCredits", "Total"))
            val expiry = parseExpiry(o)
            val note = o.str("AccountName") ?: o.str("PackageName")
            list += WbPack(name = name, remaining = remaining, expireAt = expiry, note = note)
        }
        return list.sortedWith(compareBy<WbPack> { it.expireAt == null }.thenBy { it.expireAt ?: Long.MAX_VALUE })
    }

    private fun attributeValue(o: JsonObject, vararg names: String): String? {
        val attrs = o.field("AccountAttributes") as? JsonArray ?: return null
        for (a in attrs) {
            val ao = a.jsonObj() ?: continue
            val key = ao.str("Key") ?: ao.str("key") ?: continue
            if (names.any { key.equals(it, ignoreCase = true) }) {
                val v = ao.str("Value") ?: ao.str("value")
                if (!v.isNullOrBlank()) return v
            }
        }
        return null
    }

    private fun attributeName(o: JsonObject): String? =
        attributeValue(o, "grantReason", "grant_reason")

    private fun capDecimal(el: JsonElement?): BigDecimal? = when (el) {
        is JsonPrimitive -> el.asBigDecimalOrNull()
        is JsonObject -> el.field("Precise")?.asBigDecimalOrNull() ?: el.field("Value")?.asBigDecimalOrNull()
        else -> null
    }

    /** 从积分资源包列表提取近 31 天的积分发放收入（签到/套餐/赠送/活动等），按 ResourceId 去重写入 out。 */
    fun parseResourceGrantsInto(root: JsonObject?, now: Long, out: MutableMap<String, LedgerEntry>) {
        val accounts = extractAccountsArray(root) ?: return
        val minGrantMs = now - 31L * 86_400_000L
        val maxGrantMs = now + 86_400_000L
        for (item in accounts) {
            val o = item.jsonObj() ?: continue
            val id = o.str("ResourceId") ?: o.str("resourceId")
            val pkgCode = o.str("PackageCode").orEmpty()
            val grantSource = attributeValue(o, "grantSource", "grant_source")
                ?: o.str("grantSource") ?: o.str("GrantSource") ?: ""
            val rawName = attributeName(o) ?: o.str("PackageName") ?: o.str("Name") ?: o.str("ResourceName")
            val name = when {
                !rawName.isNullOrBlank() && !rawName.contains("Check-in", ignoreCase = true) -> rawName
                grantSource.contains("checkin", ignoreCase = true) || rawName?.contains("Check-in", ignoreCase = true) == true -> "每日签到奖励"
                grantSource.contains("invite", ignoreCase = true) -> "邀请好友奖励"
                grantSource.contains("compensation", ignoreCase = true) -> "积分补偿"
                pkgCode.startsWith("TCACA_code_006") -> "注册欢迎奖励"
                !rawName.isNullOrBlank() -> rawName
                else -> "积分发放"
            }
            val slice = (o.field("SlicePeriodUsageDetails") as? JsonArray)?.firstOrNull()?.jsonObj()
            val total = (slice?.let {
                capDecimal(it.field("SlicePeriodCapacitySizePrecise") ?: it.field("SlicePeriodCapacitySize"))
            }) ?: listOf(
                "CycleCapacitySizePrecise", "CycleCapacitySize", "CapacitySize", "TotalCapacity", "TotalCredits", "Credits", "Amount",
            ).firstNotNullOfOrNull { k -> capDecimal(o.field(k)) } ?: continue
            if (total.compareTo(BigDecimal.ZERO) <= 0) continue
            val remain = (slice?.let {
                capDecimal(it.field("SlicePeriodCapacityRemainPrecise") ?: it.field("SlicePeriodCapacityRemain"))
            }) ?: listOf("CycleCapacityRemainPrecise", "CycleCapacityRemain", "RemainingPrecise", "Remaining")
                .firstNotNullOfOrNull { k -> capDecimal(o.field(k)) }
            val expireAt = parseExpiry(o)
            val grantMs = listOf(
                "DeductionStartTime", "CreateTime", "CycleStartTime", "StartTime", "GrantTime", "CreatedTime", "grantTime", "createTime", "create_time",
            ).firstNotNullOfOrNull { k -> parseTimeToMillis(o.field(k)) } ?: expireAt?.minus(30L * 86_400_000L) ?: continue
            if (grantMs !in minGrantMs..maxGrantMs) continue
            val key = id?.let { "rid:$it" } ?: "anon:${name}|${total}|$grantMs"
            if (out.containsKey(key)) continue
            val subtitle = listOfNotNull(
                "积分发放",
                remain?.let { "剩余 ${formatCount(it, 2)} 积分" },
            ).joinToString(" · ")
            out[key] = LedgerEntry(
                title = name,
                amount = total.stripTrailingZeros().toPlainString(),
                isIncome = true,
                timestampMs = grantMs,
                subtitle = subtitle,
                unit = "积分",
            )
        }
    }

    private fun parseExpiry(o: JsonObject): Long? {
        o.field("DeductionEndTime")?.let { v ->
            val ms = parseTimeToMillis(v)
            if (ms != null && ms > 100_000_000_000L) return ms
        }
        val expired = o.str("ExpiredTime") ?: o.str("expiredTime")
        if (!expired.isNullOrBlank()) {
            parseTimeToMillis(JsonPrimitive(expired))?.takeIf { it > 100_000_000_000L }?.let { return it }
        }
        val cycle = o.str("CycleEndTime") ?: o.str("cycleEndTime")
        if (!cycle.isNullOrBlank()) {
            parseTimeToMillis(JsonPrimitive(cycle))?.let { if (it > 100_000_000_000L) return it }
        }
        return null
    }

    fun parseCheckinStatus(root: JsonObject): WbCheckin {
        val data = unwrap(root)
        val src = findObjectContaining(data, listOf("checked", "checkin", "streak", "continuous")) ?: data
        val checked = firstBool(src, listOf(
            "checkedInToday", "todayCheckedIn", "isCheckedInToday", "isCheckedIn", "checkedIn",
            "hasCheckedIn", "hasCheckedInToday", "todayChecked",
        ))
        val streak = firstLong(src, listOf(
            "continuousDays", "consecutiveDays", "streakDays", "checkinDays", "continuousCheckinDays",
            "streak", "days",
        ))?.toInt()
        return WbCheckin(checked, streak)
    }

    private fun findObjectContaining(o: JsonObject, keywords: List<String>): JsonObject? {
        if (o.keys.any { k -> keywords.any { k.lowercase(Locale.ROOT).contains(it) } }) return o
        for (v in o.values) {
            if (v is JsonObject) findObjectContaining(v, keywords)?.let { return it }
            if (v is JsonArray) for (it in v) if (it is JsonObject) findObjectContaining(it, keywords)?.let { return it }
        }
        return null
    }

    private fun firstBool(o: JsonObject, keys: List<String>): Boolean? {
        for (k in keys) o.field(k)?.asBooleanOrNull()?.let { return it }
        return null
    }

    private fun firstLong(o: JsonObject, keys: List<String>): Long? {
        for (k in keys) o.field(k)?.asLongOrNull()?.let { return it }
        return null
    }

    fun findReward(root: JsonObject): BigDecimal? {
        val data = unwrap(root)
        val src = findObjectContaining(data, listOf("reward", "credits")) ?: data
        return listOf("rewardCredits", "reward", "credits", "amount", "points")
            .firstNotNullOfOrNull { k -> src.field(k)?.asBigDecimalOrNull() }
    }

    private fun findArrayByKeys(el: JsonElement?, keys: Set<String>, depth: Int = 0): JsonArray? {
        if (el == null || depth > 6) return null
        if (el is JsonObject) {
            for ((k, v) in el) {
                if (k in keys && v is JsonArray) return v
            }
            for ((_, v) in el) {
                if (v is JsonObject) findArrayByKeys(v, keys, depth + 1)?.let { return it }
            }
        }
        return null
    }

    /** 单次请求扣费明细：credit 为正表示消耗（支出），负值视为退款/回补（收入）。 */
    fun parseRequestUsage(root: JsonObject): List<LedgerEntry> {
        val arr = findArrayByKeys(root, setOf("data", "Data", "list", "List", "records", "Records", "items", "Items")) ?: return emptyList()
        val out = mutableListOf<LedgerEntry>()
        for (item in arr) {
            val o = item.jsonObj() ?: continue
            val credit = o.field("credit")?.asBigDecimalOrNull()
                ?: o.field("credits")?.asBigDecimalOrNull()
                ?: o.field("amount")?.asBigDecimalOrNull() ?: continue
            if (credit.compareTo(BigDecimal.ZERO) == 0) continue
            val model = listOf("model", "modelName", "model_name").firstNotNullOfOrNull { o.str(it) }?.takeIf { it.isNotBlank() }
            val client = listOf("client", "appType", "app_type").firstNotNullOfOrNull { o.str(it) }?.takeIf { it.isNotBlank() }
            val preview = listOf("inputTrunc", "user_input_preview", "prompt", "summary", "detail")
                .firstNotNullOfOrNull { o.str(it) }?.trim()?.replace("\n", " ")?.takeIf { it.isNotBlank() }
            val subtitle = listOfNotNull(
                client?.let { "来源 $it" },
                preview?.take(48),
            ).joinToString(" · ").ifBlank { null }
            val ts = parseTimeToMillis(o.field("requestTime") ?: o.field("createTime") ?: o.field("time"))
            out += LedgerEntry(
                title = model ?: if (credit.signum() > 0) "模型调用消耗" else "积分回补",
                amount = credit.abs().stripTrailingZeros().toPlainString(),
                isIncome = credit.signum() < 0,
                timestampMs = ts,
                subtitle = subtitle,
                unit = "积分",
            )
        }
        return out.sortedByDescending { it.timestampMs ?: 0L }
    }

    fun parseDailyUsage(root: JsonObject): List<DailyPoint> {
        val arr = findArrayByKeys(root, setOf("data", "Data", "list", "List", "records", "Records", "daily", "items")) ?: return emptyList()
        val out = mutableListOf<DailyPoint>()
        for (item in arr) {
            val o = item.jsonObj() ?: continue
            val dayRaw = listOf("date", "day", "statDate", "stat_date").firstNotNullOfOrNull { o.str(it) } ?: continue
            val day = dayRaw.trim().take(10).replace('/', '-')
            val credit = o.field("credit")?.asBigDecimalOrNull()
                ?: o.field("credits")?.asBigDecimalOrNull()
                ?: o.field("totalCredit")?.asBigDecimalOrNull() ?: continue
            out += DailyPoint(day = day, cost = credit.abs().stripTrailingZeros().toPlainString())
        }
        return out.sortedBy { it.day }
    }

    fun buildSnapshot(
        account: QuotaAccount,
        summary: WbSummary,
        packs: List<WbPack>,
        checkin: WbCheckin?,
        status: SnapshotStatus,
        staleNote: String?,
        lastSuccessAt: Long,
        now: Long = System.currentTimeMillis(),
        daily: List<DailyPoint> = emptyList(),
        ledger: List<LedgerEntry> = emptyList(),
    ): QuotaSnapshot {
        val breakdown = mutableListOf<MetricItem>()
        val bars = mutableListOf<QuotaBar>()
        for (g in summary.groups) {
            breakdown += MetricItem(g.label, "${formatCount(g.credits, 2)} 积分")
            val fraction = if (summary.total > BigDecimal.ZERO) {
                g.credits.divide(summary.total, 4, RoundingMode.HALF_UP).toFloat().coerceIn(0f, 1f)
            } else 0f
            val pct = String.format(Locale.US, "%.1f", fraction * 100f).trimEnd('0').trimEnd('.')
            bars += QuotaBar(
                label = g.label,
                progress = fraction,
                text = "${formatCount(g.credits, 2)} 积分（占总积分 $pct%）",
                caption = null,
                tone = MetricTone.NORMAL,
            )
        }
        if (checkin != null) {
            val parts = buildList {
                add(
                    when (checkin.checkedInToday) {
                        true -> "今日已签到"
                        false -> "今日未签到"
                        null -> "签到状态未知"
                    }
                )
                checkin.streakDays?.let { add("连签 $it 天") }
            }
            breakdown += MetricItem("每日签到", parts.joinToString(" · "), if (checkin.checkedInToday == true) MetricTone.GOOD else MetricTone.NORMAL)
        }
        val packInfos = packs.map { p ->
            PackInfo(
                name = p.name,
                amount = formatCount(p.remaining, 2),
                unit = "积分",
                expireAtMs = p.expireAt,
                note = p.note,
            )
        }
        val nearest = packs.mapNotNull { it.expireAt }.minOrNull()?.let { ts ->
            ExpiryInfo(
                label = "最近积分包到期",
                timestampMs = ts,
                daysLeft = ((ts - now) / 86_400_000.0).let { if (it >= 0) Math.ceil(it).toInt() else Math.floor(it).toInt() },
            )
        }
        return QuotaSnapshot(
            accountId = account.id,
            title = account.label.ifBlank { "WorkBuddy" },
            subtitle = "WorkBuddy 积分",
            primary = MetricValue(summary.total.stripTrailingZeros().toPlainString(), "积分", "总积分"),
            breakdown = breakdown,
            bars = bars,
            nearestExpiry = nearest,
            availableActions = listOf(QuickActionId.CHECKIN),
            status = status,
            staleNote = staleNote,
            fetchedAt = now,
            lastSuccessAt = lastSuccessAt,
            packs = packInfos,
            daily = daily,
            ledger = ledger,
            detailNote = "数据来自 WorkBuddy 网页只读接口（Cookie 会话）；收支明细含近 30 天请求扣费流水与积分包发放收入（签到/赠送/套餐/活动）",
        )
    }
}
