package com.uconomy.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import com.uconomy.data.local.entity.CategoryEntity
import kotlinx.coroutines.flow.Flow

/**
 * 分类数据访问。
 *
 * 排序规则统一为 `sortOrder ASC, id ASC`：
 * 预设分类按设计书给定的顺序排在前面，用户新增分类追加在后。
 */
@Dao
interface CategoryDao {

    @Insert
    suspend fun insert(entity: CategoryEntity): Long

    @Update
    suspend fun update(entity: CategoryEntity)

    @Query("DELETE FROM categories WHERE id = :id")
    suspend fun deleteById(id: Long): Int

    @Query("SELECT * FROM categories WHERE id = :id")
    suspend fun byId(id: Long): CategoryEntity?

    /** 同一收支方向内按名称查找（名称唯一性只在该方向内成立）。 */
    @Query("SELECT * FROM categories WHERE name = :name AND isIncome = :isIncome LIMIT 1")
    suspend fun byName(name: String, isIncome: Boolean): CategoryEntity?

    /** 改名时的重名检查：排除自身。 */
    @Query(
        """
        SELECT COUNT(*) FROM categories
        WHERE name = :name AND isIncome = :isIncome AND id <> :excludeId
        """,
    )
    suspend fun countByName(name: String, isIncome: Boolean, excludeId: Long): Int

    @Query("SELECT COALESCE(MAX(sortOrder), -1) FROM categories WHERE isIncome = :isIncome")
    suspend fun maxSortOrder(isIncome: Boolean): Int

    @Query("SELECT * FROM categories WHERE isIncome = :isIncome ORDER BY sortOrder ASC, id ASC")
    fun observe(isIncome: Boolean): Flow<List<CategoryEntity>>

    @Query("SELECT * FROM categories WHERE isIncome = :isIncome ORDER BY sortOrder ASC, id ASC")
    suspend fun list(isIncome: Boolean): List<CategoryEntity>
}
