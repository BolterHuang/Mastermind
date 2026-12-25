package com.mastermind.dashboard

import com.mastermind.dashboard.data.model.AccountConfig
import com.mastermind.dashboard.data.model.ProviderKind
import com.mastermind.dashboard.data.model.QuotaAccount
import com.mastermind.dashboard.data.model.SnapshotStatus
import com.mastermind.dashboard.data.model.StoredCredentials
import com.mastermind.dashboard.data.remote.HttpClient
import com.mastermind.dashboard.data.remote.byPath
import com.mastermind.dashboard.data.remote.collectNumericPaths
import com.mastermind.dashboard.data.remote.parseJsonObjectOrNull
import com.mastermind.dashboard.data.remote.parseTimeString
import com.mastermind.dashboard.data.remote.provider.CustomRelayAdapter
import com.mastermind.dashboard.data.remote.provider.CustomRelayParser
import com.mastermind.dashboard.data.remote.provider.DeepSeekParser
import com.mastermind.dashboard.data.remote.provider.MimoParser
import com.mastermind.dashboard.data.remote.provider.NewApiParser
import com.mastermind.dashboard.data.remote.provider.QoderParser
import com.mastermind.dashboard.data.remote.provider.Sub2ApiParser
import com.mastermind.dashboard.data.remote.provider.TraeParser
import com.mastermind.dashboard.data.remote.provider.WorkBuddyParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal
import java.time.Instant

class ParserUnitTest {

    private fun account(kind: ProviderKind, cfg: AccountConfig = AccountConfig()) =
        QuotaAccount(id = "acc-1", kind = kind, label = "测试账号", config = cfg)

    // ---------- DeepSeek ----------

    @Test
    fun deepSeekBalance_precisionAndBreakdown() {
        val json = """
            {"is_available":true,"balance_infos":[
              {"currency":"CNY","total_balance":"125.6000","granted_balance":"5.60","topped_up_balance":"120.00"}
            ]}
        """.trimIndent().parseJsonObjectOrNull()!!
        val b = DeepSeekParser.parseBalance(json)!!
        assertEquals("CNY", b.currency)
        assertEquals(0, b.total.compareTo(BigDecimal("125.6000")))
        assertEquals(0, b.granted.compareTo(BigDecimal("5.60")))
        val snap = DeepSeekParser.buildSnapshot(
            account = account(ProviderKind.DEEPSEEK),
            balance = b, daily = emptyList(), usage = null,
            status = SnapshotStatus.OK, staleNote = null, lastSuccessAt = 1000L, now = 1000L,
        )
        assertEquals("¥", snap.primary!!.unit)
        assertEquals("125.6000", snap.primary!!.amount)
        assertTrue(snap.breakdown.any { it.label == "充值余额" && it.value == "¥120.00" })
        assertTrue(snap.breakdown.any { it.label == "赠金余额" && it.value == "¥5.60" })
    }

    @Test
    fun deepSeekUsageSeries_toleratesArrayAndTokens() {
        val amount = """
            {"data":[{"date":"2026-12-23","input_cache_hit_tokens":100,"input_cache_miss_tokens":200,"output_tokens":50,"total_tokens":350}]}
        """.trimIndent().parseJsonObjectOrNull()
        val cost = """
            {"data":[{"date":"2026-12-23","cost":"0.1234"}]}
        """.trimIndent().parseJsonObjectOrNull()
        val daily = DeepSeekParser.parseUsageSeries(amount, cost)
        assertEquals(1, daily.size)
        assertEquals("2026-12-23", daily[0].day)
        assertEquals("0.1234", daily[0].cost)
        assertEquals(350L, daily[0].tokens)
    }

    // ---------- 小米 MiMo ----------

