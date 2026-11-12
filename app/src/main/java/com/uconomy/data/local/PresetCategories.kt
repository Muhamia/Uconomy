package com.uconomy.data.local

/**
 * 首次启动写入的预设分类（与设计书给定的清单、顺序一致）。
 *
 * 支出 10 个、收入 6 个。支出与收入各有「其他」，它们互不冲突，
 * 因为分类名的唯一性只在同一收支方向内成立。
 */
internal object PresetCategories {

    val expense: List<String> = listOf(
        "餐饮", "日用", "交通", "购物", "居住",
        "娱乐", "医疗", "教育", "人情", "其他",
    )

    val income: List<String> = listOf(
        "工资", "奖金", "红包", "分红", "股票", "其他",
    )
}
