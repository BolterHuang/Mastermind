package com.mastermind.dashboard.data.remote.provider

import com.mastermind.dashboard.data.model.ActionResult
import com.mastermind.dashboard.data.model.DailyPoint
import com.mastermind.dashboard.data.model.ExpiryInfo
import com.mastermind.dashboard.data.model.HeaderPair
import com.mastermind.dashboard.data.model.MetricItem
import com.mastermind.dashboard.data.model.MetricTone
import com.mastermind.dashboard.data.model.MetricValue
import com.mastermind.dashboard.data.model.ModelUsage
import com.mastermind.dashboard.data.model.ProviderKind
import com.mastermind.dashboard.data.model.QuotaAccount
import com.mastermind.dashboard.data.model.QuotaBar
import com.mastermind.dashboard.data.model.QuotaSnapshot
import com.mastermind.dashboard.data.model.RefreshOutcome
import com.mastermind.dashboard.data.model.SnapshotStatus
import com.mastermind.dashboard.data.model.StoredCredentials
import com.mastermind.dashboard.data.model.UsageSummary
import com.mastermind.dashboard.data.remote.money
import com.mastermind.dashboard.data.remote.HttpClient
import com.mastermind.dashboard.data.remote.asBigDecimalOrNull
import com.mastermind.dashboard.data.remote.asLongOrNull
import com.mastermind.dashboard.data.remote.field
import com.mastermind.dashboard.data.remote.findKey
import com.mastermind.dashboard.data.remote.jsonObj
import com.mastermind.dashboard.data.remote.parseJsonOrNull
import com.mastermind.dashboard.data.remote.parseTimeString
import com.mastermind.dashboard.data.remote.str
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import java.time.ZoneOffset

class MimoAdapter : ProviderAdapter {
    override val kind = ProviderKind.MIMO

    override fun validate(account: QuotaAccount, creds: StoredCredentials): String? {
        if (creds.apiKey.isBlank() && creds.planApiKey.isBlank()) {
            return "请至少填写 MiMo 按量 API Key（sk-…）或 Token Plan 专属 Key（tp-…）"
        }
        return null
    }