    @Test
    fun mimoWallet_andTokenPlan() {
        val walletJson = """
            {"data":{"is_available":true,"balance_infos":[{
              "currency":"CNY","cash_balance":"10.12","gift_balance":"5.00","frozen_balance":"0.00",
              "credit_limit":"20.00","credit_available":"15.00","total_available":"30.12"
            }]}}
        """.trimIndent().parseJsonObjectOrNull()
        val wallet = MimoParser.parseWallet(walletJson)!!
        assertEquals(0, wallet.totalAvailable.compareTo(BigDecimal("30.12")))
        assertEquals(0, wallet.cash.compareTo(BigDecimal("10.12")))
        assertEquals(0, wallet.creditAvailable.compareTo(BigDecimal("15.00")))

        val planJson = """
            {"data":{"plan_code":"pro","period":{"start_at":"2026-12-01 00:00:00","end_at":"2027-01-01 00:00:00"},
             "quota":{"total_credits":1000,"used_credits":250,"remaining_credits":750}}}
        """.trimIndent().parseJsonObjectOrNull()
        val plan = MimoParser.parseTokenPlan(planJson)!!
        assertEquals("pro", plan.planCode)
        assertEquals(Instant.parse("2027-01-01T00:00:00Z").toEpochMilli(), plan.endAt)
        assertEquals(0, plan.remainingCredits!!.compareTo(BigDecimal("750")))

        val snap = MimoParser.buildSnapshot(
            account = account(ProviderKind.MIMO), wallet = wallet, tokenPlan = plan,
            usageDaily = null, billingDaily = null, status = SnapshotStatus.OK, staleNote = null,
            lastSuccessAt = 1000L, now = 1000L,
        )
        assertEquals("30.12", snap.primary!!.amount)
        assertEquals("¥", snap.primary!!.unit)
        assertEquals(1, snap.bars.size)
        assertEquals(0.25f, snap.bars[0].progress, 0.001f)
        assertTrue(snap.breakdown.any { it.label == "现金 + 赠金" && it.value == "¥15.12" })
        assertTrue(snap.breakdown.any { it.label == "可用授信（非现金）" })
        assertEquals(plan.endAt, snap.nearestExpiry!!.timestampMs)
    }

    @Test
    fun mimoDailyUsageAndBilling_merge() {
        val usage = """
            {"data":{"2026-12-23":[{"resource_type":"model","name":"mimo-v2",
              "input_cache_hit_tokens":100,"input_cache_miss_tokens":50,"output_tokens":25,"consumed_amount":"0.001234"}]}}
        """.trimIndent().parseJsonObjectOrNull()
        val billing = """
            {"data":{"2026-12-23":[{"original_amount":"0.002000","discount_amount":"0.000200",
              "gift_amount":"0.000500","final_paid_amount":"0.001300"}]}}
        """.trimIndent().parseJsonObjectOrNull()
        val u = MimoParser.parseUsageDaily(usage)
        val b = MimoParser.parseBillingDaily(billing)
        assertEquals(175L, u.dailyTokens["2026-12-23"])
        assertEquals(1, u.models.size)
        assertEquals("mimo-v2", u.models[0].name)
        assertEquals(175L, u.models[0].tokens)
        assertEquals(0, b.paid["2026-12-23"]!!.compareTo(BigDecimal("0.0013")))
        val snap = MimoParser.buildSnapshot(
            account = account(ProviderKind.MIMO), wallet = null, tokenPlan = null,
            usageDaily = u, billingDaily = b, status = SnapshotStatus.OK, staleNote = null,
            lastSuccessAt = 1000L, now = 1000L,
        )
        val point = snap.daily.first { it.day == "2026-12-23" }
        assertEquals(0, point.cost.toBigDecimal().compareTo(BigDecimal("0.0013")))
        assertEquals(0, point.gift!!.toBigDecimal().compareTo(BigDecimal("0.0005")))
        assertEquals(175L, point.tokens)
        assertEquals("mimo-v2", snap.modelUsage[0].name)
    }

    // ---------- New API ----------

