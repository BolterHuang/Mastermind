package com.mastermind.dashboard.data.remote.provider

import com.mastermind.dashboard.data.model.ActionResult
import com.mastermind.dashboard.data.model.DailyPoint
import com.mastermind.dashboard.data.model.HeaderPair
import com.mastermind.dashboard.data.model.MetricItem
import com.mastermind.dashboard.data.model.MetricTone
import com.mastermind.dashboard.data.model.MetricValue
import com.mastermind.dashboard.data.model.ModelUsage
import com.mastermind.dashboard.data.model.ProviderKind
import com.mastermind.dashboard.data.model.QuotaAccount
import com.mastermind.dashboard.data.model.QuotaSnapshot
import com.mastermind.dashboard.data.model.RefreshOutcome
import com.mastermind.dashboard.data.model.SnapshotStatus
import com.mastermind.dashboard.data.model.StoredCredentials
import com.mastermind.dashboard.data.model.UsageSummary
import com.mastermind.dashboard.data.remote.HttpClient
import com.mastermind.dashboard.data.remote.asBigDecimalOrNull
import com.mastermind.dashboard.data.remote.extractErrorCode
import com.mastermind.dashboard.data.remote.extractErrorMessage
import com.mastermind.dashboard.data.remote.field
import com.mastermind.dashboard.data.remote.formatTokens
import com.mastermind.dashboard.data.remote.jsonObj
import com.mastermind.dashboard.data.remote.parseJsonObjectOrNull
import com.mastermind.dashboard.data.remote.parseJsonOrNull
import com.mastermind.dashboard.data.remote.parseTimeToMillis
import com.mastermind.dashboard.data.remote.str
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

class DeepSeekAdapter : ProviderAdapter {
    override val kind = ProviderKind.DEEPSEEK

    override fun validate(account: QuotaAccount, creds: StoredCredentials): String? {
        if (creds.apiKey.isBlank() && creds.webToken.isBlank()) return "请填写 DeepSeek API Key（sk-…）或网页登录"
        return null
    }

    override suspend fun refresh(account: QuotaAccount, creds: StoredCredentials): RefreshOutcome {
        val now = System.currentTimeMillis()
        if (creds.apiKey.isBlank() && creds.webToken.isBlank()) {
            return RefreshOutcome(
                SnapshotSupport.error(account, SnapshotStatus.AUTH_EXPIRED, "缺少 DeepSeek API Key，点击编辑填写或登录授权"),
            )
        }

        var balance: DeepSeekBalance? = null
        var staleNote: String? = null
        var status = SnapshotStatus.OK

        if (creds.apiKey.isNotBlank()) {
            try {
                val balanceResp = HttpClient.get(
                    url = "$DEEPSEEK_API/user/balance",
                    headers = listOf(HeaderPair("Authorization", "Bearer ${creds.apiKey.trim()}")),
                )
                if (!balanceResp.isSuccessful) {
                    // 只有 API Key 时余额失败是主错误；若同时有网页用量令牌，仍尝试给出用量
                    if (creds.webToken.isBlank()) {
                        val s = if (balanceResp.code == 401) SnapshotStatus.AUTH_EXPIRED else SnapshotStatus.NETWORK_ERROR
                        val msg = extractErrorMessage(balanceResp.body) ?: "HTTP ${balanceResp.code}"
                        return RefreshOutcome(SnapshotSupport.error(account, s, "余额查询失败：$msg", credsHint = true))
                    }
                    status = SnapshotStatus.PARTIAL
                    staleNote = "余额查询失败（HTTP ${balanceResp.code}），暂仅显示网页用量"
                } else {
                    val json = balanceResp.body.parseJsonOrNull()
                    balance = json?.let { DeepSeekParser.parseBalance(it) }
                    if (balance == null) {
                        if (creds.webToken.isBlank()) {
                            return RefreshOutcome(SnapshotSupport.error(account, SnapshotStatus.PARSE_ERROR, "无法解析余额字段 balance_infos"))
                        }
                        status = SnapshotStatus.PARTIAL
                        staleNote = "余额解析失败，暂仅显示网页用量"
                    }
                }
            } catch (e: Exception) {
                if (creds.webToken.isBlank()) {
                    return RefreshOutcome(
                        SnapshotSupport.error(account, SnapshotStatus.NETWORK_ERROR, "余额查询失败：${e.message ?: "网络错误"}"),
                    )
                }
                status = SnapshotStatus.PARTIAL
                staleNote = "余额网络错误，暂仅显示网页用量"
            }
        }

        var daily: List<DailyPoint> = emptyList()
        var usage: UsageSummary? = null
        var modelUsage: List<ModelUsage> = emptyList()
        if (creds.webToken.isNotBlank()) {
            when (val usageResult = fetchUsage(creds)) {
                is UsageFetch.Ok -> {
                    daily = usageResult.daily
                    modelUsage = usageResult.modelUsage
                    usage = DeepSeekParser.buildUsageSummary(daily, unit = usageResult.unit)
                    if (daily.isEmpty() && modelUsage.isEmpty()) {
                        staleNote = listOfNotNull(staleNote, "近 30 天未返回模型调用记录（确认网页用量令牌对应账号有 API 调用）").joinToString("；")
                    }
                }
                is UsageFetch.AuthExpired -> {
                    status = SnapshotStatus.PARTIAL
                    staleNote = listOfNotNull(staleNote, "网页用量令牌已失效（或被其他账号挤掉），请进编辑页点「登录 platform.deepseek.com」重新获取").joinToString("；")
                }
                is UsageFetch.Failed -> {
                    status = SnapshotStatus.PARTIAL
                    staleNote = listOfNotNull(staleNote, "用量查询失败：${usageResult.reason}").joinToString("；")
                }
            }
        } else {
            staleNote = listOfNotNull(staleNote, "未授权网页用量令牌（仅显示余额；在编辑页点「登录 platform.deepseek.com」可查看模型用量）").joinToString("；")
        }

        val snap = DeepSeekParser.buildSnapshot(
            account = account,
            balance = balance,
            daily = daily,
            usage = usage,
            status = status,
            staleNote = staleNote,
            lastSuccessAt = now,
            modelUsage = modelUsage,
        )
        return RefreshOutcome(snap)
    }

