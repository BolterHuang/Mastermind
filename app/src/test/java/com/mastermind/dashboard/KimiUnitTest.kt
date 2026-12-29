package com.mastermind.dashboard

import com.mastermind.dashboard.data.model.ProviderKind
import com.mastermind.dashboard.data.model.QuotaAccount
import com.mastermind.dashboard.data.model.Region
import com.mastermind.dashboard.data.model.SnapshotStatus
import com.mastermind.dashboard.data.model.StoredCredentials
import com.mastermind.dashboard.data.remote.parseJsonObjectOrNull
import com.mastermind.dashboard.data.remote.provider.KimiAdapter
import com.mastermind.dashboard.data.remote.provider.KimiConsoleParser
import com.mastermind.dashboard.data.remote.provider.KimiParser
import com.mastermind.dashboard.data.remote.provider.KimiRequestStats
import com.mastermind.dashboard.data.remote.provider.ProviderRegistry
import com.mastermind.dashboard.shortcut.ShortcutContract
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal

class KimiUnitTest {

    private fun account(region: Region = Region.CN) =
        QuotaAccount(id = "kimi-1", kind = ProviderKind.KIMI, label = "Kimi 主号", region = region)

    @Test
    fun kimiRegisteredInRegistry_andValidation() {
        val adapter = ProviderRegistry.adapter(ProviderKind.KIMI)
        assertTrue(adapter is KimiAdapter)
        assertEquals("Kimi", ProviderRegistry.defaultLabel(ProviderKind.KIMI))
        assertEquals("https://platform.kimi.com/", ProviderRegistry.defaultConfig(ProviderKind.KIMI).webUrl)
        assertNotNull(adapter.validate(account(), StoredCredentials()))
        assertNull(adapter.validate(account(), StoredCredentials(apiKey = "sk-test")))
        assertNull(adapter.validate(account(), StoredCredentials(planApiKey = "code-key")))
    }

    @Test
    fun parseOpenPlatformBalance_cny() {
        val json = """
            {"code":0,"data":{"available_balance":49.58894,"voucher_balance":46.58893,"cash_balance":3.00001},"scode":"0x0","status":true}
        """.trimIndent().parseJsonObjectOrNull()
        val b = KimiParser.parseBalance(json)!!
        assertEquals(0, b.available.compareTo(BigDecimal("49.58894")))
        assertEquals(0, b.cash.compareTo(BigDecimal("3.00001")))
        assertEquals(0, b.voucher.compareTo(BigDecimal("46.58893")))

        val snap = KimiParser.buildSnapshot(
            account = account(), balance = b, coding = null, region = Region.CN, currency = "¥",
            status = SnapshotStatus.OK, staleNote = null, now = 1000L,
        )
        assertEquals("¥", snap.primary!!.unit)
        assertEquals("49.59", snap.primary!!.amount)
        assertTrue(snap.breakdown.any { it.label == "现金余额" && it.value == "¥3.00" })
        assertTrue(snap.breakdown.any { it.label == "代金券余额" && it.value == "¥46.59" })
    }

    @Test
    fun parseOpenPlatformBalance_rejectsStatusFalseAndGlobalCurrency() {
        val bad = """{"code":401,"status":false,"data":null}""".trimIndent().parseJsonObjectOrNull()
        assertNull(KimiParser.parseBalance(bad))

        val globalJson = """{"data":{"available_balance":12.5,"voucher_balance":2.5,"cash_balance":10},"status":true}"""
            .trimIndent().parseJsonObjectOrNull()
        val b = KimiParser.parseBalance(globalJson)!!
        val snap = KimiParser.buildSnapshot(
            account = account(Region.GLOBAL), balance = b, coding = null, region = Region.GLOBAL, currency = "$",
            status = SnapshotStatus.OK, staleNote = null, now = 1000L,
        )
        assertEquals("$", snap.primary!!.unit)
        assertEquals("12.50", snap.primary!!.amount)
    }

    @Test
    fun parseLegacyCodingUsages_windowsAndProgress() {
        val json = """
            {
              "usage": {"limit": "100", "used": "48", "remaining": "52", "resetTime": "2026-05-25T04:12:48Z"},
              "limits": [
                {
                  "window": {"duration": 300, "timeUnit": "TIME_UNIT_MINUTE"},
                  "detail": {"limit": "100", "used": "7", "remaining": "93", "resetTime": "2026-05-19T05:12:48Z"}
                }
              ],
              "parallel": {"limit": "20"},
              "user": {"membership": {"level": "LEVEL_INTERMEDIATE"}}
            }
        """.trimIndent().parseJsonObjectOrNull()
        val c = KimiParser.parseCodingUsage(json)!!
        assertEquals("Intermediate", c.membershipLabel)
        assertEquals(2, c.windows.size)
        val fiveHour = c.windows.first { it.key == "5h" }
        assertEquals("5 小时窗口", fiveHour.label)
        assertEquals("93", fiveHour.remainingPercentText())
        assertEquals(0.07f, fiveHour.usedFraction()!!, 0.0001f)
        assertEquals("2026-05-19T05:12:48Z", java.time.Instant.ofEpochMilli(fiveHour.resetAtMs!!).toString())

        val snap = KimiParser.buildSnapshot(
            account = account(), balance = null, coding = c, region = Region.CN, currency = "¥",
            status = SnapshotStatus.OK, staleNote = null, now = 1000L,
        )
        assertEquals("%", snap.primary!!.unit)
        assertEquals("93", snap.primary!!.amount)
        assertTrue(snap.primary!!.label.contains("5 小时窗口"))
    }