    @Test
    fun newApi_accountQuota_divisorAndCurrency() {
        val data = """{"quota":750000,"used_quota":250000,"group":"default","username":"u1","request_count":12}"""
            .parseJsonObjectOrNull()!!
        val snap = NewApiParser.buildAccountSnapshot(account(ProviderKind.RELAY_NEWAPI), data, "测试站", 1000L, 1000L)!!
        assertEquals("1.500000", snap.primary!!.amount)
        assertEquals("¥", snap.primary!!.unit)
        assertEquals("账户余额", snap.primary!!.label)
        assertEquals("¥0.50", snap.breakdown.first { it.label == "历史已用" }.value)
        assertTrue(snap.breakdown.any { it.label == "请求次数" && it.value == "12" })

        val customCfg = AccountConfig(quotaDivisor = "1000", currencySymbol = "$")
        val snap2 = NewApiParser.buildAccountSnapshot(account(ProviderKind.RELAY_NEWAPI, customCfg), data, null, 1000L, 1000L)!!
        assertEquals("750.000000", snap2.primary!!.amount)
        assertEquals("$", snap2.primary!!.unit)
    }

    @Test
    fun newApi_tokenQuotaAndUnlimited() {
        val data = """{"name":"key1","quota":50000,"used_quota":10000,"unlimited_quota":true}"""
            .parseJsonObjectOrNull()!!
        val snap = NewApiParser.buildTokenSnapshot(account(ProviderKind.RELAY_NEWAPI), data, "测试站", 1000L)!!
        assertNull(snap.primary!!.amount)
        assertEquals("令牌无限额度", snap.primary!!.label)
        assertTrue(snap.subtitle!!.contains("令牌额度（非账户钱包）"))
    }

    // ---------- Sub2API ----------

    @Test
    fun sub2QuotaLimited_mode_parseAndSnapshot() {
        val now = System.currentTimeMillis()
        val reset = now + 3_600_000L
        val expiry = now + 30L * 86_400_000L
        val root = """
            {"mode":"quota_limited","quota":{"limit":10,"used":2.5,"remaining":7.5},
             "rate_limits":[{"window":"5h","limit":5,"used":1,"reset_at":$reset},{"window":"1d","limit":10,"used":2.5,"reset_at":$reset}],
             "expires_at":$expiry,"days_until_expiry":30,"status":"active","isValid":true,
             "daily_usage":[{"date":"2026-12-23","cost_usd":0.12,"tokens":1000}],
             "model_stats":[{"model":"claude-sonnet","cost_usd":0.12,"tokens":1000,"requests":3}]}
        """.trimIndent().parseJsonObjectOrNull()!!
        val usage = Sub2ApiParser.parseUsage(root)!!
        assertEquals("quota_limited", usage.mode)
        assertEquals(0, usage.quota!!.remaining!!.compareTo(BigDecimal("7.5")))
        assertEquals(2, usage.rateLimits.size)
        assertEquals(3L, usage.modelUsage[0].calls)

        val snap = Sub2ApiParser.buildSnapshot(
            account = account(ProviderKind.RELAY_SUB2API, AccountConfig(baseUrl = "https://relay.example.com")),
            usage = usage, accountInfo = null, checkin = null, sessionValid = false,
            siteName = "YS-relay-hub", status = SnapshotStatus.OK, staleNote = null,
            lastSuccessAt = now, now = now,
        )
        assertEquals("Key 剩余额度", snap.primary!!.label)
        assertEquals(0, snap.primary!!.amount!!.toBigDecimal().compareTo(BigDecimal("7.5")))
        assertEquals("$", snap.primary!!.unit)
        assertEquals(3, snap.bars.size) // 2 个时间窗口 + Key 配额进度条
        assertTrue(snap.availableActions.isEmpty())
        assertTrue(snap.daily.isNotEmpty())
    }

    @Test
    fun sub2Subscription_onlyPositiveLimitsBecomeBars() {
        val root = """
            {"mode":"default","planName":"Pro","balance":5,
             "subscription":{"daily_usage_usd":1,"daily_limit_usd":5,
               "weekly_usage_usd":2,"weekly_limit_usd":0,
               "monthly_usage_usd":3,"monthly_limit_usd":30}}
        """.trimIndent().parseJsonObjectOrNull()!!
        val usage = Sub2ApiParser.parseUsage(root)!!
        val snap = Sub2ApiParser.buildSnapshot(
            account = account(ProviderKind.RELAY_SUB2API), usage = usage, accountInfo = null, checkin = null,
            sessionValid = false, siteName = "YS-relay-hub", status = SnapshotStatus.OK,
            staleNote = null, lastSuccessAt = 0L, now = 0L,
        )
        assertEquals(0, snap.primary!!.amount!!.toBigDecimal().compareTo(BigDecimal("27")))
        assertEquals("本月剩余（订阅）", snap.primary!!.label)
        assertEquals(2, snap.bars.size)
        assertEquals(listOf("每日窗口", "每月窗口"), snap.bars.map { it.label })
        assertTrue(snap.subtitle!!.contains("Pro"))
    }

