package com.uconomy.data.model

/**
 * 时间区间，语义为**左闭右开** `[start, end)`（设计书 3.2）。
 *
 * @param start 区间起点（毫秒时间戳，含）
 * @param end 区间终点（毫秒时间戳，不含）
 *
 * 约束：`start < end`，否则构造即抛 [IllegalArgumentException]。
 */
data class Range(
    val start: Long,
    val end: Long,
) {
    init {
        require(start < end) { "Range 要求 start < end，实际为 start=$start, end=$end" }
    }

    /** 判断某个时间戳是否落在本区间内（左闭右开）。 */
    operator fun contains(millis: Long): Boolean = millis >= start && millis < end
}
