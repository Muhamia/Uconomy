package com.uconomy.data.ai

import com.uconomy.data.model.Bill
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

/**
 * 漏记候选判定（纯 JVM）。
 *
 * 这个函数决定「今晚会不会收到一条提醒」，误报就是骚扰，所以每条规则单独断言。
 */
class MissedRecordPlannerTest {

    private val zone: ZoneId = ZoneId.of("Asia/Shanghai")
    private val today: LocalDate = LocalDate.of(2026, 11, 15)
    private val planner = MissedRecordPlanner(zone)
    private val analyzer = HabitAnalyzer(zone)

    private fun bill(
        category: String,
        day: LocalDate,
        isIncome: Boolean = false,
        status: String = Bill.STATUS_CONFIRMED,
    ) = Bill(
        amount = 20.0,
        category = category,
        time = day.atTime(12, 0).atZone(zone).toInstant().toEpochMilli(),
        isIncome = isIncome,
        source = Bill.SOURCE_MANUAL,
        status = status,
    )

    private fun profileOf(bills: List<Bill>) = analyzer.analyze(bills, today, windowDays = 14)

    private fun habitBills(category: String, days: Int = 14) =
        (0 until days).map { bill(category, today.minusDays(it.toLong())) }

    @Test
    fun `数据不足七天时永远不提醒`() {
        val bills = habitBills("餐饮", days = 6)
        val profile = profileOf(bills)

        assertNull(planner.pick(profile, emptyList(), today))
    }

    @Test
    fun `今天已经记过该分类则不提醒`() {
        val profile = profileOf(habitBills("餐饮"))

        val todayBills = listOf(bill("餐饮", today))
        assertNull(planner.pick(profile, todayBills, today))
    }

    @Test
    fun `今天一笔都没有时提醒最强习惯`() {
        val profile = profileOf(habitBills("餐饮"))

        val candidate = planner.pick(profile, emptyList(), today)

        assertEquals("餐饮", candidate?.category)
        assertEquals(0, candidate?.todayCount)
        assertEquals(14, candidate?.habit?.daysPresent)
    }

    @Test
    fun `多个候选按总条数取最强`() {
        val bills = (0 until 14).map { bill("餐饮", today.minusDays(it.toLong())) } +
            (0 until 14).flatMap { day ->
                listOf(
                    bill("交通", today.minusDays(day.toLong())),
                    bill("交通", today.minusDays(day.toLong())),
                )
            }
        val profile = profileOf(bills)

        val candidate = planner.pick(profile, emptyList(), today)

        assertEquals("交通", candidate?.category)
    }

    @Test
    fun `今天只有收入记录不算记过该支出分类`() {
        val profile = profileOf(habitBills("餐饮"))

        val candidate = planner.pick(profile, listOf(bill("餐饮", today, isIncome = true)), today)

        assertEquals("餐饮", candidate?.category)
    }

    @Test
    fun `待归类账单不计入今日已记`() {
        val profile = profileOf(habitBills("餐饮"))

        val pending = bill("餐饮", today, status = Bill.STATUS_PENDING)
        // pending 没有分类，这里用空分类模拟；无论哪种都不应该算「今天记过了」。
        val candidate = planner.pick(
            profile,
            listOf(pending.copy(category = "")),
            today,
        )

        assertEquals("餐饮", candidate?.category)
    }

    @Test
    fun `昨天的记录不影响今天判断`() {
        val profile = profileOf(habitBills("餐饮"))

        val candidate = planner.pick(
            profile,
            listOf(bill("餐饮", today.minusDays(1))),
            today,
        )

        assertEquals("餐饮", candidate?.category)
    }
}