    @Test
    fun sub2WalletMode_andMergedSession() {
        val root = """{"balance":42.5}""".parseJsonObjectOrNull()!!
        val usage = Sub2ApiParser.parseUsage(root)!!
        assertEquals("wallet", usage.mode)
        val snap = Sub2ApiParser.buildSnapshot(
            account = account(ProviderKind.RELAY_SUB2API), usage = usage, accountInfo = null, checkin = null,
            sessionValid = false, siteName = null, status = SnapshotStatus.OK, staleNote = null,
            lastSuccessAt = 0L, now = 0L,
        )
        assertEquals("钱包余额", snap.primary!!.label)
        assertEquals(0, snap.primary!!.amount!!.toBigDecimal().compareTo(BigDecimal("42.5")))

        val info = Sub2ApiParser.parseAccountInfo("""{"balance":100,"username":"alice","concurrency":3}""".parseJsonObjectOrNull()!!)
        val checkin = Sub2ApiParser.parseCheckinStatus("""{"checked_in_today":true,"consecutive_days":6}""".parseJsonObjectOrNull()!!)
        assertTrue(checkin.alreadyCheckedIn)
        assertEquals(6, checkin.consecutiveDays)
        val merged = Sub2ApiParser.buildSnapshot(
            account = account(ProviderKind.RELAY_SUB2API), usage = usage, accountInfo = info,
            checkin = checkin, sessionValid = true, siteName = "YS-relay-hub",
            status = SnapshotStatus.PARTIAL, staleNote = "Key 失效", lastSuccessAt = 0L, now = 0L,
        )
        assertEquals("账户钱包余额", merged.primary!!.label)
        assertEquals(0, merged.primary!!.amount!!.toBigDecimal().compareTo(BigDecimal("100")))
        assertEquals(listOf(com.mastermind.dashboard.data.model.QuickActionId.CHECKIN), merged.availableActions)
        assertTrue(merged.breakdown.any { it.label == "每日签到" && it.value.contains("今日已签到") })
    }

    // ---------- Qoder ----------

    @Test
    fun qoder_addOnAndSentinelExpiry_andOrgExcluded() {
        val now = System.currentTimeMillis()
        val soon = now + 10L * 86_400_000L
        val root = """
            {"userQuota":{"total":100,"used":20,"remaining":80,"unit":"credits","expiresAt":253402214400000,"percentage":0.2},
             "addOnQuota":{"total":50,"used":10,"remaining":40,"unit":"credits"},
             "orgResourcePackage":{"total":999,"used":0,"remaining":999},
             "dedicatedResourcePackages":[{"name":"活动包","total":30,"used":5,"remaining":25,"expiresAt":$soon}]}
        """.trimIndent().parseJsonObjectOrNull()!!
        val quota = QoderParser.parse(root)!!
        assertNull(quota.userQuota!!.expiresAt)
        val snap = QoderParser.buildSnapshot(
            account = account(ProviderKind.QODER), quota = quota,
            region = com.mastermind.dashboard.data.model.Region.CN, status = SnapshotStatus.OK,
            staleNote = null, lastSuccessAt = now, now = now,
        )
        assertEquals(0, snap.primary!!.amount!!.toBigDecimal().compareTo(BigDecimal("145")))
        assertEquals("个人可用积分合计", snap.primary!!.label)
        assertTrue(snap.breakdown.any { it.label == "组织共享包（不计入合计）" })
        assertFalse(snap.bars.any { it.label.contains("组织") })
        assertEquals(3, snap.bars.size)
        assertEquals(soon, snap.nearestExpiry!!.timestampMs)
        assertEquals(3, snap.packs.size) // 套餐 + 加购聚合 + 专用资源包
    }