    override suspend fun runAction(account: QuotaAccount, creds: StoredCredentials, action: com.mastermind.dashboard.data.model.QuickActionId): ActionResult =
        ActionResult(false, "DeepSeek 暂不支持该操作")

    private sealed interface UsageFetch {
        data class Ok(val daily: List<DailyPoint>, val modelUsage: List<ModelUsage>, val unit: String) : UsageFetch
        data object AuthExpired : UsageFetch
        data class Failed(val reason: String) : UsageFetch
    }

    private suspend fun fetchUsage(creds: StoredCredentials): UsageFetch {
        val now = System.currentTimeMillis()
        val zone = ZoneId.systemDefault()
        val tzSec = zone.rules.getOffset(Instant.ofEpochMilli(now)).totalSeconds
        // 与官方 m5/hl 完全一致：start = 29 天前当地 0 点秒值，end = 次日当地 0 点秒值（整天区间），tz = 时区秒偏移
        val today = LocalDate.now(zone)
        val startSec = today.minusDays(29).atStartOfDay(zone).toEpochSecond()
        val endSec = today.plusDays(1).atStartOfDay(zone).toEpochSecond()
        val token = cleanWebToken(creds.webToken)
        if (token.isBlank()) return UsageFetch.AuthExpired
        val ua = creds.userAgent.ifBlank { DESKTOP_UA }
        val headers = buildList {
            add(HeaderPair("Authorization", "Bearer $token"))
            add(HeaderPair("User-Agent", ua))
            add(HeaderPair("Accept", "application/json, text/plain, */*"))
            add(HeaderPair("Referer", "https://platform.deepseek.com/usage"))
            if (creds.cookie.isNotBlank()) add(HeaderPair("Cookie", creds.cookie))
            if (creds.deviceId.isNotBlank()) {
                add(HeaderPair("x-device-id", creds.deviceId))
                add(HeaderPair("x-device-model", ""))
            }
        }
        return try {
            val amountResp = HttpClient.get(
                "https://platform.deepseek.com/api/v0/usage/by_api_key/amount?start=$startSec&end=$endSec&tz=$tzSec",
                headers,
            )
            if (amountResp.code == 401 || amountResp.code == 403) {
                return if (amountResp.body.parseJsonObjectOrNull()?.field("code")?.asBigDecimalOrNull() == null) {
                    UsageFetch.Failed("用量接口被网关拦截（HTTP ${amountResp.code}），请重新登录网页令牌")
                } else {
                    UsageFetch.AuthExpired
                }
            }
            if (!amountResp.isSuccessful || amountResp.looksLikeHtml) {
                return UsageFetch.Failed("用量接口 HTTP ${amountResp.code}（可能触发风控校验，请重新登录网页令牌）")
            }
            val amountObj = amountResp.body.parseJsonObjectOrNull()
                ?: return UsageFetch.Failed("用量返回不是合法 JSON")
            val code = amountObj.field("code")?.asBigDecimalOrNull()?.toLong()
            if (code != null && code != 0L) {
                if (code == 40002L || code == 40003L || code == 401L) return UsageFetch.AuthExpired
                return UsageFetch.Failed("业务错误 code=$code（${amountObj.str("msg") ?: "未知"}）")
            }
            val dataObj = amountObj.field("data")?.jsonObj()
            val bizCode = dataObj?.field("biz_code")?.asBigDecimalOrNull()?.toLong()
            if (bizCode != null && bizCode != 0L) {
                if (bizCode == 40002L || bizCode == 40003L) return UsageFetch.AuthExpired
                return UsageFetch.Failed("用量接口 biz_code=$bizCode（${dataObj.str("biz_msg") ?: dataObj.str("msg") ?: "未知"}）")
            }
            val amountJson: JsonElement = amountObj

            val costResp = runCatching {
                HttpClient.get(
                    "https://platform.deepseek.com/api/v0/usage/by_api_key/cost?start=$startSec&end=$endSec&tz=$tzSec",
                    headers,
                )
            }.getOrNull()
            val costObj = costResp?.takeIf { it.isSuccessful && !it.looksLikeHtml }?.body?.parseJsonObjectOrNull()
            val costCode = costObj?.field("code")?.asBigDecimalOrNull()?.toLong()
            if (costCode == 40002L || costCode == 40003L) return UsageFetch.AuthExpired

            val daily = DeepSeekParser.parseUsageSeries(amountJson, costObj, tzOffsetSeconds = tzSec)
            val models = DeepSeekParser.parseModelUsage(amountJson, costObj)
            val unit = DeepSeekParser.parseUsageCurrency(costObj)
            UsageFetch.Ok(daily, models, unit)
        } catch (e: Exception) {
            UsageFetch.Failed(e.message ?: "网络错误")
        }
    }

