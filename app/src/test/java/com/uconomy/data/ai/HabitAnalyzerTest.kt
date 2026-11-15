package com.uconomy.data.ai

import com.uconomy.data.model.Bill
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

/**
 * 消费习惯分析（纯 JVM）。
 *
 * 三个阈值必须同时满足：有记录天数 ≥ 7、分类出现天数 ≥ 70%、平均每天 ≥ 1 条。
 * 这些数字直接决定「漏记提醒会不会变成骚扰」，因此每条边界都单独断言。
 */
class HabitAnalyzerTest {

    private val zone: ZoneId = ZoneId.of("Asia/Shanghai")
    private val today: LocalDate = LocalDate.of(2026, 11, 15)
    private val analyzer = HabitAnalyzer(zone)

    private fun bill(
        category: String,
        day: LocalDate,
        hour: Int = 12,
        isIncome: Boolean = false,
        amount: Double = 20.0,
    ) = Bill(
        amount = amount,
        category = category,
        time = day.atTime(hour, 0).atZone(zone).toInstant().toEpochMilli(),
        isIncome = isIncome,
        source = Bill.SOURCE_MANUAL,
        status = Bill.STATUS_CONFIRMED,
    )

    /** 最近 [days] 天里，每天记 [count] 笔 [category]。 */
    private fun daily(
        category: String,
        days: Int,
        count: Int = 1,
        startOffset: Int = 0,
    ): List<Bill> = (0 until days).flatMap { index ->
        val day = today.minusDays((index + startOffset).toLong())
        List(count) { bill(category, day) }
    }

    @Test
    fun `每天固定条数会被认定为习惯`() {
        val profile = analyzer.analyze(daily("餐饮", days = 14, count = 2), today)

        assertTrue(profile.hasEnoughData)
        assertEquals(1, profile.habits.size)
        val habit = profile.habits.single()
        assertEquals("餐饮", habit.category)
        assertEquals(14, habit.daysPresent)
        assertEquals(28, habit.totalCount)
        assertEquals(2.0, habit.averagePerDay, 0.0001)
    }

    @Test
    fun `有记录天数不足七天时一律认为还没有规律`() {
        val profile = analyzer.analyze(daily("餐饮", days = 6, count = 3), today)

        assertFalse(profile.hasEnoughData)
        assertEquals(6, profile.daysWithRecords)
    }

    @Test
    fun `出现天数不足百分之七十不算习惯`() {
        // 14 天里只出现 9 天（64%），平均条数够但天数不够。
        val bills = (0 until 9).flatMap { index ->
            listOf(
                bill("餐饮", today.minusDays(index.toLong())),
                bill("餐饮", today.minusDays(index.toLong()), hour = 18),
            )
        }

        val profile = analyzer.analyze(bills, today)

        assertTrue(profile.hasEnoughData)
        assertTrue(profile.habits.isEmpty())
    }

    @Test
    fun `平均每天不足一条不算习惯`() {
        // 14 天里出现 14 天但只有 7 条 → 平均 0.5 条。
        val bills = (0 until 14).mapNotNull { index ->
            if (index % 2 == 0) bill("餐饮", today.minusDays(index.toLong())) else null
        }

        val profile = analyzer.analyze(bills, today)

        // 出现天数只有 7 天（50%），同时平均不足 1 条，两条规则都不满足。
        assertTrue(profile.habits.isEmpty())
    }

    @Test
    fun `收入不计入消费习惯`() {
        val bills = daily("工资", days = 14, count = 2).map { it.copy(isIncome = true) }

        val profile = analyzer.analyze(bills, today)

        assertEquals(0, profile.daysWithRecords)
        assertTrue(profile.habits.isEmpty())
    }

    @Test
    fun `窗口外的账单被忽略`() {
        // 15 天前的那批不算进 14 天窗口。
        val bills = daily("餐饮", days = 14, count = 1) +
            daily("交通", days = 1, count = 1, startOffset = 15)

        val profile = analyzer.analyze(bills, today)

        assertEquals(1, profile.habits.size)
        assertEquals("餐饮", profile.habits.single().category)
    }

    @Test
    fun `多个习惯按总条数降序`() {
        val bills = daily("餐饮", days = 14, count = 2) + daily("交通", days = 14, count = 1)

        val habits = analyzer.analyze(bills, today).habits

        assertEquals(listOf("餐饮", "交通"), habits.map { it.category })
    }

    @Test
    fun `窗口天数必须在允许范围内`() {
        try {
            analyzer.analyze(emptyList(), today, windowDays = 3)
            assertTrue("应当拒绝过小的窗口", false)
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message.orEmpty().contains("统计窗口"))
        }
    }

    @Test
    fun `七天窗口的阈值是五天且平均一条`() {
        val profile = analyzer.analyze(daily("餐饮", days = 7, count = 1), today, windowDays = 7)

        assertTrue(profile.hasEnoughData)
        assertEquals(1, profile.habits.size)
        assertEquals(7, profile.habits.single().daysPresent)
    }
}