    @Test
    fun qoder_freeUser_addOnOnly() {
        val root = """
            {"userQuota":{"total":0,"used":0,"remaining":0},"addOnQuota":{"total":200,"used":50,"remaining":150}}
        """.trimIndent().parseJsonObjectOrNull()!!
        val quota = QoderParser.parse(root)!!
        val snap = QoderParser.buildSnapshot(
            account = account(ProviderKind.QODER), quota = quota,
            region = com.mastermind.dashboard.data.model.Region.CN, status = SnapshotStatus.OK,
            staleNote = null, lastSuccessAt = 0L, now = 0L,
        )
        assertEquals(0, snap.primary!!.amount!!.toBigDecimal().compareTo(BigDecimal("150")))
    }

    // ---------- WorkBuddy ----------

    @Test
    fun workBuddy_summaryBigDecimalAndGroups() {
        val root = """
            {"code":0,"data":{"TotalCredits":"18210.123456789012345678901234567890",
             "data":{"CreditGroups":[
               {"Key":"plan_base","Credits":"10000.000000000000000000000000000001"},
               {"Key":"plan_bonus","Credits":"5000"},
               {"Key":"addon","Credits":"2000"},
               {"Key":"benefit","Credits":"1210.12345678901234567890123456789"}
             ]}}}
        """.trimIndent().parseJsonObjectOrNull()!!
        val summary = WorkBuddyParser.parseSummary(root)!!
        assertTrue(summary.total.compareTo(BigDecimal("18210.12")) > 0)
        assertEquals(4, summary.groups.size)
        assertEquals("套餐基础", summary.groups[0].label)
        assertEquals("活动/签到奖励", summary.groups[3].label)
        val snap = WorkBuddyParser.buildSnapshot(
            account = account(ProviderKind.WORKBUDDY), summary = summary, packs = emptyList(),
            checkin = null, status = SnapshotStatus.OK, staleNote = null, lastSuccessAt = 0L, now = 0L,
        )
        assertEquals("积分", snap.primary!!.unit)
        assertEquals(4, snap.bars.size)
        assertEquals(0.5491f, snap.bars[0].progress, 0.01f)
        assertTrue(snap.bars[0].text.contains("积分"))
        assertTrue(snap.primary!!.amount!!.startsWith("18210.123456789"))
    }

    @Test
    fun workBuddy_resourcesPreciseAndExpiryPriority() {
        val now = System.currentTimeMillis()
        val expiry = now + 2L * 86_400_000L
        val root = """
            {"code":0,"data":{"Response":{"Data":{"Accounts":[{
              "PackageName":"赠送包",
              "AccountAttributes":[{"Key":"grantReason","Value":"活动赠送"}],
              "RemainingPrecise":"500.123456789012345678901234567890",
              "DeductionEndTime":$expiry,
              "ExpiredTime":""
            }]}}}}
        """.trimIndent().parseJsonObjectOrNull()!!
        val packs = WorkBuddyParser.parseResources(root)
        assertEquals(1, packs.size)
        assertEquals("活动赠送", packs[0].name)
        assertEquals(expiry, packs[0].expireAt)
        assertEquals(0, packs[0].remaining!!.compareTo(BigDecimal("500.123456789012345678901234567890")))

        val st = WorkBuddyParser.parseCheckinStatus("""{"code":0,"data":{"checkedInToday":false,"continuousDays":12}}""".parseJsonObjectOrNull()!!)
        assertEquals(false, st.checkedInToday)
        assertEquals(12, st.streakDays)
    }

    // ---------- Trae ----------

