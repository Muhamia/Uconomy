package com.uconomy.data.repository

import android.content.Context
import android.database.sqlite.SQLiteConstraintException
import androidx.room.withTransaction
import com.uconomy.data.local.UconomyDatabase
import com.uconomy.data.local.entity.CategoryEntity
import com.uconomy.data.local.toDomain
import com.uconomy.data.local.toEntity
import com.uconomy.data.model.Bill
import com.uconomy.data.model.Category
import com.uconomy.data.model.Granularity
import com.uconomy.data.model.Money
import com.uconomy.data.model.Point
import com.uconomy.data.model.Range
import com.uconomy.data.model.Summary
import com.uconomy.data.model.UconomyException
import com.uconomy.data.model.dayOf
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.time.ZoneId

/**
 * 记账后端门面（设计书第 3 章）：UI 只调用这里的方法，不直接接触 Room。
 *
 * 设计要点：
 * - **签名与设计书逐字一致**。额外的 [zone] 只是构造参数（默认系统时区），
 *   不改变任何公开函数的形状，便于用固定时区写确定性测试。
 * - **读用 Flow，写用 suspend**：写操作完成后 Room 会自动通知相关 Flow 重新发射，
 *   UI 无需手动刷新（设计书 3.4）。
 * - **多表同步放在同一事务**：分类改名/删除会同时动 `categories` 与 `bills`，
 *   用 [withTransaction] 保证“要么都成功，要么都回滚”，不会出现账单指向不存在分类的中间态。
 * - **业务异常**统一抛 [UconomyException] 的子类，由 UI 捕获提示（设计书 3.3）。
 *
 * 通过 [create] 获取实例（应用内建议做成单例，见 `AppContainer`）。
 */