    override suspend fun refresh(account: QuotaAccount, creds: StoredCredentials): RefreshOutcome {
        val now = System.currentTimeMillis()
        val notes = mutableListOf<String>()
        var partial = false
        var hadSuccess = false
        var wallet: MimoWallet? = null
        var tokenPlan: MimoTokenPlan? = null
        var usageDaily: MimoUsageDaily? = null
        var billingDaily: MimoBillingDaily? = null
        var authFailed = false
        var lastError: String? = null

        if (creds.apiKey.isNotBlank()) {
            try {
                val resp = HttpClient.get(
                    "https://api.xiaomimimo.com/v1/platform/balance",
                    listOf(HeaderPair("Authorization", "Bearer ${creds.apiKey.trim()}")),
                )
                if (resp.code == 401 || resp.code == 403) {
                    authFailed = true
                    lastError = com.mastermind.dashboard.data.remote.extractErrorMessage(resp.body) ?: "API Key 无效"
                    notes += "按量余额授权失败：$lastError"
                } else if (!resp.isSuccessful) {
                    partial = true
                    notes += "按量余额查询失败（HTTP ${resp.code}）"
                } else {
                    val root = resp.body.parseJsonOrNull()
                    wallet = MimoParser.parseWallet(root)
                    if (wallet == null) {
                        partial = true
                        notes += "按量余额字段解析失败"
                    } else hadSuccess = true
                }
            } catch (e: Exception) {
                partial = true
                notes += "按量余额网络错误：${e.friendlyMessage()}"
            }

            if (wallet != null) {
                val today = LocalDate.now(ZoneOffset.UTC)
                val start = today.minusDays(29).toString()
                val end = today.toString()
                try {
                    val resp = HttpClient.get(
                        "https://api.xiaomimimo.com/v1/platform/usage/daily?start_date=$start&end_date=$end",
                        listOf(HeaderPair("Authorization", "Bearer ${creds.apiKey.trim()}")),
                    )
                    if (resp.isSuccessful) {
                        usageDaily = MimoParser.parseUsageDaily(resp.body.parseJsonOrNull())
                    } else if (resp.code == 401 || resp.code == 403) {
                        notes += "日用量查询未授权"
                    } else {
                        notes += "日用量查询失败（HTTP ${resp.code}）"
                    }
                } catch (e: Exception) {
                    notes += "日用量网络错误：${e.friendlyMessage()}"
                }
                try {
                    val resp = HttpClient.get(
                        "https://api.xiaomimimo.com/v1/platform/billing/daily?start_date=$start&end_date=$end",
                        listOf(HeaderPair("Authorization", "Bearer ${creds.apiKey.trim()}")),
                    )
                    if (resp.isSuccessful) {
                        billingDaily = MimoParser.parseBillingDaily(resp.body.parseJsonOrNull())
                    } else if (resp.code != 401 && resp.code != 403) {
                        notes += "日账单查询失败（HTTP ${resp.code}）"
                    }
                } catch (e: Exception) {
                    notes += "日账单网络错误：${e.friendlyMessage()}"
                }
            }
        }

        if (creds.planApiKey.isNotBlank()) {
            try {
                val base = account.config.tokenPlanBaseUrl.ifBlank { "https://token-plan-cn.xiaomimimo.com" }.trimEnd('/')
                val resp = HttpClient.get(
                    "$base/v1/platform/token_plan",
                    listOf(HeaderPair("Authorization", "Bearer ${creds.planApiKey.trim()}")),
                )
                if (resp.code == 401 || resp.code == 403) {
                    authFailed = authFailed || wallet == null
                    lastError = com.mastermind.dashboard.data.remote.extractErrorMessage(resp.body) ?: "套餐 Key 无效"
                    notes += "Token Plan 授权失败：$lastError"
                } else if (!resp.isSuccessful) {
                    partial = true
                    notes += "Token Plan 查询失败（HTTP ${resp.code}）"
                } else {
                    tokenPlan = MimoParser.parseTokenPlan(resp.body.parseJsonOrNull())
                    if (tokenPlan == null) {
                        partial = true
                        notes += "Token Plan 字段解析失败"
                    } else hadSuccess = true
                }
            } catch (e: Exception) {
                partial = true
                notes += "Token Plan 网络错误：${e.friendlyMessage()}"
            }
        }

        if (!hadSuccess && (wallet == null && tokenPlan == null)) {
            val status = if (authFailed) SnapshotStatus.AUTH_EXPIRED else SnapshotStatus.NETWORK_ERROR
            return RefreshOutcome(
                SnapshotSupport.error(
                    account, status,
                    notes.firstOrNull() ?: lastError ?: "MiMo 查询失败",
                ),
            )
        }

        val snapshot = MimoParser.buildSnapshot(
            account = account,
            wallet = wallet,
            tokenPlan = tokenPlan,
            usageDaily = usageDaily,
            billingDaily = billingDaily,
            status = if (partial || notes.isNotEmpty()) SnapshotStatus.PARTIAL else SnapshotStatus.OK,
            staleNote = notes.takeIf { it.isNotEmpty() }?.joinToString("；"),
            lastSuccessAt = now,
            now = now,
        )
        return RefreshOutcome(snapshot)
    }

    override suspend fun runAction(account: QuotaAccount, creds: StoredCredentials, action: com.mastermind.dashboard.data.model.QuickActionId): ActionResult =
        ActionResult(false, "MiMo 暂不支持该操作")
}

data class MimoWallet(
    val currency: String,
    val cash: BigDecimal,
    val gift: BigDecimal,
    val frozen: BigDecimal,
    val creditLimit: BigDecimal,
    val creditAvailable: BigDecimal,
    val totalAvailable: BigDecimal,
    val isAvailable: Boolean,
)