    companion object {
        const val DEEPSEEK_API = "https://api.deepseek.com"
        const val DESKTOP_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

        fun cleanWebToken(raw: String): String {
            var t = raw.trim().removePrefix("Bearer ").trim()
            if (t.startsWith("{")) {
                t.parseJsonObjectOrNull()?.let { o ->
                    t = (o.str("value") ?: o.str("token") ?: "").trim()
                }
            }
            return t.trim('"')
        }
    }
}

data class DeepSeekBalance(
    val currency: String,
    val total: BigDecimal,
    val granted: BigDecimal,
    val toppedUp: BigDecimal,
    val isAvailable: Boolean,
)

object DeepSeekParser {

    fun parseBalance(root: JsonElement): DeepSeekBalance? {
        val obj = root.jsonObj() ?: return null
        val available = obj.field("is_available")?.let { (it as? JsonPrimitive)?.content?.toBooleanStrictOrNull() } ?: true
        val infos = obj.field("balance_infos") as? JsonArray
        val list = infos?.mapNotNull { it as? JsonObject }?.mapNotNull { bo ->
            val currency = bo.str("currency") ?: "CNY"
            val total = bo.field("total_balance")?.asBigDecimalOrNull() ?: return@mapNotNull null
            DeepSeekBalance(
                currency = currency,
                total = total,
                granted = bo.field("granted_balance")?.asBigDecimalOrNull() ?: BigDecimal.ZERO,
                toppedUp = bo.field("topped_up_balance")?.asBigDecimalOrNull() ?: BigDecimal.ZERO,
                isAvailable = available,
            )
        }.orEmpty()
        if (list.isEmpty()) {
            val total = obj.field("total_balance")?.asBigDecimalOrNull() ?: return null
            return DeepSeekBalance(
                currency = obj.str("currency") ?: "CNY",
                total = total,
                granted = obj.field("granted_balance")?.asBigDecimalOrNull() ?: BigDecimal.ZERO,
                toppedUp = obj.field("topped_up_balance")?.asBigDecimalOrNull() ?: BigDecimal.ZERO,
                isAvailable = available,
            )
        }
        return list.firstOrNull { it.currency.equals("CNY", true) } ?: list.first()
    }

