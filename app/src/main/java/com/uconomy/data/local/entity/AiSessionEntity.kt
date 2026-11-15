package com.uconomy.data.local.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * AI 会话表。
 *
 * 索引 `lastMessageAt`：右侧会话列表永远按「最近说话」倒序，这条索引让排序不需要临时表。
 */
@Entity(
    tableName = "ai_sessions",
    indices = [Index(value = ["lastMessageAt"])],
)
data class AiSessionEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val title: String,
    val summary: String,
    val summaryUpToMessageId: Long,
    val createdAt: Long,
    val lastMessageAt: Long,
)
