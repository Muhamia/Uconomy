package com.uconomy.data.ai

import com.uconomy.data.model.Bill
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.ceil

/** 一条被认定为「习惯」的支出分类。 */
data class SpendHabit(
    val category: String,
    /** 窗口内有多少天出现过该分类。 */
    val daysPresent: Int,
    val totalCount: Int,
    /** 总条数 ÷ 窗口天数。 */
    val averagePerDay: Double,
)

data class HabitProfile(
    val windowDays: Int,
    /** 窗口内至少记过一笔支出的天数。 */
    val daysWithRecords: Int,
    val habits: List<SpendHabit>,
) {
    /**
     * 少于 7 天有记录时一律认为「还没有规律」。
     *
     * 这是产品要求：新用户或断断续续记账的人不应该收到漏记提醒，
     * 否则会变成「你怎么没记」的骚扰。
     */
    val hasEnoughData: Boolean get() = daysWithRecords >= MIN_DAYS_WITH_RECORDS

    companion object {
        const val MIN_DAYS_WITH_RECORDS = 7
    }
}

/**
 * 从账单里算「消费习惯」。
 *
 * 纯函数（只依赖传入的账单与今天日期），可以完全在 JVM 上断言阈值与边界。
 *
 * 判定规则（与产品约定一致）：
 * 1. 只看支出、最近 [windowDays] 天；
 * 2. 出现该分类的天数 ≥ 窗口天数的 70%；
 * 3. 窗口内平均每天 ≥ 1 条。
 *
 * 三个条件同时满足才算习惯，宁缺毋滥。
 */
class HabitAnalyzer(private val zone: ZoneId = ZoneId.systemDefault()) {

    fun analyze(
        bills: List<Bill>,
        today: LocalDate,
        windowDays: Int = DEFAULT_WINDOW_DAYS,
    ): HabitProfile {
        require(windowDays in MIN_WINDOW_DAYS..MAX_WINDOW_DAYS) {
            "统计窗口必须在 $MIN_WINDOW_DAYS–$MAX_WINDOW_DAYS 天之间，实际为 $windowDays"
        }

        val start = today.minusDays((windowDays - 1).toLong())
        val inWindow = bills.filter { bill ->
            !bill.isIncome &&
                bill.status == Bill.STATUS_CONFIRMED &&
                localDate(bill.time) in start..today
        }

        val byCategory = inWindow.groupBy { it.category }
        val daysWithRecords = inWindow
            .map { localDate(it.time) }
            .toSet()
            .size

        val requiredDays = ceil(windowDays * HABIT_DAY_RATIO).toInt()
        val habits = byCategory.mapNotNull { (category, items) ->
            if (category.isBlank()) return@mapNotNull null
            val daysPresent = items.map { localDate(it.time) }.toSet().size
            val average = items.size.toDouble() / windowDays
            if (daysPresent < requiredDays || average < MIN_AVERAGE_PER_DAY) {
                return@mapNotNull null
            }
            SpendHabit(
                category = category,
                daysPresent = daysPresent,
                totalCount = items.size,
                averagePerDay = average,
            )
        }.sortedByDescending { it.totalCount }

        return HabitProfile(
            windowDays = windowDays,
            daysWithRecords = daysWithRecords,
            habits = habits,
        )
    }

    private fun localDate(millis: Long): LocalDate =
        Instant.ofEpochMilli(millis).atZone(zone).toLocalDate()

    companion object {
        const val DEFAULT_WINDOW_DAYS = 14
        const val MIN_WINDOW_DAYS = 7
        const val MAX_WINDOW_DAYS = 90

        /** 出现天数占窗口的比例。 */
        const val HABIT_DAY_RATIO = 0.7

        /** 窗口内平均每天至少几条。 */
        const val MIN_AVERAGE_PER_DAY = 1.0
    }
}
