package com.uconomy.data.local.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * 账单表。
 *
 * 索引设计（对应设计书 3.4 的查询形状）：
 * - `(status, time)`：列表/日历/待归类三处查询都是「按 status 过滤 + 按 time 区间取」，
 *   复合索引可以让 SQLite 直接按 time 排序，避免临时表排序。
 * - `category`：分类改名/删除时需要按名称批量更新账单。
 * - `externalKey`（唯一）：通知去重键，全局唯一；SQLite 允许多个 NULL，正好满足「可空且唯一」。
 */
@Entity(
    tableName = "bills",
    indices = [
        Index(value = ["status", "time"]),
        Index(value = ["category", "isIncome"]),
        Index(value = ["externalKey"], unique = true),
    ],
)
data class BillEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val amount: Double,
    val category: String,
    val time: Long,
    val isIncome: Boolean,
    val note: String,
    val source: String,
    val status: String,
    val externalKey: String?,
    /** 通知来源：wechat / alipay；手动录入为 null（随 v3 迁移新增）。 */
    val appSource: String? = null,
)
