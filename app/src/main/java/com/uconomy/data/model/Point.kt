package com.uconomy.data.model

/**
 * 折线图的时间桶（设计书 3.1.3）。
 *
 * @param periodStart 该时间桶的**自然桶起点**，可能早于查询区间的 start（首桶可能不完整）
 * @param income 落在查询区间内的收入合计
 * @param expense 落在查询区间内的支出合计
 */
data class Point(
    val periodStart: Long,
    val income: Double,
    val expense: Double,
)