    @Test
    fun trae_usageNominalNotSummed_andCheckin() {
        val nowSec = System.currentTimeMillis() / 1000
        val root = """
            {"code":0,"data":{
              "usage_summary":{"total_amount":1234.5},
              "user_entitlement_pack_list":[
                {"display_desc":"月赠包","group_type":"2","entitlement_base_info":{"quota":{"credits_limit":500}},"usage":{"credits_amount":320},"expire_time":${nowSec + 5 * 86400}},
                {"display_desc":"签到包","group_type":"1","entitlement_base_info":{"quota":{"credits_limit":100}},"usage":{"credits_amount":0},"expire_time":0}
              ]}}
        """.trimIndent().parseJsonObjectOrNull()!!
        val usage = TraeParser.parseUsage(root)!!
        assertEquals(0, usage.totalAmount.compareTo(BigDecimal("1234.5")))
        assertEquals(2, usage.packs.size)
        assertTrue(usage.packs[1].isCheckinPack)
        assertNull(usage.packs[1].expireAtMs)

        val snap = TraeParser.buildSnapshot(
            account = account(ProviderKind.TRAE), data = usage, checkin = null,
            status = SnapshotStatus.OK, staleNote = null, lastSuccessAt = 0L, now = 0L,
        )
        assertEquals(0, usage.remainingAmount!!.compareTo(BigDecimal("280")))
        assertEquals("280", snap.primary!!.amount)
        assertEquals("积分", snap.primary!!.unit)
        assertTrue(snap.breakdown.any { it.label == "签到包名义额度" && it.value == "100 积分" })
        assertNotNull(snap.nearestExpiry)

        val st = TraeParser.parseCheckinStatus("""{"code":0,"data":{"checked_in":false,"credits":20,"enable":true}}""".parseJsonObjectOrNull()!!)!!
        assertEquals(true, st.enable)
        assertEquals(false, st.checkedIn)
        assertEquals(0, st.credits!!.compareTo(BigDecimal("20")))
        assertTrue(TraeParser.isValidDeviceId("123456789012"))
        assertFalse(TraeParser.isValidDeviceId("12345678901"))
        assertFalse(TraeParser.isValidDeviceId("abcdef123456"))
    }

    // ---------- 自定义中转站 / 通用工具 ----------

    @Test
    fun customRelay_dotPathHeaderSubstitutionAndConversion() {
        val root = """{"data":{"items":[{"balance":12345,"used":1000}]}}""".parseJsonObjectOrNull()!!
        assertEquals(0, root.byPath("data.items.0.balance")!!.toString().let { BigDecimal(it) }.compareTo(BigDecimal("12345")))
        val leaves = collectNumericPaths(root)
        assertTrue(leaves.any { it.first == "data.items.0.balance" })

        val cfg = AccountConfig(
            baseUrl = "https://relay.example.com/api/balance",
            primaryPath = "data.items.0.balance",
            divisor = "100",
            currencySymbol = "¥",
            customHeaders = listOf(com.mastermind.dashboard.data.model.HeaderPair("Authorization", "Bearer {{apiKey}}")),
        )
        val acc = account(ProviderKind.RELAY_CUSTOM, cfg)
        val creds = StoredCredentials(apiKey = "sk-abc")
        val headers = CustomRelayAdapter.resolveHeaders(cfg.customHeaders, creds, acc)
        assertEquals("Bearer sk-abc", headers.first { it.name == "Authorization" }.value)

        val snap = CustomRelayParser.buildSnapshot(acc, root, 1000L)!!
        assertEquals("123.45", snap.primary!!.amount)
        assertEquals("¥", snap.primary!!.unit)
        assertEquals("https://relay.example.com", CustomRelayAdapter.rootOf(cfg.baseUrl))
    }

    @Test
    fun urlSafetyHelpers() {
        assertEquals("https://relay.example.com", HttpClient.normalizeBaseUrl("https://relay.example.com/v1/"))
        assertEquals("https://relay.example.com", HttpClient.normalizeBaseUrl("https://relay.example.com/api/v1"))
        assertTrue(HttpClient.sameOrigin("https://a.com/x", "https://a.com/y"))
        assertFalse(HttpClient.sameOrigin("https://a.com/x", "https://evil.com/x"))
        var threw = false
        try {
            HttpClient.validateUrl("http://a.com/x", allowInsecureHttp = false)
        } catch (e: IllegalArgumentException) {
            threw = true
        }
        assertTrue(threw)
        assertEquals("https://a.com/", HttpClient.validateUrl("https://a.com/"))
        assertEquals(Instant.parse("2027-01-01T00:00:00Z").toEpochMilli(), parseTimeString("2027-01-01 00:00:00", assumeUtc = true))
    }
}
