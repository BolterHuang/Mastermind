package com.mastermind.dashboard

import com.mastermind.dashboard.data.model.LedgerEntry
import com.mastermind.dashboard.data.model.ProviderKind
import com.mastermind.dashboard.data.model.QuotaAccount
import com.mastermind.dashboard.data.model.Region
import com.mastermind.dashboard.data.model.SnapshotStatus
import com.mastermind.dashboard.data.model.filterLedgerByRange
import com.mastermind.dashboard.data.remote.parseJsonObjectOrNull
import com.mastermind.dashboard.data.remote.provider.DeepSeekAdapter
import com.mastermind.dashboard.data.remote.provider.DeepSeekParser
import com.mastermind.dashboard.data.remote.provider.TraeParser
import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import java.math.BigDecimal
import java.time.LocalDate
import java.time.ZoneOffset

class V105UnitTest {
    private fun account(kind: ProviderKind) = QuotaAccount(
        id = "test-v105",
        kind = kind,
        label = "测试账号",
        region = Region.CN,
    )

    @Test
    fun traeClient1772_notNominal2150_sumsOnlyActiveVisiblePacks() {
        val nowSec = System.currentTimeMillis() / 1000
        val root = """
            {"code":0,"data":{
              "is_credits_billing":true,
              "usage_summary":{"total_amount":2150},
              "user_entitlement_pack_list":[
                {"display_desc":"订阅积分包","group_type":"2",
                 "entitlement_base_info":{"product_type":1,"ent_status":1,"product_extra":{"subscription_extra":{"quota":{"credits_limit":1500}}},"quota":{"credits_limit":9999}},
                 "usage":{"credits_amount":300},"end_time":${nowSec + 10 * 86400}},
                {"display_desc":"积分加油包","group_type":"3",
                 "entitlement_base_info":{"product_type":2,"ent_status":1,"product_extra":{"package_extra":{"quota":{"credits_limit":800}}}},
                 "usage":{"credits_amount":228},"expire_time":${nowSec + 5 * 86400}},
                {"display_desc":"隐藏包","is_hide":true,"entitlement_base_info":{"product_type":2,"package_extra":{"quota":{"credits_limit":500}}},"usage":{"credits_amount":0}},
                {"display_desc":"失效包","ent_status":2,"entitlement_base_info":{"product_type":2,"package_extra":{"quota":{"credits_limit":300}}},"usage":{"credits_amount":0}},
                {"display_desc":"零额度包","entitlement_base_info":{"product_type":2,"package_extra":{"quota":{"credits_limit":0}}},"usage":{"credits_amount":0}}
              ]}}
        """.trimIndent().parseJsonObjectOrNull()!!

        val usage = TraeParser.parseUsage(root)!!
        // 1200 + 572 = 1772，排除隐藏 500 / 失效 300 / 零额度包，也不误取 total_amount 2150
        assertEquals(0, usage.remainingAmount!!.compareTo(BigDecimal("1772")))
        val snap = TraeParser.buildSnapshot(
            account = account(ProviderKind.TRAE), data = usage, checkin = null,
            status = SnapshotStatus.OK, staleNote = null, lastSuccessAt = 0L, now = 0L,
        )
        assertEquals("1772", snap.primary!!.amount)
        assertTrue(snap.packs.all { it.name != "隐藏包" && it.name != "失效包" })
        assertTrue(snap.packs.firstOrNull { it.name == "订阅积分包" }?.note?.contains("已用 300") == true)
    }

    @Test
    fun traeLegacySummary_subtractsConsumedAmount() {
        val root = """
            {"code":0,"data":{"usage_summary":{"total_amount":2150,"consumed_amount":378},"user_entitlement_pack_list":[]}}
        """.trimIndent().parseJsonObjectOrNull()!!
        val usage = TraeParser.parseUsage(root)!!
        assertEquals(0, usage.remainingAmount!!.compareTo(BigDecimal("1772")))
    }

