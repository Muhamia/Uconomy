package com.uconomy.data.local

/**
 * 首次启动写入的预设分类（基于设计书清单，末位分类按产品要求调整）。
 *
 * 支出 10 个、收入 6 个。支出末位为「快递」、收入末位为「兼职」，
 * 需要更细的归类时由用户自行新增自定义分类。
 */
internal object PresetCategories {

    /** 名称 → emoji，顺序即 `sortOrder`。 */
    val expense: List<Pair<String, String>> = listOf(
        "餐饮" to "🍜",
        "日用" to "🧴",
        "交通" to "🚌",
        "购物" to "🛍️",
        "居住" to "🏠",
        "娱乐" to "🎮",
        "医疗" to "💊",
        "教育" to "📚",
        "人情" to "🎀",
        "快递" to "📦",
    )

    val income: List<Pair<String, String>> = listOf(
        "工资" to "💼",
        "奖金" to "🎁",
        "红包" to "🧧",
        "分红" to "📈",
        "股票" to "📊",
        "兼职" to "💪",
    )
}
