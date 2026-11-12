package com.uconomy.data.model

/**
 * 折线图的统计粒度（设计书 3.7）。
 *
 * - [DAY]：按自然日分桶
 * - [WEEK]：按自然周分桶（**周一为一周起点**）
 * - [MONTH]：按自然月分桶
 */
enum class Granularity {
    DAY,
    WEEK,
    MONTH,
}
