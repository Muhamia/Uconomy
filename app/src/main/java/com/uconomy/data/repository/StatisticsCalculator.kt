package com.uconomy.data.repository

import com.uconomy.data.local.entity.TrendRow
import com.uconomy.data.model.Granularity
import com.uconomy.data.model.Money
import com.uconomy.data.model.Point
import com.uconomy.data.model.Range
import com.uconomy.data.model.monthOf
import com.uconomy.data.model.startOfDay
import com.uconomy.data.model.toLocalDate
import com.uconomy.data.model.weekOf
import java.time.Instant
import java.time.ZoneId

/**
 * 折线图分桶计算（设计书 3.7 `trend`）。
 *
 * 为什么在 Kotlin 侧分桶而不是 SQL：
 * - SQLite 的日期函数基于 UTC/本地字符串，无法正确表达“周一为周首”和夏令时；
 * - 纯函数便于用固定时区做单元测试，结果与运行环境无关。
 *
 * 规则：
 * - 桶按自然日 / 自然周（周一起）/ 自然月对齐，`periodStart` 是自然桶起点，**可能早于 `range.start`**；
 * - 只累加落在 `[range.start, range.end)` 内的账单，因此首尾桶可能不完整；
 * - 返回所有与 `Range` 有交集的桶，没有数据的桶补 0，按时间升序；
 * - 金额四舍五入到两位小数。
 */
internal object StatisticsCalculator {

    fun trend(
        rows: List<TrendRow>,
        range: Range,
        granularity: Granularity,
        zone: ZoneId,
    ): List<Point> {
        val bucketStarts = bucketStarts(range, granularity, zone)
        if (bucketStarts.isEmpty()) return emptyList()

        val indexOfBucket = HashMap<Long, Int>(bucketStarts.size * 2)
        bucketStarts.forEachIndexed { index, start -> indexOfBucket[start] = index }

        val income = DoubleArray(bucketStarts.size)
        val expense = DoubleArray(bucketStarts.size)

        for (row in rows) {
            // rows 理论上已在 SQL 中按区间过滤，这里再兜一次底，保证“只累加落在 Range 内”的契约。
            if (!range.contains(row.time)) continue
            val bucket = bucketStartOf(row.time, granularity, zone)
            val index = indexOfBucket[bucket] ?: continue
            if (row.isIncome) income[index] += row.amount else expense[index] += row.amount
        }

        return bucketStarts.mapIndexed { index, start ->
            Point(
                periodStart = start,
                income = Money.roundToCents(income[index]),
                expense = Money.roundToCents(expense[index]),
            )
        }
    }

    /** 依次列出与 [range] 有交集的所有自然桶起点（升序）。 */
    private fun bucketStarts(range: Range, granularity: Granularity, zone: ZoneId): List<Long> {
        val starts = ArrayList<Long>()
        var current = bucketStartOf(range.start, granularity, zone)
        while (current < range.end) {
            starts += current
            current = nextBucketStart(current, granularity, zone)
        }
        return starts
    }

    /** 某个时刻所属的自然桶起点。 */
    private fun bucketStartOf(millis: Long, granularity: Granularity, zone: ZoneId): Long =
        when (granularity) {
            Granularity.DAY -> startOfDay(toLocalDate(millis, zone), zone)
            Granularity.WEEK -> weekOf(millis, zone).start
            Granularity.MONTH -> monthOf(millis, zone).start
        }

    /**
     * 下一个桶起点。
     *
     * 用 `ZonedDateTime.plusXxx` 而不是 `+ 86400_000L`：跨夏令时切换时，
     * 一天不一定是 24 小时，按本地日历推进才能让每个桶仍从 00:00 开始。
     */
    private fun nextBucketStart(start: Long, granularity: Granularity, zone: ZoneId): Long {
        val zoned = Instant.ofEpochMilli(start).atZone(zone)
        val next = when (granularity) {
            Granularity.DAY -> zoned.plusDays(1)
            Granularity.WEEK -> zoned.plusWeeks(1)
            Granularity.MONTH -> zoned.plusMonths(1)
        }
        return next.toInstant().toEpochMilli()
    }
}
