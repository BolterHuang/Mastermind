package com.mastermind.dashboard

import com.mastermind.dashboard.data.model.QuotaSnapshot
import com.mastermind.dashboard.data.remote.AppJson
import com.mastermind.dashboard.data.remote.parseJsonObjectOrNull
import com.mastermind.dashboard.data.remote.provider.TraeParser
import com.mastermind.dashboard.data.remote.provider.WorkBuddyParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LedgerParserUnitTest {

    @Test
    fun workBuddyRequestUsage_parsesExpensesAndRefunds() {
        val root = """
            {
              "code": 0,
              "data": {
                "data": [
                  {"credit": 12.5, "model": "kimi-k3", "client": "web", "requestTime": "2026-12-20 10:15:30", "inputTrunc": "帮我改代码"},
                  {"credit": 0, "model": "free-model", "requestTime": "2026-12-20 11:00:00"},
                  {"credit": -5, "model": "退款回补", "requestTime": "2026-12-21 09:00:00"}
                ],
                "total": 3
              }
            }
        """.trimIndent().parseJsonObjectOrNull()!!

        val list = WorkBuddyParser.parseRequestUsage(root)
        assertEquals(2, list.size)
        val expense = list.first { !it.isIncome }
        assertEquals("12.5", expense.amount)
        assertEquals("kimi-k3", expense.title)
        assertFalse(expense.isIncome)
        val income = list.first { it.isIncome }
        assertEquals("5", income.amount)
        assertTrue(income.isIncome)
    }

    @Test
    fun workBuddyRequestUsage_flatDataArrayAlsoWorks() {
        val root = """{"code":0,"data":[{"credit":"2.75","model":"m1","requestTime":1766400000}]}""".trimIndent()
            .parseJsonObjectOrNull()!!
        val list = WorkBuddyParser.parseRequestUsage(root)
        assertEquals(1, list.size)
        assertEquals("2.75", list[0].amount)
        assertEquals(1766400000L * 1000L, list[0].timestampMs)
    }

    @Test
    fun workBuddyDailyUsage_parsesDailyCost() {
        val root = """
            {"code":0,"data":{"data":[{"date":"2026-12-24","credit":18.25},{"date":"2026-12-25","credit":"3"}]}}
        """.trimIndent().parseJsonObjectOrNull()!!
        val daily = WorkBuddyParser.parseDailyUsage(root)
        assertEquals(2, daily.size)
        assertEquals("2026-12-24", daily[0].day)
        assertEquals("18.25", daily[0].cost)
        assertEquals("3", daily[1].cost)
    }

    @Test
    fun traeSessionUsage_parsesCreditsFloatAndSecondsTimestamp() {
        val root = """
            {
              "code": 0,
              "total": 1,
              "user_usage_group_by_sessions": [
                {
                  "session_id": "s1",
                  "usage_time": 1766400000,
                  "credits_float": 4.5,
                  "model_name": "claude-4",
                  "mode": "auto",
                  "user_input_preview": "重构模块",
                  "usage_group_details": [{"model_display_name": "claude-4", "credits_float": 4.5}]
                }
              ]
            }
        """.trimIndent().parseJsonObjectOrNull()!!
        val list = TraeParser.parseSessionUsage(root)
        assertEquals(1, list.size)
        assertEquals("4.5", list[0].amount)
        assertFalse(list[0].isIncome)
        assertEquals("模型消耗 · claude-4", list[0].title)
        assertEquals(1766400000L * 1000L, list[0].timestampMs)
        assertTrue(list[0].subtitle!!.contains("auto"))
    }

    @Test
    fun traeCreditGrants_parsesIncomeRecords() {
        val root = """
            {
              "records": [
                {"name": "签到权益包", "granted_at_ms": 1766400000000, "quota_credits": 200, "remaining_credits": 80, "display_category": "签到"}
              ]
            }
        """.trimIndent().parseJsonObjectOrNull()!!
        val list = TraeParser.parseCreditGrants(root)
        assertEquals(1, list.size)
        assertTrue(list[0].isIncome)
        assertEquals("200", list[0].amount)
        assertEquals("签到权益包", list[0].title)
        assertEquals(1766400000000L, list[0].timestampMs)
    }

    @Test
    fun quotaSnapshot_oldJsonWithoutLedgerStillDecodes() {
        val json = """
            {"accountId":"a1","title":"测试","status":"OK","fetchedAt":1000,"lastSuccessAt":1000}
        """.trimIndent()
        val snap = AppJson.decodeFromString(QuotaSnapshot.serializer(), json)
        assertEquals("a1", snap.accountId)
        assertTrue(snap.ledger.isEmpty())
    }
}