    @Test
    fun parseNewUsagesRatioMap_dedupesRollingWindowAndKeepsMonthTotal() {
        val json = """
            {
              "usage": {"limit": "100", "used": "10", "remaining": "90"},
              "limits": [
                {"window": {"duration": 300, "timeUnit": "TIME_UNIT_MINUTE"}, "detail": {"limit": "100", "used": "25", "remaining": "75"}}
              ],
              "usages": {
                "limit_5h": {"used_ratio": 0.18, "reset_time": "2026-12-30T01:00:00Z"},
                "limit_7d": {"used_ratio": 0.12},
                "limit_month_total": {"used_ratio": 0.25},
                "limit_month_code": {"used_ratio": 0.20}
              }
            }
        """.trimIndent().parseJsonObjectOrNull()
        val c = KimiParser.parseCodingUsage(json)!!
        // 5h 和 7d 已由旧版精确计数占用，不重复添加；month_total 与 month_code 额外补入
        assertEquals(4, c.windows.size)
        assertEquals("75", c.windows.first { it.key == "5h" }.remainingPercentText())
        // used_ratio = 0.25 -> 剩余 75%
        assertEquals("75", c.windows.first { it.key == "month_total" }.remainingPercentText())
        val snap = KimiParser.buildSnapshot(
            account = account(), balance = null, coding = c, region = Region.CN, currency = "¥",
            status = SnapshotStatus.OK, staleNote = null, now = 1000L,
        )
        val monthCodeBar = snap.bars.first { it.label == "月度编码额度" }
        assertEquals("包含在月度总额度内", monthCodeBar.caption)
    }

    @Test
    fun shortcutContract_parsesStaticUrisAndExtras() {
        assertEquals(ShortcutContract.ACTION_CHECKIN, ShortcutContract.resolveAction("mastermind://shortcut/checkin", null))
        assertEquals(ShortcutContract.ACTION_STATS, ShortcutContract.resolveAction("mastermind://shortcut/stats?from=launcher", null))
        assertEquals(ShortcutContract.ACTION_STATS, ShortcutContract.resolveAction(null, "stats"))
        assertEquals(ShortcutContract.ACTION_CHECKIN, ShortcutContract.resolveAction("mastermind://shortcut/stats", "checkin"))
        assertNull(ShortcutContract.resolveAction("mastermind://shortcut/unknown", null))
        assertNull(ShortcutContract.resolveAction("https://example.com/checkin", null))
        assertNull(ShortcutContract.resolveAction(null, null))
        assertNull(adapterValidateWebOnly())
    }

    private fun adapterValidateWebOnly(): String? =
        ProviderRegistry.adapter(ProviderKind.KIMI).validate(account(), StoredCredentials(accessToken = "jwt-token"))

    @Test
    fun consoleOrgId_parsesNestedAndPreferred() {
        val root = """
            {"code":0,"data":{"uid":"u1","organizations":[{"organization":{"id":"org-1","name":"个人"}},{"organization":{"id":"org-2","name":"团队"}}]}}
        """.trimIndent().parseJsonObjectOrNull()
        assertEquals("org-1", KimiConsoleParser.parseOrgId(root, ""))
        assertEquals("org-2", KimiConsoleParser.parseOrgId(root, "org-2"))
        assertEquals("org-1", KimiConsoleParser.parseOrgId(root, "not-exist"))
        assertNull(KimiConsoleParser.parseOrgId("""{"code":0,"data":{"organizations":[]}}""".parseJsonObjectOrNull()))
    }