    fun buildSnapshot(
        account: QuotaAccount,
        balance: DeepSeekBalance?,
        daily: List<DailyPoint>,
        usage: UsageSummary?,
        status: SnapshotStatus,
        staleNote: String?,
        lastSuccessAt: Long,
        now: Long = System.currentTimeMillis(),
        modelUsage: List<ModelUsage> = emptyList(),
    ): QuotaSnapshot {
        val currencyUnit = balance?.let { if (it.currency.equals("USD", true)) "$" else "¥" } ?: usage?.monthCost?.unit ?: "¥"
        val breakdown = buildList {
            if (balance != null) {
                add(MetricItem("充值余额", "$currencyUnit${balance.toppedUp.money()}", MetricTone.NORMAL))
                add(MetricItem("赠金余额", "$currencyUnit${balance.granted.money()}", MetricTone.GOOD))
                if (!balance.isAvailable) add(MetricItem("账户状态", "余额不足，API 不可用", MetricTone.DANGER))
            }
            if (modelUsage.isNotEmpty()) {
                val totalTokens = modelUsage.sumOf { it.tokens ?: 0L }
                val totalCalls = modelUsage.sumOf { it.calls ?: 0L }
                add(MetricItem("近 30 天模型 Tokens", formatTokens(totalTokens), MetricTone.NORMAL))
                if (totalCalls > 0L) add(MetricItem("近 30 天请求次数", "$totalCalls 次", MetricTone.MUTED))
            }
        }
        val primary = if (balance != null) {
            MetricValue(balance.total.toPlainString(), currencyUnit, "总余额")
        } else {
            usage?.monthCost ?: MetricValue("0", currencyUnit, "近 30 天消费")
        }
        return QuotaSnapshot(
            accountId = account.id,
            title = account.label.ifBlank { "DeepSeek" },
            subtitle = "DeepSeek 开放平台",
            primary = primary,
            breakdown = breakdown,
            bars = emptyList(),
            usage = usage,
            status = status,
            staleNote = staleNote,
            fetchedAt = now,
            lastSuccessAt = lastSuccessAt,
            daily = daily,
            modelUsage = modelUsage,
            detailNote = if (modelUsage.isNotEmpty() || daily.isNotEmpty()) {
                "模型用量与按日消费来自 DeepSeek 网页用量接口（近 30 天，按模型汇总 Tokens、请求次数与费用）"
            } else null,
        )
    }

    fun buildUsageSummary(daily: List<DailyPoint>, unit: String = "¥"): UsageSummary? {
        if (daily.isEmpty()) return null
        val today = LocalDate.now().toString()
        val todayCost = daily.firstOrNull { it.day == today }?.cost?.toBigDecimalOrNull()
        val month = daily.mapNotNull { it.cost.toBigDecimalOrNull() }.fold(BigDecimal.ZERO) { a, b -> a + b }
        val todayTokens = daily.firstOrNull { it.day == today }?.tokens
        val monthTokens = daily.sumOf { it.tokens ?: 0L }
        return UsageSummary(
            todayCost = todayCost?.let { MetricValue(it.stripTrailingZeros().toPlainString(), unit, "今日消费") },
            monthCost = MetricValue(month.stripTrailingZeros().toPlainString(), unit, "近 30 天消费"),
            todayTokens = todayTokens,
            monthTokens = monthTokens,
            note = "用量数据来自 DeepSeek 网页会话（近 30 天）",
        )
    }

    fun parseUsageCurrency(costRoot: JsonElement?): String {
        val biz = unwrapBizData(costRoot)
        val arr = biz?.field("data") as? JsonArray
        val currencies = arr?.mapNotNull { it.jsonObj()?.str("currency") }.orEmpty()
        val ccy = currencies.firstOrNull { it.equals("USD", true) } ?: currencies.firstOrNull { it.equals("CNY", true) } ?: currencies.firstOrNull()
        return if (ccy.equals("USD", true)) "$" else "¥"
    }