    @Test
    fun deepSeekBizData_parsesDailyAndModelUsage() {
        val day1 = LocalDate.parse("2026-12-23").atStartOfDay().toEpochSecond(ZoneOffset.ofHours(8))
        val day2 = day1 + 86_400L
        val amount = """
            {"code":0,"data":{"biz_data":{
              "series":[
                {"model":"deepseek-chat","buckets":[
                  {"time":$day1,"usage":{"PROMPT_CACHE_HIT_TOKEN":100,"PROMPT_CACHE_MISS_TOKEN":200,"RESPONSE_TOKEN":50,"REQUEST":3}},
                  {"time":$day2,"usage":{"PROMPT_CACHE_HIT_TOKEN":10,"PROMPT_CACHE_MISS_TOKEN":20,"RESPONSE_TOKEN":5,"REQUEST":1}}
                ]},
                {"model":"deepseek-reasoner","buckets":[
                  {"time":$day2,"usage":{"PROMPT_CACHE_HIT_TOKEN":0,"PROMPT_CACHE_MISS_TOKEN":300,"RESPONSE_TOKEN":120,"REQUEST":2}}
                ]}
              ]
            }}}
        """.trimIndent().parseJsonObjectOrNull()!!
        val cost = """
            {"code":0,"data":{"biz_data":{"data":[
              {"currency":"CNY","series":[
                {"model":"deepseek-chat","buckets":[{"time":$day1,"cost":"0.1250"},{"time":$day2,"cost":"0.0200"}]},
                {"model":"deepseek-reasoner","buckets":[{"time":$day2,"cost":"0.3600"}]}
              ]}
            ]}}}
        """.trimIndent().parseJsonObjectOrNull()!!

        val daily = DeepSeekParser.parseUsageSeries(amount, cost, tzOffsetSeconds = 28_800)
        assertEquals(2, daily.size)
        assertEquals("2026-12-23", daily[0].day)
        assertEquals(350L, daily[0].tokens)
        assertEquals(3L, daily[0].calls)
        assertEquals("2026-12-24", daily[1].day)
        assertEquals(455L, daily[1].tokens)
        assertEquals(0, BigDecimal("0.38").compareTo(daily[1].cost.toBigDecimal()))

        val models = DeepSeekParser.parseModelUsage(amount, cost)
        assertEquals(2, models.size)
        val chat = models.first { it.name == "deepseek-chat" }
        val reasoner = models.first { it.name == "deepseek-reasoner" }
        assertEquals(385L, chat.tokens)
        assertEquals(4L, chat.calls)
        assertEquals(0, BigDecimal("0.145").compareTo(chat.cost.toBigDecimal()))
        assertEquals(420L, reasoner.tokens)
        assertEquals(0, BigDecimal("0.36").compareTo(reasoner.cost.toBigDecimal()))

        val summary = DeepSeekParser.buildUsageSummary(daily, unit = "¥")!!
        assertEquals("¥", summary.monthCost!!.unit)
        assertEquals("近 30 天消费", summary.monthCost!!.label)

        val snap = DeepSeekParser.buildSnapshot(
            account = account(ProviderKind.DEEPSEEK), balance = null, daily = daily,
            usage = summary, status = SnapshotStatus.OK, staleNote = null, lastSuccessAt = 1L, now = 1L,
            modelUsage = models,
        )
        assertEquals(2, snap.modelUsage.size)
    }

    @Test
    fun deepSeekCleanWebToken_handlesJsonAndBearer() {
        assertEquals("abc.def", DeepSeekAdapter.cleanWebToken("Bearer abc.def"))
        assertEquals("tok123", DeepSeekAdapter.cleanWebToken("{\"value\":\"tok123\"}"))
        assertEquals("plain", DeepSeekAdapter.cleanWebToken("\"plain\""))
    }

    @Test
    fun ledgerDefaultThreeDays_filtersByCalendarDay() {
        val today = LocalDate.now()
        val zone = java.time.ZoneId.systemDefault()
        fun ms(d: LocalDate, hour: Int) = d.atTime(hour, 0).atZone(zone).toInstant().toEpochMilli()
        val entries = listOf(
            LedgerEntry("今天支出", "10", false, ms(today, 10)),
            LedgerEntry("前天收入", "50", true, ms(today.minusDays(2), 8)),
            LedgerEntry("3天前支出（应排除）", "99", false, ms(today.minusDays(3), 23)),
            LedgerEntry("无时间戳（应排除）", "5", false, null),
        )
        val startMs = today.minusDays(2).atStartOfDay(zone).toInstant().toEpochMilli()
        val endMs = today.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli() - 1
        val filtered = filterLedgerByRange(entries, startMs, endMs)
        assertEquals(2, filtered.size)
        assertEquals("今天支出", filtered[0].title)
        assertEquals("前天收入", filtered[1].title)
    }

    @Test
    fun quotaAccount_autoCheckinDefaultsFalseAndSerializes() {
        val a = account(ProviderKind.WORKBUDDY)
        assertFalse(a.autoCheckin)
        assertNull(a.warnThreshold)
    }
}
