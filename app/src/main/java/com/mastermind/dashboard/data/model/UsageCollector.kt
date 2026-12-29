package com.mastermind.dashboard.data.model

import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** 单个账号的近期（按已加载数据，通常近 30 天）消耗与最近使用记录。 */
data class AccountSpendSummary(
    val accountId: String,
    val title: String,
    val kind: ProviderKind,
    /** 货币符号 -> 消耗金额（如 ¥ / $） */
    val money: Map<String, BigDecimal>,
    /** 积分消耗合计 */
    val credits: BigDecimal,
    val hasSpendData: Boolean,
    val lastUsedAt: Long? = null,
    val lastUsedLabel: String? = null,
    val lastUsedDetail: String? = null,
    val lastUsedAmount: String? = null,
    val lastUsedApprox: Boolean = false,
) {
    val hasSpend: Boolean
        get() = money.values.any { it > BigDecimal.ZERO } || credits > BigDecimal.ZERO
}

data class ModelUsageAggregate(
    val name: String,
    val calls: Long,
    val tokens: Long,
    val accountTitles: Set<String>,
)

/** 明细页顶部「合集」：跨账号汇总最近使用、近期消耗与最爱模型。 */
data class UsageCollection(
    val recent: AccountSpendSummary?,
    /** 有消耗数据或最近使用记录的账号，按最近使用时间倒序 */
    val accountSpends: List<AccountSpendSummary>,
    val totalMoney: Map<String, BigDecimal>,
    val totalCredits: BigDecimal,
    val favoriteModel: ModelUsageAggregate?,
    val topModels: List<ModelUsageAggregate>,
    val hasSpendData: Boolean,
)

object UsageCollector {
    private val GENERIC_MODEL_TITLES = setOf(
        "模型调用消耗", "积分消耗", "积分回补", "其他消耗", "其他", "未知", "其他模型", "unknown", "other",
    )

    private val EXACT_TIME_FMT = DateTimeFormatter.ofPattern("MM-dd HH:mm", Locale.getDefault())

