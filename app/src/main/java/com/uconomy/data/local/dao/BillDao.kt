package com.uconomy.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import com.uconomy.data.local.entity.BillEntity
import com.uconomy.data.local.entity.CategoryAmountRow
import com.uconomy.data.local.entity.SumRow
import com.uconomy.data.local.entity.TrendRow
import kotlinx.coroutines.flow.Flow

/**
 * 账单数据访问。
 *
 * 约定：
 * - 状态值一律用**参数**传入（而不是在 SQL 里写死 `'confirmed'`），
 *   避免 SQL 里的魔法字符串与 [com.uconomy.data.model.Bill] 常量不同步。
 * - 列表查询返回 [Flow]，由 Room 的 InvalidationTracker 在表变化时自动重新查询。
 * - 所有区间条件都是左闭右开：`time >= :start AND time < :end`。
 */
@Dao
interface BillDao {

    @Insert
    suspend fun insert(entity: BillEntity): Long

    @Update
    suspend fun update(entity: BillEntity)

    @Query("DELETE FROM bills WHERE id = :id")
    suspend fun deleteById(id: Long): Int

    @Query("SELECT * FROM bills WHERE id = :id")
    suspend fun byId(id: Long): BillEntity?

    @Query("SELECT * FROM bills WHERE externalKey = :externalKey LIMIT 1")
    suspend fun byExternalKey(externalKey: String): BillEntity?

    /** 某区间内、指定状态的账单流（设计书 3.4「某区间账单」）。 */
    @Query(
        """
        SELECT * FROM bills
        WHERE status = :status AND time >= :start AND time < :end
        ORDER BY time DESC, id DESC
        """,
    )
    fun observeBetween(status: String, start: Long, end: Long): Flow<List<BillEntity>>

    /** 待归类账单流（设计书 3.4「待归类」）。 */
    @Query("SELECT * FROM bills WHERE status = :status ORDER BY time DESC, id DESC")
    fun observeByStatus(status: String): Flow<List<BillEntity>>

    /** 同一方向下按分类批量更新账单（分类改名）。 */
    @Query(
        """
        UPDATE bills SET category = :newName
        WHERE category = :oldName AND isIncome = :isIncome
        """,
    )
    suspend fun renameCategoryRefs(oldName: String, newName: String, isIncome: Boolean): Int

    /**
     * 分类被删除时，把引用它的账单退回待归类，避免出现“指向不存在分类”的脏数据。
     * 这与设计书「删除后账单退回待归类」一致。
     */
    @Query(
        """
        UPDATE bills SET category = '', status = :pendingStatus
        WHERE category = :name AND isIncome = :isIncome
        """,
    )
    suspend fun detachCategory(name: String, isIncome: Boolean, pendingStatus: String): Int

    /** 手动归类：只允许操作待归类的账单，已确认账单不会被覆盖（幂等、防越权改历史）。 */
    @Query(
        """
        UPDATE bills SET category = :category, status = :confirmedStatus
        WHERE id = :id AND status = :pendingStatus
        """,
    )
    suspend fun confirmPending(
        id: Long,
        category: String,
        confirmedStatus: String,
        pendingStatus: String,
    ): Int

    /**
     * 撤销归类：把已确认条目退回待分类（分类清空）。
     *
     * 只允许 confirmed → pending，已经是 pending 的条目不会被重复处理（幂等）。
     */
    @Query(
        """
        UPDATE bills SET category = '', status = :pendingStatus
        WHERE id = :id AND status = :confirmedStatus
        """,
    )
    suspend fun revertToPending(
        id: Long,
        confirmedStatus: String,
        pendingStatus: String,
    ): Int

    // -----------------------------------------------------------------------
    // 统计查询：聚合下推到 SQLite，Kotlin 侧只做四舍五入与排序
    // -----------------------------------------------------------------------

    @Query(
        """
        SELECT
            COALESCE(SUM(CASE WHEN isIncome = 1 THEN amount ELSE 0 END), 0) AS income,
            COALESCE(SUM(CASE WHEN isIncome = 0 THEN amount ELSE 0 END), 0) AS expense
        FROM bills
        WHERE status = :status AND time >= :start AND time < :end
        """,
    )
    suspend fun sumBetween(status: String, start: Long, end: Long): SumRow

    @Query(
        """
        SELECT category, SUM(amount) AS amount
        FROM bills
        WHERE status = :status AND time >= :start AND time < :end
          AND isIncome = :isIncome AND category <> ''
        GROUP BY category
        """,
    )
    suspend fun amountsByCategory(
        status: String,
        start: Long,
        end: Long,
        isIncome: Boolean,
    ): List<CategoryAmountRow>

    /**
     * 趋势的原始数据。分桶放在 Kotlin 侧做（见 `StatisticsCalculator`）：
     * SQLite 的日期函数受时区与版本影响，无法正确处理夏令时与“周一为周首”，
     * 用 java.time 分桶既正确又可单测。
     */
    @Query(
        """
        SELECT time, amount, isIncome FROM bills
        WHERE status = :status AND time >= :start AND time < :end
        ORDER BY time ASC
        """,
    )
    suspend fun rowsForTrend(status: String, start: Long, end: Long): List<TrendRow>
}