data class MimoTokenPlan(
    val planCode: String,
    val startAt: Long?,
    val endAt: Long?,
    val totalCredits: BigDecimal?,
    val usedCredits: BigDecimal?,
    val remainingCredits: BigDecimal?,
)

data class MimoUsageDaily(
    val dailyTokens: Map<String, Long>,
    val dailyCost: Map<String, BigDecimal>,
    val models: List<ModelUsage>,
)

data class MimoBillingDaily(
    val original: Map<String, BigDecimal>,
    val discount: Map<String, BigDecimal>,
    val gift: Map<String, BigDecimal>,
    val paid: Map<String, BigDecimal>,
)

object MimoParser {

    fun parseWallet(root: JsonElement?): MimoWallet? {
        if (root == null) return null
        val infos = root.findKey("balance_infos") as? JsonArray
        val info = infos?.firstOrNull()?.jsonObj() ?: root.findKey("cash_balance", "total_available")?.jsonObj() ?: root.jsonObj() ?: return null
        fun dec(vararg keys: String): BigDecimal? {
            for (k in keys) info.field(k)?.asBigDecimalOrNull()?.let { return it }
            return null
        }
        val cash = dec("cash_balance", "cash") ?: BigDecimal.ZERO
        val gift = dec("gift_balance", "gift") ?: BigDecimal.ZERO
        val frozen = dec("frozen_balance", "frozen") ?: BigDecimal.ZERO
        val creditLimit = dec("credit_limit") ?: BigDecimal.ZERO
        val creditAvail = dec("credit_available") ?: BigDecimal.ZERO
        val total = dec("total_available") ?: (cash + gift)
        val available = root.findKey("is_available")?.let { it.toString().toBooleanStrictOrNull() }
            ?: info.field("is_available")?.toString()?.toBooleanStrictOrNull()
            ?: ((total - frozen) > BigDecimal.ZERO)
        return MimoWallet(
            currency = info.str("currency") ?: "CNY",
            cash = cash, gift = gift, frozen = frozen,
            creditLimit = creditLimit, creditAvailable = creditAvail,
            totalAvailable = total, isAvailable = available,
        )
    }

    fun parseTokenPlan(root: JsonElement?): MimoTokenPlan? {
        if (root == null) return null
        val rootObj = root.jsonObj() ?: return null
        val data = rootObj.field("data")?.jsonObj() ?: rootObj
        val planEl = root.findKey("plan_code", "total_credits") ?: return null
        val obj = planEl.jsonObj() ?: data
        val quota = obj.field("quota")?.jsonObj() ?: data.field("quota")?.jsonObj() ?: obj
        val period = obj.field("period")?.jsonObj() ?: data.field("period")?.jsonObj()
        val startRaw = period?.field("start_at")?.toString()?.trim('"')
            ?: obj.field("start_at")?.let { it.toString().trim('"') }
        val endRaw = period?.field("end_at")?.toString()?.trim('"')
            ?: obj.field("end_at")?.let { it.toString().trim('"') }
        return MimoTokenPlan(
            planCode = (obj.str("plan_code") ?: data.str("plan_code"))?.takeIf { it.isNotBlank() } ?: "Token Plan",
            startAt = startRaw?.let { parseTimeString(it, assumeUtc = true) },
            endAt = endRaw?.let { parseTimeString(it, assumeUtc = true) },
            totalCredits = quota.field("total_credits")?.asBigDecimalOrNull(),
            usedCredits = quota.field("used_credits")?.asBigDecimalOrNull(),
            remainingCredits = quota.field("remaining_credits")?.asBigDecimalOrNull(),
        )
    }