    fun collect(
        accounts: List<QuotaAccount>,
        snapshots: Map<String, QuotaSnapshot>,
        now: Long = System.currentTimeMillis(),
        zone: ZoneId = ZoneId.systemDefault(),
    ): UsageCollection {
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val spends = mutableListOf<AccountSpendSummary>()
        val modelAgg = linkedMapOf<String, MutableModelAgg>()

        for (account in accounts) {
            val snapshot = snapshots[account.id] ?: continue
            val title = account.label.ifBlank { account.kind.displayName }
            val money = linkedMapOf<String, BigDecimal>()
            var credits = BigDecimal.ZERO
            var hasSpendData = false

            val expenses = snapshot.ledger.filter { !it.isIncome }
            if (expenses.isNotEmpty()) {
                for (entry in expenses) {
                    val amount = entry.amount.toBigDecimalOrNull()?.abs() ?: continue
                    if (amount <= BigDecimal.ZERO) continue
                    val unit = entry.unit.ifBlank { snapshot.primary?.unit.orEmpty() }.trim()
                    if (isCreditUnit(unit)) {
                        credits += amount
                    } else {
                        val symbol = unit.ifBlank { "¥" }
                        money[symbol] = (money[symbol] ?: BigDecimal.ZERO) + amount
                    }
                    hasSpendData = true
                }
            } else if (snapshot.daily.isNotEmpty()) {
                val unit = snapshot.usage?.monthCost?.unit?.takeIf { it.isNotBlank() }
                    ?: snapshot.primary?.unit?.trim().takeUnless { it.isNullOrBlank() } ?: "¥"
                val sum = snapshot.daily
                    .mapNotNull { it.cost.toBigDecimalOrNull() }
                    .filter { it > BigDecimal.ZERO }
                    .fold(BigDecimal.ZERO, BigDecimal::add)
                if (sum > BigDecimal.ZERO) {
                    if (isCreditUnit(unit)) {
                        credits += sum
                    } else {
                        money[unit] = (money[unit] ?: BigDecimal.ZERO) + sum
                    }
                    hasSpendData = true
                }
            }

            // 最近一次使用：优先逐笔流水（WorkBuddy / Trae 有精确时间），无流水账号回退按日用量
            var lastAt: Long? = null
            var lastLabel: String? = null
            var lastDetail: String? = null
            var lastAmount: String? = null
            var lastApprox = false

            val exactLatest = expenses
                .filter { it.timestampMs != null }
                .maxByOrNull { it.timestampMs!! }
            if (exactLatest != null && exactLatest.timestampMs != null) {
                val ts = exactLatest.timestampMs
                lastAt = ts
                lastLabel = formatExactLabel(ts, today, zone)
                lastDetail = exactLatest.title.takeIf { it.isNotBlank() }
                val amt = exactLatest.amount.toBigDecimalOrNull()?.abs()
                val unit = exactLatest.unit.ifBlank { snapshot.primary?.unit.orEmpty() }.trim()
                if (amt != null && amt > BigDecimal.ZERO) lastAmount = formatAmountWithUnit(amt, unit)
            } else if (snapshot.ledger.isEmpty() && snapshot.daily.isNotEmpty()) {
                val latestDaily = snapshot.daily
                    .filter { p ->
                        (p.cost.toBigDecimalOrNull() ?: BigDecimal.ZERO) > BigDecimal.ZERO ||
                            (p.tokens ?: 0L) > 0L || (p.calls ?: 0L) > 0L
                    }
                    .maxByOrNull { it.day }
                if (latestDaily != null) {
                    val date = runCatching { LocalDate.parse(latestDaily.day) }.getOrNull()
                    if (date != null) {
                        val isToday = date == today
                        // 按日统计没有具体时刻：锚定到当天 00:00，这样同一天若另有精确流水（WorkBuddy/Trae）
                        // 会优先显示精确到分钟的那条；只用来跨天比较谁更近，不受刷新时间影响。
                        lastAt = date.atStartOfDay(zone).toInstant().toEpochMilli()
                        lastLabel = if (isToday) "今天（按日统计）" else "${date.format(DateTimeFormatter.ofPattern("MM-dd"))}（按日统计）"
                        lastApprox = true
                        val unit = snapshot.usage?.monthCost?.unit?.takeIf { it.isNotBlank() }
                            ?: snapshot.primary?.unit?.trim().takeUnless { it.isNullOrBlank() } ?: "¥"
                        val cost = latestDaily.cost.toBigDecimalOrNull()
                        if (cost != null && cost > BigDecimal.ZERO) {
                            lastAmount = formatAmountWithUnit(cost, unit)
                        }
                        val extra = buildList {
                            latestDaily.calls?.takeIf { it > 0 }?.let { add("$it 次调用") }
                            latestDaily.tokens?.takeIf { it > 0 }?.let { add("${formatTokensCount(it)} Tokens") }
                        }
                        lastDetail = extra.joinToString(" · ").takeIf { it.isNotBlank() }
                    }
                }
            }

            spends += AccountSpendSummary(
                accountId = account.id,
                title = title,
                kind = account.kind,
                money = money,
                credits = credits,
                hasSpendData = hasSpendData,
                lastUsedAt = lastAt,
                lastUsedLabel = lastLabel,
                lastUsedDetail = lastDetail,
                lastUsedAmount = lastAmount,
                lastUsedApprox = lastApprox,
            )

            // 模型汇总：优先结构化 modelUsage（DeepSeek / MiMo / Trae / Sub2API），
            // Trae 的 modelUsage 已从流水聚合；WorkBuddy 没有 modelUsage，从流水标题里的模型名补算。
            val modelUsage = snapshot.modelUsage
            val acctModels = linkedMapOf<String, Triple<String, Long, Long>>() // key -> (displayName, calls, tokens)
            fun addModel(rawName: String, calls: Long, tokens: Long) {
                val display = rawName.trim()
                if (display.isEmpty()) return
                if (display.lowercase(Locale.ROOT) in GENERIC_MODEL_TITLES) return
                val key = display.lowercase(Locale.ROOT)
                val prev = acctModels[key]
                acctModels[key] = if (prev == null) {
                    Triple(display, calls, tokens)
                } else {
                    Triple(prev.first, prev.second + calls, prev.third + tokens)
                }
            }
            if (modelUsage.isNotEmpty()) {
                for (m in modelUsage) {
                    addModel(m.name, m.calls ?: 0L, m.tokens ?: 0L)
                }
            } else if (snapshot.ledger.isNotEmpty()) {
                for (entry in expenses) {
                    val raw = entry.title.trim()
                    val name = when {
                        raw.startsWith("积分消耗 · ") -> raw.removePrefix("积分消耗 · ").trim()
                        raw.startsWith("模型消耗 · ") -> raw.removePrefix("模型消耗 · ").trim()
                        else -> raw
                    }
                    if (name.isBlank() || name in GENERIC_MODEL_TITLES) continue
                    // WorkBuddy 流水每条对应一次模型请求，没有 tokens 字段则记为 0
                    addModel(name, 1L, 0L)
                }
            }
            for ((key, value) in acctModels) {
                val agg = modelAgg.getOrPut(key) { MutableModelAgg(value.first) }
                agg.calls += value.second
                agg.tokens += value.third
                agg.accountTitles += title
            }
        }

        val totalMoney = linkedMapOf<String, BigDecimal>()
        var totalCredits = BigDecimal.ZERO
        var anySpend = false
        for (s in spends) {
            if (s.hasSpendData) anySpend = true
            for ((unit, amount) in s.money) {
                totalMoney[unit] = (totalMoney[unit] ?: BigDecimal.ZERO) + amount
            }
            totalCredits += s.credits
        }

        val orderedSpends = spends.sortedWith(
            compareByDescending<AccountSpendSummary> { it.lastUsedAt ?: Long.MIN_VALUE }
                .thenByDescending { it.credits }
                .thenBy { it.title },
        )
        val recent = orderedSpends.firstOrNull { it.lastUsedAt != null }

        val topModels = modelAgg.values.map { m ->
            ModelUsageAggregate(
                name = m.displayName,
                calls = m.calls,
                tokens = m.tokens,
                accountTitles = m.accountTitles.toSet(),
            )
        }.sortedWith(
            compareByDescending<ModelUsageAggregate> { it.calls }
                .thenByDescending { it.tokens }
                .thenBy { it.name },
        )
        val favoriteModel = topModels.firstOrNull()

        return UsageCollection(
            recent = recent,
            accountSpends = orderedSpends.filter { it.hasSpendData || it.lastUsedAt != null },
            totalMoney = totalMoney,
            totalCredits = totalCredits,
            favoriteModel = favoriteModel,
            topModels = topModels,
            hasSpendData = anySpend,
        )
    }

