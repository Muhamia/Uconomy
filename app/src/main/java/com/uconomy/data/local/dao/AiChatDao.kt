package com.uconomy.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import com.uconomy.data.local.entity.AiMessageEntity
import com.uconomy.data.local.entity.AiSessionEntity
import kotlinx.coroutines.flow.Flow

/**
 * AI 会话与消息的读写。
 *
 * 两条纪律：
 * 1. 所有消息查询都必须带 `sessionId`——多会话的上下文绝不能串；
 * 2. 上下文只由 `activeMessagesOnce` 提供（`archived = 0`），
 *    UI 展示用 `messages`（含已归档，供「展开原文」）。
 */
@Dao
interface AiChatDao {

    // ---- 会话 ----

    @Query("SELECT * FROM ai_sessions ORDER BY lastMessageAt DESC, id DESC")
    fun sessions(): Flow<List<AiSessionEntity>>

    @Query("SELECT * FROM ai_sessions WHERE id = :id")
    suspend fun sessionById(id: Long): AiSessionEntity?

    @Insert
    suspend fun insertSession(session: AiSessionEntity): Long

    @Query("UPDATE ai_sessions SET title = :title WHERE id = :id")
    suspend fun renameSession(id: Long, title: String)

    /** 每写入一条消息就刷新一次，右侧列表靠它排序。 */
    @Query("UPDATE ai_sessions SET lastMessageAt = :at WHERE id = :id")
    suspend fun touchSession(id: Long, at: Long)

    @Query("UPDATE ai_sessions SET summary = :summary, summaryUpToMessageId = :upTo WHERE id = :id")
    suspend fun updateSummary(id: Long, summary: String, upTo: Long)

    @Query("DELETE FROM ai_sessions WHERE id = :id")
    suspend fun deleteSession(id: Long)

    @Query("DELETE FROM ai_messages WHERE sessionId = :sessionId")
    suspend fun deleteMessagesOfSession(sessionId: Long)

    // ---- 消息 ----

    /** UI 用：含已归档消息，按时间正序。 */
    @Query("SELECT * FROM ai_messages WHERE sessionId = :sessionId ORDER BY createdAt ASC, id ASC")
    fun messages(sessionId: Long): Flow<List<AiMessageEntity>>

    /** 上下文用：只取未归档消息。 */
    @Query(
        "SELECT * FROM ai_messages WHERE sessionId = :sessionId AND archived = 0 " +
            "ORDER BY createdAt ASC, id ASC",
    )
    suspend fun activeMessagesOnce(sessionId: Long): List<AiMessageEntity>

    /** 压缩用：取全部消息以确定「除最近 N 条外」的边界。 */
    @Query("SELECT * FROM ai_messages WHERE sessionId = :sessionId ORDER BY createdAt ASC, id ASC")
    suspend fun allMessagesOnce(sessionId: Long): List<AiMessageEntity>

    @Query("SELECT * FROM ai_messages WHERE id = :id")
    suspend fun messageById(id: Long): AiMessageEntity?

    @Insert
    suspend fun insertMessage(message: AiMessageEntity): Long

    /** 卡片状态变更后整段覆盖，避免逐字段更新出一堆专用 SQL。 */
    @Query("UPDATE ai_messages SET actionsJson = :json WHERE id = :id")
    suspend fun updateActions(id: Long, json: String?)

    @Query("UPDATE ai_messages SET archived = 1 WHERE sessionId = :sessionId AND id <= :upToId")
    suspend fun archiveUpTo(sessionId: Long, upToId: Long)

    @Query("SELECT COUNT(*) FROM ai_messages WHERE sessionId = :sessionId AND archived = 0")
    suspend fun activeCount(sessionId: Long): Int
}
