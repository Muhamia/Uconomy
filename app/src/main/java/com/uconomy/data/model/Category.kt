package com.uconomy.data.model

/**
 * 分类（领域模型），与设计书 3.1.2 一致。
 *
 * [isPreset] 为 true 时表示该分类由首次建库时播种写入：可以改名、换图标、删除，
 * 也可以在后续版本里通过迁移批量修正，但它不是「只读」标记。
 * [sortOrder] 小的在前；预设分类顺序固定，自定义分类追加在预设分类之后。
 */
data class Category(
    val id: Long = 0,
    val name: String,
    val isIncome: Boolean,
    val isPreset: Boolean,
    val sortOrder: Int = 0,
    val emoji: String,
) {
    companion object {
        /** 保留名称，禁止用户创建；分类被删除后账单的归属即表现为该名称（由 UI 展示）。 */
        const val RESERVED_NAME = "未归类"

        /** 名称去首尾空格后的长度范围。 */
        const val NAME_MIN_LENGTH = 1
        const val NAME_MAX_LENGTH = 10

        /** emoji 去首尾空格后按 Unicode code point 计的长度范围（单个 emoji 或 emoji + 变体选择符）。 */
        const val EMOJI_MIN_LENGTH = 1
        const val EMOJI_MAX_LENGTH = 2
    }
}