    private class MutableModelAgg(val displayName: String) {
        var calls: Long = 0L
        var tokens: Long = 0L
        val accountTitles = linkedSetOf<String>()
    }

    private fun isCreditUnit(unit: String): Boolean {
        val u = unit.trim()
        return u.contains("积分") || u.contains("credit", ignoreCase = true) || u == "Credits"
    }

    private fun formatExactLabel(ts: Long, today: LocalDate, zone: ZoneId): String {
        val date = Instant.ofEpochMilli(ts).atZone(zone).toLocalDate()
        return if (date == today) {
            "今天 " + Instant.ofEpochMilli(ts).atZone(zone).format(DateTimeFormatter.ofPattern("HH:mm"))
        } else {
            Instant.ofEpochMilli(ts).atZone(zone).format(EXACT_TIME_FMT)
        }
    }

    private fun formatAmountWithUnit(amount: BigDecimal, unit: String): String {
        val cleanUnit = unit.trim()
        return if (isCreditUnit(cleanUnit)) {
            val text = amount.setScale(2, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
            "$text ${cleanUnit.ifBlank { "积分" }}"
        } else {
            val symbol = cleanUnit.ifBlank { "¥" }
            "$symbol${amount.setScale(2, RoundingMode.HALF_UP).toPlainString()}"
        }
    }

    private fun formatTokensCount(tokens: Long): String =
        java.text.NumberFormat.getIntegerInstance(Locale.getDefault()).format(tokens)
}
