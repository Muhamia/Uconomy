package com.uconomy.data.model

/**
 * 区间收入/支出合计（设计书 3.1.3）。
 *
 * [balance] 为结余，仅由后端提供；它不是消费分类，因此**不会**出现在
 * `categoryAmount` 的饼图结果中。
 */
data class Summary(
    val income: Double,
    val expense: Double,
) {
    val balance: Double get() = income - expense
}