    fun parseUsageDaily(root: JsonElement?): MimoUsageDaily {
        val tokens = mutableMapOf<String, Long>()
        val cost = mutableMapOf<String, BigDecimal>()
        val models = mutableMapOf<String, ModelUsage>()
        if (root == null) return MimoUsageDaily(emptyMap(), emptyMap(), emptyList())
        fun walk(el: JsonElement, inheritedDay: String?) {
            when (el) {
                is JsonArray -> el.forEach { walk(it, inheritedDay) }
                is JsonObject -> {
                    val ownDay = normalizeDay(el.field("date")?.toString()?.trim('"')
                        ?: el.field("day")?.let { it.toString().trim('"') }
                        ?: el.field("usage_date")?.let { it.toString().trim('"') }) ?: inheritedDay
                    val hasMetric = el.field("consumed_amount") != null || el.field("input_cache_hit_tokens") != null ||
                        el.field("total_tokens") != null || el.field("output_tokens") != null
                    if (hasMetric && ownDay != null) {
                        val rowName = (el.field("name") ?: el.field("model") ?: el.field("model_name"))?.let { it.toString().trim('"') }
                        val consumed = el.field("consumed_amount")?.asBigDecimalOrNull()
                        val rowTokens = listOf("total_tokens").firstNotNullOfOrNull { k ->
                            el.field(k)?.asBigDecimalOrNull()?.toLong()
                        } ?: listOf(
                            "input_cache_hit_tokens", "input_cache_miss_tokens", "output_tokens",
                        ).sumOf { k -> el.field(k)?.asBigDecimalOrNull()?.toLong() ?: 0L }.takeIf { it > 0 }
                        if (consumed != null) cost[ownDay] = (cost[ownDay] ?: BigDecimal.ZERO) + consumed
                        if (rowTokens != null) {
                            tokens[ownDay] = (tokens[ownDay] ?: 0L) + rowTokens
                            if (!rowName.isNullOrBlank()) {
                                val prev = models[rowName]
                                models[rowName] = ModelUsage(
                                    name = rowName,
                                    cost = ((prev?.cost?.toBigDecimalOrNull() ?: BigDecimal.ZERO) + (consumed ?: BigDecimal.ZERO)).toPlainString(),
                                    tokens = (prev?.tokens ?: 0L) + rowTokens,
                                    calls = prev?.calls,
                                )
                            }
                        }
                    }
                    for ((k, v) in el) if (v is JsonObject || v is JsonArray) {
                        // 兼容「日期为 key 的 map」：2026-12-23 -> [...]
                        val childDay = normalizeDay(k) ?: ownDay
                        walk(v, childDay)
                    }
                }
                else -> Unit
            }
        }
        walk(root, null)
        return MimoUsageDaily(
            dailyTokens = tokens,
            dailyCost = cost,
            models = models.values.sortedByDescending { it.cost.toBigDecimalOrNull() ?: BigDecimal.ZERO },
        )
    }

    fun parseBillingDaily(root: JsonElement?): MimoBillingDaily {
        val original = mutableMapOf<String, BigDecimal>()
        val discount = mutableMapOf<String, BigDecimal>()
        val gift = mutableMapOf<String, BigDecimal>()
        val paid = mutableMapOf<String, BigDecimal>()
        if (root == null) return MimoBillingDaily(emptyMap(), emptyMap(), emptyMap(), emptyMap())
        fun add(map: MutableMap<String, BigDecimal>, day: String, v: BigDecimal?) {
            if (v == null) return
            map[day] = (map[day] ?: BigDecimal.ZERO) + v
        }
        fun walk(el: JsonElement, inheritedDay: String?) {
            when (el) {
                is JsonArray -> el.forEach { walk(it, inheritedDay) }
                is JsonObject -> {
                    val ownDay = normalizeDay(
                        el.field("date")?.let { it.toString().trim('"') }
                            ?: el.field("day")?.let { it.toString().trim('"') }
                            ?: el.field("billing_date")?.let { it.toString().trim('"') }
                    ) ?: inheritedDay
                    val hasBill = el.field("final_paid_amount") != null || el.field("original_amount") != null
                    if (hasBill && ownDay != null) {
                        add(original, ownDay, el.field("original_amount")?.asBigDecimalOrNull())
                        add(discount, ownDay, el.field("discount_amount")?.asBigDecimalOrNull())
                        add(gift, ownDay, el.field("gift_amount")?.asBigDecimalOrNull())
                        add(paid, ownDay, el.field("final_paid_amount")?.asBigDecimalOrNull())
                    }
                    for ((k, v) in el) if (v is JsonObject || v is JsonArray) {
                        val childDay = normalizeDay(k) ?: ownDay
                        walk(v, childDay)
                    }
                }
                else -> Unit
            }
        }
        walk(root, null)
        return MimoBillingDaily(original, discount, gift, paid)
    }

