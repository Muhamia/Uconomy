package com.uconomy.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import com.uconomy.data.local.entity.NotificationEventEntity
import kotlinx.coroutines.flow.Flow

/**
 * 通知事件数据访问。
 *
 * 约定与 [BillDao] 一致：状态值用参数传入，不写死在 SQL 里。
 */
@Dao
interface NotificationEventDao {

    @Insert
    suspend fun insert(entity: NotificationEventEntity): Long

    @Update
    suspend fun update(entity: NotificationEventEntity)

    @Query("SELECT * FROM notification_events WHERE id = :id")
    suspend fun byId(id: Long): NotificationEventEntity?

    /** 同一通知被更新时用它找到旧记录，实现「更新而非插入」。 */
    @Query("SELECT * FROM notification_events WHERE notificationKey = :notificationKey LIMIT 1")
    suspend fun byNotificationKey(notificationKey: String): NotificationEventEntity?

    @Query(
        """
        SELECT * FROM notification_events
        WHERE outcome = :outcome
        ORDER BY postedTime DESC, id DESC
        """,
    )
    fun observeByOutcome(outcome: String): Flow<List<NotificationEventEntity>>

    @Query(
        """
        SELECT COUNT(*) FROM notification_events
        WHERE postedTime >= :start AND postedTime < :end
        """,
    )
    fun observeCountBetween(start: Long, end: Long): Flow<Int>

    /**
     * 最近一条被捕获的通知时间：设置页用来显示“监听是否在工作”。
     *
     * 服务是否真的收到通知无法直接探测，只能看事件表有没有新样本；返回 null 表示从未捕获过。
     */
    @Query("SELECT MAX(postedTime) FROM notification_events")
    fun observeLatestPostedTime(): Flow<Long?>

    @Query("UPDATE notification_events SET outcome = :outcome WHERE id = :id")
    suspend fun updateOutcome(id: Long, outcome: String): Int

    /**
     * 清理较早的已处理记录，保留 [keepOutcome]（未处理的事件不能删，否则用户永远看不到）。
     */
    @Query("DELETE FROM notification_events WHERE outcome <> :keepOutcome AND postedTime < :cutoff")
    suspend fun deleteResolvedBefore(keepOutcome: String, cutoff: Long): Int
}