class LedgerRepository internal constructor(
    private val database: UconomyDatabase,
    private val zone: ZoneId = ZoneId.systemDefault(),
) {

    private val billDao = database.billDao()
    private val categoryDao = database.categoryDao()

    // -----------------------------------------------------------------------
    // 3.4 查询
    // -----------------------------------------------------------------------

    /** 区间内已确认条目，按 time 倒序（时间相同按 id 倒序），数据变化时自动重发。 */
    fun billsBetween(range: Range): Flow<List<Bill>> =
        billDao.observeBetween(Bill.STATUS_CONFIRMED, range.start, range.end)
            .map { entities -> entities.map { it.toDomain() } }

    /** 当天已确认条目，按 time 倒序。 */
    fun billsOfDay(dayMillis: Long): Flow<List<Bill>> = billsBetween(dayOf(dayMillis, zone))

    /** 待归类/未归类条目，按 time 倒序；`pending` 条目只能从这里拿到。 */
    fun pendingBills(): Flow<List<Bill>> =
        billDao.observeByStatus(Bill.STATUS_PENDING)
            .map { entities -> entities.map { it.toDomain() } }

    /** 按 id 查询单条账单，不存在返回 null。 */
    suspend fun billById(id: Long): Bill? = billDao.byId(id)?.toDomain()

    // -----------------------------------------------------------------------
    // 3.3 增、删、改
    // -----------------------------------------------------------------------

    /**
     * 新增账单，返回新条目 id。
     *
     * 若 `externalKey` 已存在则**不新增**，直接返回已有条目的 id（通知重复读取时去重）。
     */
    suspend fun add(bill: Bill): Long {
        val normalized = BillValidator.normalize(bill)
        BillValidator.validateForAdd(normalized)

        // 去重优先于分类校验：通知重复推送时，即使分类后来被改名，也应安静地返回旧 id。
        normalized.externalKey?.let { key ->
            billDao.byExternalKey(key)?.let { return it.id }
        }
        ensureCategoryExists(normalized)

        return try {
            billDao.insert(normalized.toEntity())
        } catch (constraint: SQLiteConstraintException) {
            // 并发写入同一 externalKey：唯一索引兜底，把冲突转成“幂等返回已有 id”。
            normalized.externalKey?.let { key ->
                billDao.byExternalKey(key)?.let { return it.id }
            }
            throw constraint
        }
    }

    /** 按 id 覆盖更新，校验规则与 [add] 相同；id 必须已存在。 */
    suspend fun update(bill: Bill) {
        val normalized = BillValidator.normalize(bill)
        BillValidator.validateForUpdate(normalized)

        if (billDao.byId(normalized.id) == null) {
            throw UconomyException.NotFound("账单不存在：id=${normalized.id}")
        }
        ensureCategoryExists(normalized)

        normalized.externalKey?.let { key ->
            val occupied = billDao.byExternalKey(key)
            if (occupied != null && occupied.id != normalized.id) {
                throw UconomyException.InvalidArgument("externalKey「$key」已被账单 ${occupied.id} 占用")
            }
        }

        try {
            billDao.update(normalized.toEntity())
        } catch (constraint: SQLiteConstraintException) {
            throw UconomyException.InvalidArgument("externalKey「${normalized.externalKey}」已被其他账单占用")
        }
    }

    /** 删除账单；id 不存在时抛异常。 */
    suspend fun delete(id: Long) {
        if (billDao.deleteById(id) == 0) {
            throw UconomyException.NotFound("账单不存在：id=$id")
        }
    }

    // -----------------------------------------------------------------------
    // 3.5 归类
    // -----------------------------------------------------------------------

    /**
     * 把待归类条目改为已确认并写入分类。
     *
     * 幂等：对已确认条目调用不会做任何修改；分类必须存在且收支方向与条目一致。
     */
    suspend fun confirmBill(id: Long, category: String) {
        val existing = billDao.byId(id)
            ?: throw UconomyException.NotFound("账单不存在：id=$id")
        if (existing.status == Bill.STATUS_CONFIRMED) return

        val categoryEntity = categoryDao.byName(category, existing.isIncome)
            ?: throw UconomyException.InvalidArgument(
                "分类「$category」不存在，或与账单的收支方向（isIncome=${existing.isIncome}）不匹配",
            )

        billDao.confirmPending(
            id = id,
            category = categoryEntity.name,
            confirmedStatus = Bill.STATUS_CONFIRMED,
            pendingStatus = Bill.STATUS_PENDING,
        )
    }

    // -----------------------------------------------------------------------
    // 3.6 分类管理
    // -----------------------------------------------------------------------

    /** 按 sortOrder 升序返回某一收支方向的分类。 */
    fun categories(isIncome: Boolean): Flow<List<Category>> =
        categoryDao.observe(isIncome).map { entities -> entities.map { it.toDomain() } }

    /** 新增自定义分类，返回新分类 id。 */
    suspend fun addCategory(name: String, isIncome: Boolean): Long {
        val trimmed = validateCategoryName(name)
        if (categoryDao.countByName(trimmed, isIncome, excludeId = 0L) > 0) {
            throw UconomyException.InvalidArgument("分类「$trimmed」已存在（同一收支方向内名称必须唯一）")
        }
        val sortOrder = categoryDao.maxSortOrder(isIncome) + 1
        return categoryDao.insert(
            CategoryEntity(
                id = 0,
                name = trimmed,
                isIncome = isIncome,
                isPreset = false,
                sortOrder = sortOrder,
            ),
        )
    }

    /**
     * 重命名自定义分类。
     *
     * 同一事务内：先更新分类表，再把所有 `category` 等于旧名称且收支方向相同的账单改为新名称。
     */
    suspend fun renameCategory(id: Long, newName: String) {
        val trimmed = validateCategoryName(newName)
        database.withTransaction {
            val existing = categoryDao.byId(id)
                ?: throw UconomyException.NotFound("分类不存在：id=$id")
            if (existing.isPreset) {
                throw UconomyException.PresetLocked("预设分类不可改名：${existing.name}")
            }
            if (existing.name == trimmed) return@withTransaction

            if (categoryDao.countByName(trimmed, existing.isIncome, excludeId = id) > 0) {
                throw UconomyException.InvalidArgument("分类「$trimmed」已存在（同一收支方向内名称必须唯一）")
            }

            categoryDao.update(existing.copy(name = trimmed))
            billDao.renameCategoryRefs(
                oldName = existing.name,
                newName = trimmed,
                isIncome = existing.isIncome,
            )
        }
    }

    /**
     * 删除自定义分类，返回因此变为未归类的账单数。
     *
     * 同一事务内：先把该分类下的账单置为 `pending` + 空分类，再删除分类记录；账单本身不删除。
     */
    suspend fun deleteCategory(id: Long): Int = database.withTransaction {
        val existing = categoryDao.byId(id)
            ?: throw UconomyException.NotFound("分类不存在：id=$id")
        if (existing.isPreset) {
            throw UconomyException.PresetLocked("预设分类不可删除：${existing.name}")
        }

        val affected = billDao.detachCategory(
            name = existing.name,
            isIncome = existing.isIncome,
            pendingStatus = Bill.STATUS_PENDING,
        )
        categoryDao.deleteById(id)
        affected
    }

    // -----------------------------------------------------------------------
    // 3.7 统计（只统计 confirmed，金额四舍五入到分）
    // -----------------------------------------------------------------------

    /** 区间收入/支出合计与结余。 */
    suspend fun summary(range: Range): Summary {
        val row = billDao.sumBetween(Bill.STATUS_CONFIRMED, range.start, range.end)
        return Summary(
            income = Money.roundToCents(row.income),
            expense = Money.roundToCents(row.expense),
        )
    }

    /**
     * 饼图数据：分类名 → 金额合计。
     *
     * 返回顺序为「金额降序，金额相同按分类名升序」（实际是 LinkedHashMap，迭代有序）；
     * 金额为 0 的分类不返回；`pending` 条目与结余不会出现在结果中。
     */
    suspend fun categoryAmount(
        range: Range,
        isIncome: Boolean = false,
    ): Map<String, Double> {
        val rows = billDao.amountsByCategory(
            status = Bill.STATUS_CONFIRMED,
            start = range.start,
            end = range.end,
            isIncome = isIncome,
        )

        return rows
            .map { it.category to Money.roundToCents(it.amount) }
            .filter { (_, amount) -> amount != 0.0 }
            .sortedWith(
                compareByDescending<Pair<String, Double>> { it.second }
                    .thenBy { it.first },
            )
            .toMap(LinkedHashMap())
    }

    /** 折线图数据：按自然日/自然周（周一起）/自然月分桶，空桶补 0，按时间升序。 */
    suspend fun trend(
        range: Range,
        granularity: Granularity = Granularity.DAY,
    ): List<Point> {
        val rows = billDao.rowsForTrend(Bill.STATUS_CONFIRMED, range.start, range.end)
        return StatisticsCalculator.trend(rows, range, granularity, zone)
    }

    // -----------------------------------------------------------------------
    // 内部校验
    // -----------------------------------------------------------------------

    /** confirmed 账单必须落在已存在且方向匹配的分类上。 */
    private suspend fun ensureCategoryExists(bill: Bill) {
        if (bill.status != Bill.STATUS_CONFIRMED) return
        if (categoryDao.byName(bill.category, bill.isIncome) == null) {
            throw UconomyException.InvalidArgument(
                "分类「${bill.category}」不存在，或与账单的收支方向（isIncome=${bill.isIncome}）不匹配",
            )
        }
    }

    /** 分类名规范化与校验：去首尾空格后 1–10 字，且不能是保留名。 */
    private fun validateCategoryName(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.length !in Category.NAME_MIN_LENGTH..Category.NAME_MAX_LENGTH) {
            throw UconomyException.InvalidArgument(
                "分类名称去首尾空格后必须为 ${Category.NAME_MIN_LENGTH}–${Category.NAME_MAX_LENGTH} 字，实际为「$trimmed」",
            )
        }
        if (trimmed == Category.RESERVED_NAME) {
            throw UconomyException.InvalidArgument("「${Category.RESERVED_NAME}」是保留名称，不能用作分类名")
        }
        return trimmed
    }

    companion object {
        /** 便捷入口：用默认数据库构建 Repository。 */
        fun create(context: Context): LedgerRepository =
            LedgerRepository(UconomyDatabase.build(context))
    }
}
