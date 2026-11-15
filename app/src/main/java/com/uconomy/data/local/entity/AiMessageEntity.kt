package com.uconomy.data.local.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * AI 对话消息表。
 *
 * 为什么不给 `sessionId` 建外键：删除会话需要同时删两张表，这里用事务保证，
 * 而外键会在 `insert` 顺序上引入额外约束（Room 默认不开启外键强制，声明了也不生效）。
 *
 * 索引 `(sessionId, createdAt)`：所有读取都按会话隔离并按时间正序，
 * **不存在**「跨会话取最近 N 条」的查询——多会话上下文绝不能互相污染。
 */
@Entity(
    tableName = "ai_messages",
    indices = [Index(value = ["sessionId", "createdAt"])],
)
data class AiMessageEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val sessionId: Long,
    val role: String,
    val content: String,
    val toolCallsJson: String?,
    val toolCallId: String?,
    val actionsJson: String?,
    val archived: Boolean,
    val createdAt: Long,
)
