package com.mastermind.dashboard

import com.mastermind.dashboard.data.model.DailyPoint
import com.mastermind.dashboard.data.model.LedgerEntry
import com.mastermind.dashboard.data.model.MetricValue
import com.mastermind.dashboard.data.model.ModelUsage
import com.mastermind.dashboard.data.model.ProviderKind
import com.mastermind.dashboard.data.model.QuotaAccount
import com.mastermind.dashboard.data.model.QuotaSnapshot
import com.mastermind.dashboard.data.model.SnapshotStatus
import com.mastermind.dashboard.data.model.UsageCollector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

class UsageCollectionTest {
    private val zone = ZoneId.of("Asia/Shanghai")
    private val now = LocalDateTime.of(2026, 12, 26, 16, 0).atZone(zone).toInstant().toEpochMilli()
    private fun ts(day: Int, hour: Int, minute: Int): Long =
        LocalDateTime.of(2026, 12, day, hour, minute).atZone(zone).toInstant().toEpochMilli()

    private fun acc(id: String, kind: ProviderKind, label: String) = QuotaAccount(id = id, kind = kind, label = label)

    private fun snap(
        account: QuotaAccount,
        unit: String,
        fetchedAt: Long,
        ledger: List<LedgerEntry> = emptyList(),
        daily: List<DailyPoint> = emptyList(),
        modelUsage: List<ModelUsage> = emptyList(),
    ) = QuotaSnapshot(
        accountId = account.id,
        title = account.label,
        primary = MetricValue("0", unit, "余额"),
        status = SnapshotStatus.OK,
        fetchedAt = fetchedAt,
        lastSuccessAt = fetchedAt,
        ledger = ledger,
        daily = daily,
        modelUsage = modelUsage,
    )

    @Test
    fun collectsTotalsRecentAccount_andModelsFromTraeAndWorkBuddy() {
        val wb = acc("wb", ProviderKind.WORKBUDDY, "WorkBuddy 主号")
        val trae = acc("trae", ProviderKind.TRAE, "Trae 小号")
        val ds = acc("ds", ProviderKind.DEEPSEEK, "DeepSeek")
        val accounts = listOf(wb, trae, ds)

        val wbSnap = snap(
            wb, "积分", fetchedAt = ts(26, 15, 25),
            ledger = listOf(
                LedgerEntry("claude-sonnet-4.5", "30", false, ts(26, 15, 20), "来源 web", "积分"),
                LedgerEntry("claude-sonnet-4.5", "20", false, ts(26, 14, 0), null, "积分"),
                LedgerEntry("gpt-5", "15", false, ts(26, 13, 0), null, "积分"),
                LedgerEntry("模型调用消耗", "5", false, ts(25, 12, 0), null, "积分"),
                LedgerEntry("签到奖励", "100", true, ts(26, 9, 0), null, "积分"),
            ),
        )
        val traeSnap = snap(
            trae, "积分", fetchedAt = ts(26, 15, 55),
            ledger = listOf(
                LedgerEntry("模型消耗 · gemini-3-pro", "10", false, ts(26, 15, 50), null, "积分"),
                LedgerEntry("模型消耗 · gemini-3-pro", "10", false, ts(26, 15, 10), null, "积分"),
                LedgerEntry("模型消耗 · gemini-3-pro", "10", false, ts(26, 14, 30), null, "积分"),
                LedgerEntry("模型消耗 · gemini-3-pro", "10", false, ts(26, 14, 10), null, "积分"),
                LedgerEntry("模型消耗 · claude-sonnet-4.5", "10", false, ts(26, 13, 30), null, "积分"),
                LedgerEntry("每日签到", "50", true, ts(26, 8, 0), null, "积分"),
            ),
            modelUsage = listOf(
                ModelUsage("gemini-3-pro", "40", null, 4),
                ModelUsage("claude-sonnet-4.5", "10", null, 1),
            ),
        )
        val dsSnap = snap(
            ds, "¥", fetchedAt = ts(26, 15, 30),
            daily = listOf(
                DailyPoint(day = "2026-12-25", cost = "2.00", tokens = 900, calls = 2),
                DailyPoint(day = "2026-12-26", cost = "1.25", tokens = 1200, calls = 3),
            ),
            modelUsage = listOf(
                ModelUsage("deepseek-chat", "2.5", 5000, 2),
                ModelUsage("deepseek-reasoner", "0.75", 800, 1),
            ),
        )

        val result = UsageCollector.collect(
            accounts,
            mapOf(wb.id to wbSnap, trae.id to traeSnap, ds.id to dsSnap),
            now = now,
            zone = zone,
        )

        // 最近一次使用：Trae 15:50 的消耗流水
        val recent = result.recent
        assertNotNull(recent)
        assertEquals("Trae 小号", recent!!.title)
        assertTrue(recent.lastUsedLabel!!.startsWith("今天 15:50"))
        assertEquals("模型消耗 · gemini-3-pro", recent.lastUsedDetail)
        assertEquals("10 积分", recent.lastUsedAmount)

        // 合计消耗：DeepSeek 按日金额 ¥3.25；WorkBuddy 70 积分（含通用标题那笔）+ Trae 50 积分 = 120 积分
        assertEquals(0, result.totalMoney["¥"]!!.compareTo(BigDecimal("3.25")))
        assertEquals(0, result.totalCredits.compareTo(BigDecimal("120")))
        assertTrue(result.hasSpendData)
        assertEquals(3, result.accountSpends.size)

        val wbSummary = result.accountSpends.first { it.accountId == "wb" }
        assertEquals(0, wbSummary.credits.compareTo(BigDecimal("70")))
        assertEquals("claude-sonnet-4.5", wbSummary.lastUsedDetail)
        assertEquals(ts(26, 15, 20), wbSummary.lastUsedAt)

        val traeSummary = result.accountSpends.first { it.accountId == "trae" }
        assertEquals(0, traeSummary.credits.compareTo(BigDecimal("50")))

        val dsSummary = result.accountSpends.first { it.accountId == "ds" }
        assertEquals(0, dsSummary.money["¥"]!!.compareTo(BigDecimal("3.25")))
        assertEquals("今天（按日统计）", dsSummary.lastUsedLabel)
        assertTrue(dsSummary.lastUsedDetail!!.contains("3 次调用"))
        assertTrue(dsSummary.lastUsedDetail!!.contains("Tokens"))
        assertEquals("¥1.25", dsSummary.lastUsedAmount)
        assertTrue(dsSummary.lastUsedApprox)

        // 最爱模型：gemini-3-pro 4 次；claude-sonnet-4.5 = WB 流水 2 次 + Trae modelUsage 1 次 = 3 次
        val fav = result.favoriteModel
        assertNotNull(fav)
        assertEquals("gemini-3-pro", fav!!.name)
        assertEquals(4L, fav.calls)
        assertEquals(setOf("Trae 小号"), fav.accountTitles)
        val claude = result.topModels.first { it.name == "claude-sonnet-4.5" }
        assertEquals(3L, claude.calls)
        assertEquals(setOf("WorkBuddy 主号", "Trae 小号"), claude.accountTitles)
        // 通用标题「模型调用消耗」不进入模型排行
        assertTrue(result.topModels.none { it.name == "模型调用消耗" })
    }

