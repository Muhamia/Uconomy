package com.uconomy.data.model

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters

/*
 * 设计书 3.2：为 UI 与后续 AI 提供统一的区间构造。
 *
 * 约定：
 * - 一周从**周一**开始。
 * - 月、年按自然月/自然年划分。
 * - 时区默认使用**系统时区**；带 [ZoneId] 参数的重载仅供内部与测试使用。
 * - anchor 可以是所在周期内的任意时刻，返回包含该时刻的完整自然周期。
 * - 所有区间均为左闭右开 `[start, end)`。
 */

/**
 * 返回 [anchorMillis] 所在自然周（周一 00:00 至下周一 00:00）。
 */
fun weekOf(anchorMillis: Long): Range = weekOf(anchorMillis, ZoneId.systemDefault())

/**
 * 返回 [anchorMillis] 所在自然月。
 */
fun monthOf(anchorMillis: Long): Range = monthOf(anchorMillis, ZoneId.systemDefault())

/**
 * 返回 [anchorMillis] 所在自然年。
 */
fun yearOf(anchorMillis: Long): Range = yearOf(anchorMillis, ZoneId.systemDefault())

/**
 * “某一天”对应的 `[当天 00:00, 次日 00:00)`，供首页「今日」统计与账单页日历选中日使用。
 *
 * 设计书 2.9 第 1 项：该函数属于前端依赖的公开契约。
 */
fun dayOf(anchorMillis: Long): Range = dayOf(anchorMillis, ZoneId.systemDefault())

/**
 * 包含今天在内的最近 [n] 个自然日：
 * `[今天 00:00 往前推 (n-1) 天, 明天 00:00)`。
 *
 * @param n 必须大于 0
 * @param now 当前时间，默认取系统时钟；测试可显式传入
 */
fun pastDays(n: Int, now: Long = System.currentTimeMillis()): Range =
    pastDays(n, now, ZoneId.systemDefault())

// ---------------------------------------------------------------------------
// 内部实现：显式传入时区，便于用固定时区做单元测试（不受运行环境时区影响）
// ---------------------------------------------------------------------------

internal fun weekOf(anchorMillis: Long, zone: ZoneId): Range {
    val date = toLocalDate(anchorMillis, zone)
    val monday = date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
    return Range(startOfDay(monday, zone), startOfDay(monday.plusWeeks(1), zone))
}

internal fun monthOf(anchorMillis: Long, zone: ZoneId): Range {
    val firstDay = toLocalDate(anchorMillis, zone).withDayOfMonth(1)
    return Range(startOfDay(firstDay, zone), startOfDay(firstDay.plusMonths(1), zone))
}

internal fun yearOf(anchorMillis: Long, zone: ZoneId): Range {
    val firstDay = toLocalDate(anchorMillis, zone).withDayOfYear(1)
    return Range(startOfDay(firstDay, zone), startOfDay(firstDay.plusYears(1), zone))
}

internal fun pastDays(n: Int, now: Long, zone: ZoneId): Range {
    require(n > 0) { "pastDays 的 n 必须大于 0，实际为 $n" }
    val today = toLocalDate(now, zone)
    val firstDay = today.minusDays((n - 1).toLong())
    return Range(startOfDay(firstDay, zone), startOfDay(today.plusDays(1), zone))
}

/**
 * “某一天”对应的 `[当天 00:00, 次日 00:00)`。
 *
 * 带 [ZoneId] 的重载仅供内部与测试使用；对外契约是上面的 `dayOf(anchorMillis)`。
 */
internal fun dayOf(dayMillis: Long, zone: ZoneId): Range {
    val date = toLocalDate(dayMillis, zone)
    return Range(startOfDay(date, zone), startOfDay(date.plusDays(1), zone))
}

internal fun toLocalDate(millis: Long, zone: ZoneId): LocalDate =
    Instant.ofEpochMilli(millis).atZone(zone).toLocalDate()

/**
 * 某自然日的起点毫秒值。
 *
 * 用 `atStartOfDay(zone)` 而不是“当天 00:00 + 固定 24 小时”，
 * 这样在有夏令时的时区里也不会偏移一小时。
 */
internal fun startOfDay(date: LocalDate, zone: ZoneId): Long =
    date.atStartOfDay(zone).toInstant().toEpochMilli()