    @Test
    fun consoleDailyAndProductBills_convertHaofenToYuanAndAggregate() {
        val dailyRoot = """
            {"code":0,"data":[
              {"date":"2026-12-20","recharge_fee":50000,"voucher_fee":25000,"total_fee":1},
              {"date":"2026-12-21","recharge_fee":100000,"voucher_fee":0}
            ]}
        """.trimIndent().parseJsonObjectOrNull()
        val daily = KimiConsoleParser.parseDailyBills(dailyRoot)!!
        assertEquals(2, daily.size)
        assertEquals("2026-12-20", daily[0].day)
        assertEquals(0, daily[0].total.compareTo(BigDecimal("0.75"))) // (50000+25000)/100000 = 0.75 元
        assertEquals(0, daily[1].total.compareTo(BigDecimal("1")))

        val notArr = """{"code":0,"data":{"list":[]}}""".trimIndent().parseJsonObjectOrNull()
        assertNull(KimiConsoleParser.parseDailyBills(notArr))

        val prodRoot = """
            {"code":0,"data":[
              {"product":"kimi-k3","product_type":"model_inference","recharge_fee":30000,"voucher_fee":20000},
              {"product":"kimi-k3","product_type":"model_inference","recharge_fee":10000,"voucher_fee":0},
              {"product":"${'$'}web_search","product_type":"tool_call","recharge_fee":50000,"voucher_fee":0}
            ]}
        """.trimIndent().parseJsonObjectOrNull()
        val products = KimiConsoleParser.parseProductBills(prodRoot)!!
        assertEquals(3, products.size)

        val zoneCn = java.time.ZoneId.of("Asia/Shanghai")
        val ts1 = java.time.LocalDate.parse("2026-12-20").atTime(12, 0).atZone(zoneCn).toInstant().toEpochMilli()
        val ts2 = ts1 + 100_000L
        val ts3 = java.time.LocalDate.parse("2026-12-21").atTime(13, 0).atZone(zoneCn).toInstant().toEpochMilli()
        val reqPage1 = """
            {"code":0,"data":{"requests":[
              {"id":"r1","model_id":"kimi-k3","time":$ts1,"pt":1000,"rt":200,"ct":300},
              {"id":"r2","model_id":"kimi-k3","time":$ts2,"pt":500,"rt":100,"ct":0}
            ],"hasMore":true,"nextCursor":"cur-2"}}
        """.trimIndent().parseJsonObjectOrNull()
        val page1 = KimiConsoleParser.parseRequestsPage(reqPage1)!!
        assertEquals(true, page1.third)
        assertEquals("cur-2", page1.second)
        assertEquals(1800L, page1.first.modelTokens["kimi-k3"]) // (1000+200)+(500+100)，缓存 ct 不重复加
        assertEquals(2L, page1.first.modelCalls["kimi-k3"])

        val reqPage2 = """
            {"code":0,"data":{"requests":[
              {"id":"r3","model_id":"kimi-k2","time":$ts3,"pt":300,"rt":100}
            ],"has_more":false,"next_cursor":null}}
        """.trimIndent().parseJsonObjectOrNull()
        val page2 = KimiConsoleParser.parseRequestsPage(reqPage2)!!
        assertEquals(false, page2.third)
        assertEquals(400L, page2.first.modelTokens["kimi-k2"])

        val agg = KimiRequestStats().apply { merge(page1.first); merge(page2.first) }
        val usage = KimiConsoleParser.buildUsage(
            dailyBills = daily,
            productBills = products,
            reqAgg = agg,
            currency = "¥",
            startDay = java.time.LocalDate.parse("2026-12-20"),
            endDay = java.time.LocalDate.parse("2026-12-21"),
            requestsTruncated = false,
        )
        assertEquals(2, usage.daily.size)
        assertEquals(0, usage.daily[0].cost.toBigDecimal()!!.compareTo(BigDecimal("0.75")))
        val top = usage.modelUsage.first()
        assertEquals("kimi-k3", top.name)
        assertEquals(0, top.cost.toBigDecimal()!!.compareTo(BigDecimal("0.6")))
        assertEquals(1800L, top.tokens)
        assertEquals(2L, top.calls)
        assertEquals("¥", usage.usageSummary.monthCost!!.unit)

        // 即使看板主指标是 Kimi Code 百分比（primary.unit = "%"），合集消耗的 daily 币种也应取 usage.monthCost.unit = ¥
        val codingOnly = KimiParser.parseCodingUsage(
            """{"limits":[{"window":{"duration":300,"timeUnit":"TIME_UNIT_MINUTE"},"detail":{"limit":"100","remaining":"80"}}]}""".trimIndent().parseJsonObjectOrNull()
        )
        val snap = KimiParser.buildSnapshot(
            account = account(), balance = null, coding = codingOnly, region = Region.CN, currency = "¥",
            status = SnapshotStatus.OK, staleNote = null, now = 1000L,
            daily = usage.daily, modelUsage = usage.modelUsage, usage = usage.usageSummary,
        )
        assertEquals(usage.daily.size, snap.daily.size)
        assertTrue(snap.modelUsage.isNotEmpty())

        // 构造 primary 为 % 但带 daily 的快照，验证 UsageCollector 不把它算成积分或错误单位
        val percentSnap = snap.copy(primary = com.mastermind.dashboard.data.model.MetricValue("80", "%", "5 小时窗口剩余"))
        val collection = com.mastermind.dashboard.data.model.UsageCollector.collect(
            listOf(account()), mapOf("kimi-1" to percentSnap),
        )
        assertEquals(1, collection.accountSpends.size)
        val spend = collection.accountSpends.first()
        assertTrue(spend.money.containsKey("¥"))
        assertEquals(0, (spend.money["¥"] ?: BigDecimal.ZERO).compareTo(BigDecimal("1.75")))
        assertEquals(0, spend.credits.compareTo(BigDecimal.ZERO))
    }
}