    /** 兼容官方真实结构（data.biz_data.series[].buckets[].usage.* 与 cost 的 data.biz_data.data[].series）及早期数组结构。 */
    fun parseUsageSeries(amountRoot: JsonElement?, costRoot: JsonElement?, tzOffsetSeconds: Int = 28_800): List<DailyPoint> {
        val cost = costByDay(costRoot, tzOffsetSeconds)
        val amount = amountByDay(amountRoot, tzOffsetSeconds)
        if (amount.isNotEmpty() || cost.isNotEmpty()) {
            val days = (amount.keys + cost.keys).toSortedSet()
            return days.map { day ->
                val rec = amount[day]
                DailyPoint(
                    day = day,
                    cost = (cost[day] ?: rec?.cost ?: BigDecimal.ZERO).stripTrailingZeros().toPlainString(),
                    tokens = rec?.tokens,
                    calls = rec?.calls,
                )
            }
        }
        return legacyParseUsageSeries(amountRoot, costRoot)
    }

    fun parseModelUsage(amountRoot: JsonElement?, costRoot: JsonElement?): List<ModelUsage> {
        val costMap = mutableMapOf<String, BigDecimal>()
        val bizCost = unwrapBizData(costRoot)
        val dataArr = bizCost?.field("data") as? JsonArray
        val costBlocks = dataArr?.mapNotNull { it.jsonObj() }.orEmpty()
        val chosen = costBlocks.firstOrNull { it.str("currency").equals("CNY", true) } ?: costBlocks.firstOrNull()
        val costSeries = (chosen?.field("series") as? JsonArray) ?: (bizCost?.field("series") as? JsonArray)
        costSeries?.forEach { el ->
            val o = el.jsonObj() ?: return@forEach
            val model = o.str("model") ?: o.str("model_name") ?: return@forEach
            val buckets = o.field("buckets") as? JsonArray ?: return@forEach
            for (b in buckets) {
                val bo = b.jsonObj() ?: continue
                val v = bo.field("cost")?.asBigDecimalOrNull() ?: continue
                costMap[model] = (costMap[model] ?: BigDecimal.ZERO) + v
            }
        }

        data class Agg(var tokens: Long = 0L, var calls: Long = 0L, var hasTokens: Boolean = false)
        val agg = mutableMapOf<String, Agg>()
        val bizAmount = unwrapBizData(amountRoot)
        val series = bizAmount?.field("series") as? JsonArray
        series?.forEach { el ->
            val o = el.jsonObj() ?: return@forEach
            val model = o.str("model") ?: o.str("model_name") ?: return@forEach
            val buckets = o.field("buckets") as? JsonArray ?: return@forEach
            val a = agg.getOrPut(model) { Agg() }
            for (b in buckets) {
                val bo = b.jsonObj() ?: continue
                val u = bo.field("usage")?.jsonObj() ?: bo
                val hit = u.num("PROMPT_CACHE_HIT_TOKEN", "prompt_cache_hit_tokens", "input_cache_hit_tokens")
                val miss = u.num("PROMPT_CACHE_MISS_TOKEN", "prompt_cache_miss_tokens", "input_cache_miss_tokens")
                val out = u.num("RESPONSE_TOKEN", "output_tokens", "completion_tokens")
                val total = u.num("TOTAL_TOKEN", "total_tokens")
                val t = when {
                    total != null -> total
                    hit != null || miss != null || out != null -> (hit ?: 0L) + (miss ?: 0L) + (out ?: 0L)
                    else -> u.num("totalTokens", "tokens")
                }
                if (t != null) {
                    a.tokens += t
                    a.hasTokens = true
                }
                u.num("REQUEST", "request", "requests")?.let { a.calls += it }
            }
        }
        val names = (agg.keys + costMap.keys)
        return names.map { model ->
            val a = agg[model]
            val cost = costMap[model] ?: BigDecimal.ZERO
            ModelUsage(
                name = model,
                cost = cost.stripTrailingZeros().toPlainString(),
                tokens = if (a?.hasTokens == true) a.tokens else null,
                calls = a?.calls?.takeIf { it > 0L },
            )
        }.sortedWith(compareByDescending<ModelUsage> { it.cost.toBigDecimalOrNull() ?: BigDecimal.ZERO }.thenByDescending { it.tokens ?: 0L })
    }

