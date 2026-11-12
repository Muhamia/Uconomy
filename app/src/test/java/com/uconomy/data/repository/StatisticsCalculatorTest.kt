package com.uconomy.data.repository

import com.uconomy.data.local.entity.TrendRow
import com.uconomy.data.model.Granularity
import com.uconomy.data.model.Range
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.OffsetDateTime
import java.time.ZoneId

/**
 * 折线图分桶测试（设计书 3.7 `trend`）：空桶补齐、自然桶对齐、升序、四舍五入。
 */
class StatisticsCalculatorTest {

    private val zone: ZoneId = ZoneId.of("Asia/Shanghai")

    private fun at(isoText: String): Long =
        OffsetDateTime.parse(isoText).toInstant().toEpochMilli()

    private fun expense(time: String, amount: Double) =
        TrendRow(time = at(time), amount = amount, isIncome = false)

    private fun income(time: String, amount: Double) =
        TrendRow(time = at(time), amount = amount, isIncome = true)

    @Test
    fun `按日分桶时补齐没有数据的日期并保持升序`() {
        val range = Range(
            at("2026-11-01T00:00:00+08:00"),
            at("2026-11-04T00:00:00+08:00"),
        )
        val rows = listOf(
            expense("2026-11-01T09:00:00+08:00", 10.0),
            income("2026-11-03T20:00:00+08:00", 20.0),
        )

        val points = StatisticsCalculator.trend(rows, range, Granularity.DAY, zone)

        assertEquals(3, points.size)
        assertEquals(at("2026-11-01T00:00:00+08:00"), points[0].periodStart)
        assertEquals(0.0, points[0].income, 0.0)
        assertEquals(10.0, points[0].expense, 0.0)

        // 11-02 没有数据，补 0
        assertEquals(at("2026-11-02T00:00:00+08:00"), points[1].periodStart)
        assertEquals(0.0, points[1].income, 0.0)
        assertEquals(0.0, points[1].expense, 0.0)

        assertEquals(at("2026-11-03T00:00:00+08:00"), points[2].periodStart)
        assertEquals(20.0, points[2].income, 0.0)
    }

    @Test
    fun `按周分桶时桶起点是周一且可能早于 range start`() {
        // 2026-11-02 是周一；区间从周三开始
        val range = Range(
            at("2026-11-04T00:00:00+08:00"),
            at("2026-11-10T00:00:00+08:00"),
        )
        val rows = listOf(
            expense("2026-11-04T12:00:00+08:00", 5.0),
            expense("2026-11-10T00:00:00+08:00", 999.0), // 落在 end 上，属于区间外
        )

        val points = StatisticsCalculator.trend(rows, range, Granularity.WEEK, zone)

        assertEquals(2, points.size)
        assertEquals(at("2026-11-02T00:00:00+08:00"), points[0].periodStart)
        assertEquals(5.0, points[0].expense, 0.0)
        assertEquals(0.0, points[0].income, 0.0)

        assertEquals(at("2026-11-09T00:00:00+08:00"), points[1].periodStart)
        assertEquals(0.0, points[1].expense, 0.0)
    }

    @Test
    fun `按月分桶时跨年也能正确对齐`() {
        val range = Range(
            at("2026-11-15T00:00:00+08:00"),
            at("2027-01-10T00:00:00+08:00"),
        )
        val rows = listOf(
            expense("2026-11-20T00:00:00+08:00", 100.0),
            income("2026-12-31T23:59:59+08:00", 300.0),
            expense("2027-01-05T00:00:00+08:00", 50.0),
        )

        val points = StatisticsCalculator.trend(rows, range, Granularity.MONTH, zone)

        assertEquals(3, points.size)
        assertEquals(at("2026-11-01T00:00:00+08:00"), points[0].periodStart)
        assertEquals(100.0, points[0].expense, 0.0)
        assertEquals(at("2026-12-01T00:00:00+08:00"), points[1].periodStart)
        assertEquals(300.0, points[1].income, 0.0)
        assertEquals(at("2027-01-01T00:00:00+08:00"), points[2].periodStart)
        assertEquals(50.0, points[2].expense, 0.0)
    }

    @Test
    fun `桶内金额四舍五入到两位小数`() {
        val range = Range(
            at("2026-11-01T00:00:00+08:00"),
            at("2026-11-02T00:00:00+08:00"),
        )
        val rows = listOf(
            expense("2026-11-01T09:00:00+08:00", 0.005),
            expense("2026-11-01T10:00:00+08:00", 0.005),
        )

        val points = StatisticsCalculator.trend(rows, range, Granularity.DAY, zone)

        assertEquals(1, points.size)
        assertEquals(0.01, points[0].expense, 0.0)
    }

    @Test
    fun `没有任何账单时仍然补齐全部桶`() {
        val range = Range(
            at("2026-11-01T00:00:00+08:00"),
            at("2026-11-04T00:00:00+08:00"),
        )

        val points = StatisticsCalculator.trend(emptyList(), range, Granularity.DAY, zone)

        assertEquals(3, points.size)
        assertEquals(true, points.all { it.income == 0.0 && it.expense == 0.0 })
    }

    @Test
    fun `区间外的行会被忽略`() {
        val range = Range(
            at("2026-11-01T00:00:00+08:00"),
            at("2026-11-02T00:00:00+08:00"),
        )
        val rows = listOf(expense("2026-12-25T10:00:00+08:00", 88.0))

        val points = StatisticsCalculator.trend(rows, range, Granularity.DAY, zone)

        assertEquals(1, points.size)
        assertEquals(0.0, points[0].expense, 0.0)
    }
}