    @Test
    fun ledgerlessAccount_fallsBackToDailyTotalsAndRecent() {
        val mimo = acc("mimo", ProviderKind.MIMO, "MiMo")
        val snap = snap(
            mimo, "¥", fetchedAt = ts(26, 12, 0),
            daily = listOf(
                DailyPoint(day = "2026-12-24", cost = "1.00"),
                DailyPoint(day = "2026-12-25", cost = "4.50", tokens = 300, calls = 2),
            ),
            modelUsage = listOf(ModelUsage("mimo-v2", "5.5", 1000, null)),
        )
        val result = UsageCollector.collect(listOf(mimo), mapOf(mimo.id to snap), now = now, zone = zone)

        assertEquals(0, result.totalMoney["¥"]!!.compareTo(BigDecimal("5.50")))
        assertTrue(result.accountSpends.single().hasSpend)
        val recent = result.recent!!
        assertEquals("MiMo", recent.title)
        assertEquals("12-25（按日统计）", recent.lastUsedLabel)
        assertEquals("¥4.50", recent.lastUsedAmount)
        assertNotNull(result.favoriteModel)
        assertEquals("mimo-v2", result.favoriteModel!!.name)
        assertEquals(0L, result.favoriteModel!!.calls)
        assertEquals(1000L, result.favoriteModel!!.tokens)
    }

    @Test
    fun noData_returnsEmptyCollection() {
        val acc = acc("qoder", ProviderKind.QODER, "Qoder")
        val snap = snap(acc, "积分", fetchedAt = ts(26, 12, 0))
        val result = UsageCollector.collect(listOf(acc), mapOf(acc.id to snap), now = now, zone = zone)
        assertNull(result.favoriteModel)
        assertNull(result.recent)
        assertTrue(result.accountSpends.isEmpty())
        assertFalse(result.hasSpendData)
        assertTrue(result.totalMoney.isEmpty())
        assertEquals(0, result.totalCredits.compareTo(BigDecimal.ZERO))
    }

    @Test
    fun todayExactLedger_precedesEarlierDaily() {
        val wb = acc("wb", ProviderKind.WORKBUDDY, "WB")
        val ds = acc("ds", ProviderKind.DEEPSEEK, "DS")
        val wbSnap = snap(
            wb, "积分", fetchedAt = ts(26, 15, 0),
            ledger = listOf(LedgerEntry("model-x", "3", false, ts(26, 14, 59), null, "积分")),
        )
        val dsSnap = snap(
            ds, "¥", fetchedAt = ts(26, 15, 30),
            daily = listOf(DailyPoint(day = LocalDate.of(2026, 12, 25).toString(), cost = "1.0", calls = 1)),
        )
        val result = UsageCollector.collect(listOf(wb, ds), mapOf(wb.id to wbSnap, ds.id to dsSnap), now = now, zone = zone)
        assertEquals("WB", result.recent!!.title)
    }
}