    private fun normalizeDay(raw: String?): String? {
        val s = raw?.trim() ?: return null
        Regex("(\\d{4}-\\d{2}-\\d{2})").find(s)?.let { return it.groupValues[1] }
        s.toLongOrNull()?.let { num ->
            val ms = if (num > 100_000_000_000L) num else num * 1000L
            return java.time.Instant.ofEpochMilli(ms).atZone(ZoneOffset.UTC).toLocalDate().toString()
        }
        return null
    }

    fun buildSnapshot(
        account: QuotaAccount,
        wallet: MimoWallet?,
        tokenPlan: MimoTokenPlan?,
        usageDaily: MimoUsageDaily?,
        billingDaily: MimoBillingDaily?,
        status: SnapshotStatus,
        staleNote: String?,
        lastSuccessAt: Long,
        now: Long = System.currentTimeMillis(),
    ): QuotaSnapshot {
        val breakdown = mutableListOf<MetricItem>()
        val bars = mutableListOf<QuotaBar>()
        var primary: MetricValue? = null
        var subtitle: String? = null
        var nearestExpiry: ExpiryInfo? = null

        if (wallet != null) {
            val unit = if (wallet.currency.equals("USD", true)) "$" else "¥"
            val cashAndGift = wallet.cash + wallet.gift
            primary = MetricValue(wallet.totalAvailable.toPlainString(), unit, "总可用（含授信）")
            breakdown += MetricItem("现金 + 赠金", "$unit${cashAndGift.money()}", MetricTone.GOOD)
            breakdown += MetricItem("现金", "$unit${wallet.cash.money()}")
            breakdown += MetricItem("赠金", "$unit${wallet.gift.money()}", MetricTone.GOOD)
            if (wallet.frozen > BigDecimal.ZERO) {
                breakdown += MetricItem("冻结", "$unit${wallet.frozen.money()}", MetricTone.WARN)
            }
            if (wallet.creditLimit > BigDecimal.ZERO || wallet.creditAvailable > BigDecimal.ZERO) {
                breakdown += MetricItem(
                    "可用授信（非现金）",
                    "$unit${wallet.creditAvailable.money()} / ${wallet.creditLimit.money()}",
                    MetricTone.WARN,
                )
            }
            if (!wallet.isAvailable) {
                breakdown += MetricItem("账户状态", "余额不足 / 不可用", MetricTone.DANGER)
            }
            subtitle = "小米 MiMo 按量钱包"
        }

        if (tokenPlan != null) {
            subtitle = if (wallet != null) "Token Plan · ${tokenPlan.planCode}" else "Token Plan · ${tokenPlan.planCode}"
            val total = tokenPlan.totalCredits
            val used = tokenPlan.usedCredits
            val remaining = tokenPlan.remainingCredits ?: if (total != null && used != null) total - used else null
            if (wallet == null) {
                primary = MetricValue(remaining?.stripTrailingZeros()?.toPlainString(), "Credits", "套餐剩余 Credits")
            }
            if (remaining != null) {
                breakdown += MetricItem("套餐剩余 Credits", "${remaining.money(2)} Credits", MetricTone.GOOD)
            }
            if (total != null && total > BigDecimal.ZERO) {
                val u = used ?: (total - (remaining ?: BigDecimal.ZERO)).coerceAtLeast(BigDecimal.ZERO)
                val fraction = (u.divide(total, 4, RoundingMode.HALF_UP).toFloat()).coerceIn(0f, 1f)
                val remainPct = ((1f - fraction) * 100).toInt()
                bars += QuotaBar(
                    label = "Token Plan 套餐余量",
                    progress = fraction,
                    text = "剩余 $remainPct% · ${remaining?.money(2) ?: "-"} / ${total.money(2)} Credits",
                    caption = tokenPlan.endAt?.let { "套餐周期至 ${formatDateShort(it)}" },
                    tone = when {
                        fraction >= 0.95f -> MetricTone.DANGER
                        fraction >= 0.8f -> MetricTone.WARN
                        else -> MetricTone.NORMAL
                    },
                )
            }
            tokenPlan.endAt?.let { end ->
                nearestExpiry = ExpiryInfo(
                    label = "Token Plan 到期",
                    timestampMs = end,
                    daysLeft = ((end - now) / 86_400_000.0).let { if (it >= 0) Math.ceil(it).toInt() else Math.floor(it).toInt() },
                )
            }
        }

        // 合并账单与用量
        val usage = usageDaily
        val billing = billingDaily
        val allDays = ((usage?.dailyTokens?.keys ?: emptySet()) + (billing?.paid?.keys ?: emptySet())).toSortedSet()
        val daily = allDays.map { day ->
            DailyPoint(
                day = day,
                cost = (billing?.paid?.get(day) ?: usage?.dailyCost?.get(day) ?: BigDecimal.ZERO).toPlainString(),
                original = billing?.original?.get(day)?.toPlainString(),
                gift = billing?.gift?.get(day)?.toPlainString(),
                tokens = usage?.dailyTokens?.get(day),
            )
        }
        val today = LocalDate.now().toString()
        val todayBilling = billing?.paid?.get(today)
        val todayUsage = usage?.dailyCost?.get(today)
        val todayCost = todayBilling ?: todayUsage
        val monthCost = billing?.paid?.values?.fold(BigDecimal.ZERO) { a, b -> a + b }
            ?: usage?.dailyCost?.values?.fold(BigDecimal.ZERO) { a, b -> a + b }
        val monthTokens = usage?.dailyTokens?.values?.sum()
        val usageSummary = if (todayCost != null || monthTokens != null) UsageSummary(
            todayCost = todayCost?.let { MetricValue(it.toPlainString(), "¥", "今日实付") },
            monthCost = monthCost?.let { MetricValue(it.toPlainString(), "¥", "近 30 天实付") },
            todayTokens = usage?.dailyTokens?.get(today),
            monthTokens = monthTokens,
            note = if (billing != null) "实付 = 原价 - 折扣 - 赠金抵扣（UTC 自然日）" else "折后消费金额（UTC 自然日）",
        ) else null

        return QuotaSnapshot(
            accountId = account.id,
            title = account.label.ifBlank { "小米 MiMo" },
            subtitle = subtitle ?: "小米 MiMo",
            primary = primary,
            breakdown = breakdown,
            bars = bars,
            nearestExpiry = nearestExpiry,
            usage = usageSummary,
            status = status,
            staleNote = staleNote,
            fetchedAt = now,
            lastSuccessAt = lastSuccessAt,
            daily = daily,
            modelUsage = usage?.models.orEmpty(),
            detailNote = "数据来自 MiMo 官方财务 OpenAPI",
        )
    }

    private fun formatDateShort(ms: Long): String =
        java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.getDefault()).format(java.util.Date(ms))
}