    private class DayAgg(var tokens: Long? = null, var cost: BigDecimal? = null, var calls: Long? = null)

    private fun amountByDay(amountRoot: JsonElement?, tzOffsetSeconds: Int): Map<String, DayAgg> {
        val biz = unwrapBizData(amountRoot) ?: return emptyMap()
        val series = biz.field("series") as? JsonArray ?: return emptyMap()
        val out = mutableMapOf<String, DayAgg>()
        fun dayOf(rawTime: JsonElement?): String? {
            if (rawTime == null) return null
            val s = (rawTime as? JsonPrimitive)?.content?.trim() ?: return null
            Regex("(\\d{4}-\\d{2}-\\d{2})").find(s)?.let { return it.groupValues[1] }
            val num = s.toLongOrNull() ?: return null
            val ms = if (num > 100_000_000_000L) num else num * 1000L
            return Instant.ofEpochMilli(ms).atOffset(ZoneOffset.ofTotalSeconds(tzOffsetSeconds)).toLocalDate().toString()
        }
        for (el in series) {
            val o = el.jsonObj() ?: continue
            val buckets = o.field("buckets") as? JsonArray ?: continue
            for (b in buckets) {
                val bo = b.jsonObj() ?: continue
                val day = dayOf(bo.field("time") ?: bo.field("date")) ?: continue
                val u = bo.field("usage")?.jsonObj() ?: bo
                val hit = u.num("PROMPT_CACHE_HIT_TOKEN", "prompt_cache_hit_tokens", "input_cache_hit_tokens")
                val miss = u.num("PROMPT_CACHE_MISS_TOKEN", "prompt_cache_miss_tokens", "input_cache_miss_tokens")
                val resp = u.num("RESPONSE_TOKEN", "output_tokens", "completion_tokens")
                val total = u.num("TOTAL_TOKEN", "total_tokens")
                val tokens = when {
                    total != null -> total
                    hit != null || miss != null || resp != null -> (hit ?: 0L) + (miss ?: 0L) + (resp ?: 0L)
                    else -> u.num("totalTokens", "tokens")
                }
                val req = u.num("REQUEST", "request", "requests")
                val rec = out.getOrPut(day) { DayAgg() }
                if (tokens != null) rec.tokens = (rec.tokens ?: 0L) + tokens
                if (req != null) rec.calls = (rec.calls ?: 0L) + req
            }
        }
        return out
    }

    private fun costByDay(costRoot: JsonElement?, tzOffsetSeconds: Int): Map<String, BigDecimal> {
        val biz = unwrapBizData(costRoot) ?: return emptyMap()
        val dataArr = biz.field("data") as? JsonArray
        val blocks = dataArr?.mapNotNull { it.jsonObj() }.orEmpty()
        val chosen = blocks.firstOrNull { it.str("currency").equals("CNY", true) } ?: blocks.firstOrNull()
        val series = (chosen?.field("series") as? JsonArray) ?: (biz.field("series") as? JsonArray) ?: return emptyMap()
        val out = mutableMapOf<String, BigDecimal>()
        for (el in series) {
            val o = el.jsonObj() ?: continue
            val buckets = o.field("buckets") as? JsonArray ?: continue
            for (b in buckets) {
                val bo = b.jsonObj() ?: continue
                val v = bo.field("cost")?.asBigDecimalOrNull() ?: continue
                val raw = bo.field("time") ?: bo.field("date")
                val s = (raw as? JsonPrimitive)?.content?.trim() ?: continue
                val day = Regex("(\\d{4}-\\d{2}-\\d{2})").find(s)?.groupValues?.get(1)
                    ?: s.toLongOrNull()?.let { num ->
                        val ms = if (num > 100_000_000_000L) num else num * 1000L
                        Instant.ofEpochMilli(ms).atOffset(ZoneOffset.ofTotalSeconds(tzOffsetSeconds)).toLocalDate().toString()
                    }
                    ?: continue
                out[day] = (out[day] ?: BigDecimal.ZERO) + v
            }
        }
        return out
    }

