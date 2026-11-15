package com.uconomy.data.ai

import com.uconomy.data.model.Bill
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** 一条「今天可能漏记了」的候选。 */
data class MissedCandidate(
    val category: String,
    val habit: SpendHabit,
    /** 今天该分类已有几笔（命中时恒为 0）。 */
    val todayCount: Int,
)

/**
 * 从「习惯档案 + 今日账单」里挑出该不该提醒。
 *
 * 纯函数，理由与 [HabitAnalyzer] 相同：漏记提醒一旦误报就是骚扰，
 * 判定逻辑必须能逐条断言，而不是交给模型自由发挥。
 *
 * 规则：
 * 1. 数据不足（有记录天数 < 7）→ 不提醒；
 * 2. 只考虑今天该分类**一笔都没有**的习惯；
 * 3. 多个候选取习惯强度最高（总条数最多）的一个，一次只提醒一件事。
 */
class MissedRecordPlanner(private val zone: ZoneId = ZoneId.systemDefault()) {

    fun pick(
        profile: HabitProfile,
        todayBills: List<Bill>,
        today: LocalDate,
    ): MissedCandidate? {
        if (!profile.hasEnoughData || profile.habits.isEmpty()) return null

        val todayCounts = todayBills
            .asSequence()
            .filter { !it.isIncome && it.status == Bill.STATUS_CONFIRMED }
            .filter { localDate(it.time) == today }
            .groupingBy { it.category }
            .eachCount()

        return profile.habits
            .filter { (todayCounts[it.category] ?: 0) == 0 }
            .maxByOrNull { it.totalCount }
            ?.let { MissedCandidate(category = it.category, habit = it, todayCount = 0) }
    }

    private fun localDate(millis: Long): LocalDate =
        Instant.ofEpochMilli(millis).atZone(zone).toLocalDate()
}
