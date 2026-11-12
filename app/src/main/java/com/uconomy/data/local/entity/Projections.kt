package com.uconomy.data.local.entity

/**
 * 统计用查询投影（不建表，只是 DAO 返回行的形状）。
 */

/** 区间内收入合计与支出合计。 */
data class SumRow(
    val income: Double,
    val expense: Double,
)

/** 按分类聚合后的金额。 */
data class CategoryAmountRow(
    val category: String,
    val amount: Double,
)

/** 趋势计算用的最细粒度原始数据：只需要时间、金额、方向。 */
data class TrendRow(
    val time: Long,
    val amount: Double,
    val isIncome: Boolean,
)