    private fun unwrapBizData(root: JsonElement?): JsonObject? {
        var cur = root?.jsonObj() ?: return null
        repeat(4) {
            cur.field("biz_data")?.jsonObj()?.let { bd -> return bd }
            if (cur.field("series") != null || cur.field("data") is JsonArray) return cur
            val next = cur.field("data")?.jsonObj() ?: return null
            cur = next
        }
        return cur.field("biz_data")?.jsonObj() ?: cur
    }

    private fun JsonObject.num(vararg keys: String): Long? {
        for (k in keys) {
            this.field(k)?.asBigDecimalOrNull()?.toLong()?.let { return it }
        }
        return null
    }

    // ---------- 兼容早期扁平数组 / 按日期 map 的解析（保留单测与兜底兼容） ----------

    private data class LegacyDayRecord(val tokens: Long?, val cost: BigDecimal?)

    private fun legacyParseUsageSeries(amountRoot: JsonElement?, costRoot: JsonElement?): List<DailyPoint> {
        val amountMap = extractLegacyDayRecords(amountRoot)
        val costMap = extractLegacyDayRecords(costRoot)
        val days = (amountMap.keys + costMap.keys).toSortedSet()
        return days.map { day ->
            val a = amountMap[day]
            val c = costMap[day]
            val tokens = a?.tokens
            val cost = c?.cost ?: a?.cost ?: BigDecimal.ZERO
            DailyPoint(day = day, cost = cost.toPlainString(), tokens = tokens)
        }
    }

    private fun extractLegacyDayRecords(root: JsonElement?): Map<String, LegacyDayRecord> {
        if (root == null) return emptyMap()
        val out = mutableMapOf<String, LegacyDayRecord>()
        fun merge(day: String, rec: LegacyDayRecord) {
            val prev = out[day]
            out[day] = LegacyDayRecord(prev?.tokens ?: rec.tokens, prev?.cost ?: rec.cost)
        }
        fun dayOf(key: String?, value: JsonElement?): String? {
            val raw = key ?: value?.let { v ->
                v.jsonObj()?.let { o ->
                    (o.field("date") ?: o.field("day") ?: o.field("stat_date") ?: o.field("billing_date")
                        ?: o.field("time") ?: o.field("timestamp"))?.let { (it as? JsonPrimitive)?.content }
                } ?: key
            }
            val s = raw?.trim() ?: return null
            Regex("(\\d{4}-\\d{2}-\\d{2})").find(s)?.let { return it.groupValues[1] }
            s.toLongOrNull()?.let { num ->
                val ms = if (num > 100_000_000_000L) num else num * 1000L
                return Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).toLocalDate().toString()
            }
            return null
        }
        fun tokensOf(o: JsonObject): Long? {
            o.field("total_tokens")?.let { v -> v.asBigDecimalOrNull()?.toLong()?.let { return it } }
            o.field("tokens")?.let { v -> v.asBigDecimalOrNull()?.toLong()?.let { return it } }
            val parts = listOf(
                "input_cache_hit_tokens", "input_cache_miss_tokens", "cache_hit_tokens", "cache_miss_tokens",
                "input_tokens", "output_tokens", "completion_tokens",
            ).mapNotNull { k -> o.field(k)?.asBigDecimalOrNull()?.toLong() }
            return parts.takeIf { it.isNotEmpty() }?.sum()
        }
        fun costOf(o: JsonObject): BigDecimal? {
            for (k in listOf("cost", "total_cost", "amount", "total_amount", "cost_value")) {
                o.field(k)?.asBigDecimalOrNull()?.let { return it }
            }
            return null
        }
        fun walk(el: JsonElement, parentKey: String?) {
            when (el) {
                is JsonArray -> el.forEach { walk(it, null) }
                is JsonObject -> {
                    val d = dayOf(parentKey, el)
                    val tok = tokensOf(el)
                    val cost = costOf(el)
                    if (d != null && (tok != null || cost != null)) merge(d, LegacyDayRecord(tok, cost))
                    for ((k, v) in el) {
                        val kd = dayOf(k, null)
                        if (kd != null && v is JsonObject) merge(kd, LegacyDayRecord(tokensOf(v), costOf(v)))
                        else if (v is JsonObject || v is JsonArray) walk(v, k)
                    }
                }
                else -> Unit
            }
        }
        walk(root, null)
        return out
    }
}

private fun BigDecimal.money(): String = setScale(2, java.math.RoundingMode.HALF_UP).toPlainString()
