package com.uconomy.data.local.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * 分类表。
 *
 * - `name` 在同一收支方向内唯一（`(name, isIncome)` 唯一索引）；支出与收入可同名，
 *   因为两者的分类体系是独立的。
 * - `sortOrder` 控制 UI 展示顺序；预设分类按设计书给定的顺序写入 0..N。
 * - 用 id 而不是名称作为主键，`name` 只在“同一方向内唯一”这个范围内保持业务唯一。
 */
@Entity(
    tableName = "categories",
    indices = [
        Index(value = ["name", "isIncome"], unique = true),
        Index(value = ["isIncome", "sortOrder"]),
    ],
)
data class CategoryEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val name: String,
    val isIncome: Boolean,
    val isPreset: Boolean,
    val sortOrder: Int,
    val emoji: String,
)
