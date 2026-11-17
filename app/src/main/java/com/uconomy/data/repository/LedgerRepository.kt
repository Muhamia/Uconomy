package com.uconomy.data.repository

import android.content.Context
import android.database.sqlite.SQLiteConstraintException
import androidx.room.withTransaction
import com.uconomy.data.local.UconomyDatabase
import com.uconomy.data.local.entity.CategoryEntity
import com.uconomy.data.local.entity.NotificationEventEntity
import com.uconomy.data.local.toDomain
import com.uconomy.data.local.toEntity
import com.uconomy.data.model.Bill
import com.uconomy.data.model.Category
import com.uconomy.data.model.Granularity
import com.uconomy.data.model.IncomingNotification
import com.uconomy.data.model.IngestResult
import com.uconomy.data.model.Money
import com.uconomy.data.model.NotificationEvent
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
    private val eventDao = database.notificationEventDao()

    // -----------------------------------------------------------------------
    // 3.4 查询
    // -----------------------------------------------------------------------

    /** 区间内已确认条目，按 time 倒序（时间相同按 id 倒序），数据变化时自动重发。 */
    fun billsBetween(range: Range): Flow<List<Bill>> =
        billDao.observeBetween(Bill.STATUS_CONFIRMED, range.start, range.end)
            .map { entities -> entities.map { it.toDomain() } }

    /** 当天已确认条目，按 time 倒序。 */
    fun billsOfDay(dayMillis: Long): Flow<List<Bill>> = billsBetween(dayOf(dayMillis, zone))

    /**
     * 在 [range] 内按 [keyword] 搜索已确认账单，按 time 倒序（时间相同按 id 倒序）。
     *
     * 匹配规则集中在 [BillSearch]：金额、日期、备注、分类任一命中即可，包含匹配且忽略大小写。
     * [keyword] 为空白时等价于 [billsBetween]，因此同一个 Flow 既能做列表也能做搜索，
     * 数据变化（新增/编辑/删除）后 Room 会自动重发。
     */
    fun searchBills(range: Range, keyword: String): Flow<List<Bill>> =
        billsBetween(range).map { bills -> bills.filter { BillSearch.matches(it, keyword, zone) } }

    /** 待归类/未归类条目，按 time 倒序；`pending` 条目只能从这里拿到。 */
    fun pendingBills(): Flow<List<Bill>> =
        billDao.observeByStatus(Bill.STATUS_PENDING)
            .map { entities -> entities.map { it.toDomain() } }

    /** 按 id 查询单条账单，不存在返回 null。 */
    suspend fun billById(id: Long): Bill? = billDao.byId(id)?.toDomain()

    /** 未解析成功的通知事件（「无法识别」页数据源），按通知时间倒序。 */
    fun pendingEvents(): Flow<List<NotificationEvent>> =
        eventDao.observeByOutcome(NotificationEvent.OUTCOME_NEEDS_MANUAL)
            .map { entities -> entities.map { it.toDomain() } }

    /** 某一天（按构造时区）捕获到的通知条数，用于设置页自检。 */
    fun captureCountOfDay(dayMillis: Long): Flow<Int> {
        val range = dayOf(dayMillis, zone)
        return eventDao.observeCountBetween(range.start, range.end)
    }

    /** 最近一次捕获通知的时间；null 表示从未捕获。设置页用它显示监听是否在工作。 */
    fun latestCaptureTime(): Flow<Long?> = eventDao.observeLatestPostedTime()

    /** 按 id 读取通知事件，用于「无法识别」页跳转补录时预填原文与时间。 */
    suspend fun notificationEventById(id: Long): NotificationEvent? =
        eventDao.byId(id)?.toDomain()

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
     * 把待归类条目改为已确认并写入分类，可选同时修正金额与备注。
     *
     * 为什么金额/备注与分类要在**同一个事务**里改：用户在分类页可能改了金额或备注，
     * 若先单独 update 金额、再 confirm 时因为分类被删而失败，账单会停在
     * “金额已被改、但仍未归类”的中间态，用户点取消也回不去了。
     *
     * 幂等：对已确认条目调用不会做任何修改；分类必须存在且收支方向与条目一致。
     *
     * @param amount 为 null 表示沿用原金额；传入时四舍五入到分并校验必须大于 0。
     * @param note 为 null 表示沿用原备注；传入时整段覆盖（通知导入的账单里它是通知原文），
     *   长度不得超过 [Bill.NOTE_MAX_LENGTH]。
     */
    suspend fun confirmBill(
        id: Long,
        category: String,
        amount: Double? = null,
        note: String? = null,
    ) {
        database.withTransaction {
            val existing = billDao.byId(id)
                ?: throw UconomyException.NotFound("账单不存在：id=$id")
            if (existing.status == Bill.STATUS_CONFIRMED) return@withTransaction

            val categoryEntity = categoryDao.byName(category, existing.isIncome)
                ?: throw UconomyException.InvalidArgument(
                    "分类「$category」不存在，或与账单的收支方向（isIncome=${existing.isIncome}）不匹配",
                )

            // 金额与备注合并成一次 update：两者都是同一行上的字段，分开写只会多一次事务内写入。
            var edited = existing
            if (amount != null) {
                if (!amount.isFinite()) {
                    throw UconomyException.InvalidArgument("金额必须是有限数字")
                }
                val rounded = Money.roundToCents(amount)
                if (rounded <= 0.0) {
                    throw UconomyException.InvalidArgument("金额必须大于 0")
                }
                edited = edited.copy(amount = rounded)
            }
            if (note != null) {
                if (note.length > Bill.NOTE_MAX_LENGTH) {
                    throw UconomyException.InvalidArgument(
                        "备注长度不能超过 ${Bill.NOTE_MAX_LENGTH} 字，实际为 ${note.length}",
                    )
                }
                edited = edited.copy(note = note)
            }
            if (edited != existing) {
                billDao.update(edited)
            }

            billDao.confirmPending(
                id = id,
                category = categoryEntity.name,
                confirmedStatus = Bill.STATUS_CONFIRMED,
                pendingStatus = Bill.STATUS_PENDING,
            )
        }
    }

    /**
     * 撤销归类：把条目的分类清空并退回 `pending`。
     *
     * 用于分类页确认后的 Snackbar 撤销。幂等：已经是 `pending` 时不做任何修改。
     */
    suspend fun revertToPending(id: Long) {
        val existing = billDao.byId(id)
            ?: throw UconomyException.NotFound("账单不存在：id=$id")
        if (existing.status == Bill.STATUS_PENDING) return

        billDao.revertToPending(
            id = id,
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
    suspend fun addCategory(name: String, isIncome: Boolean, emoji: String): Long {
        val trimmed = validateCategoryName(name)
        val icon = validateEmoji(emoji)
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
                emoji = icon,
            ),
        )
    }

    /**
     * 重命名分类。
     *
     * 同一事务内：先更新分类表，再把所有 `category` 等于旧名称且收支方向相同的账单改为新名称。
     *
     * 预设分类同样可以改名——「预设」只表示它由初始化写入、可以一键恢复，不表示只读。
     */
    suspend fun renameCategory(id: Long, newName: String) {
        val trimmed = validateCategoryName(newName)
        database.withTransaction {
            val existing = categoryDao.byId(id)
                ?: throw UconomyException.NotFound("分类不存在：id=$id")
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
     * 修改分类图标（预设分类同样可以改）。
     *
     * 图标按 Unicode 码点校验长度，`🛍️` 这种「emoji + 变体选择符」按 1 个字符算。
     */
    suspend fun updateCategoryEmoji(id: Long, emoji: String) {
        val icon = validateEmoji(emoji)
        val existing = categoryDao.byId(id)
            ?: throw UconomyException.NotFound("分类不存在：id=$id")
        categoryDao.update(existing.copy(emoji = icon))
    }

    /**
     * 删除分类，返回因此变为未归类的账单数。
     *
     * 同一事务内：先把该分类下的账单置为 `pending` + 空分类，再删除分类记录；账单本身不删除。
     * 预设分类也可以删除：`onCreate` 只在首次建库时播种，删掉之后不会被自动建回来。
     */
    suspend fun deleteCategory(id: Long): Int = database.withTransaction {
        val existing = categoryDao.byId(id)
            ?: throw UconomyException.NotFound("分类不存在：id=$id")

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
    // 3.8 通知自动记账
    // -----------------------------------------------------------------------

    /**
     * 处理一条来自微信/支付宝的通知。
     *
     * 正确性要点：
     * - 同一 [IncomingNotification.notificationKey] 只生成一次账单。已生成账单后，
     *   同一通知的后续更新（例如补上“已退款”）只刷新事件文本，**不会**改动或删除已有账单。
     * - 解析不出金额或收支方向时落入 `needs_manual`，由用户在「无法识别」页补录，
     *   绝不猜一个数字写进账单。
     * - 早于 [STALE_NOTIFICATION_WINDOW_MILLIS] 的通知直接丢弃：首次绑定监听服务时，
     *   系统会回放通知栏里仍然活跃的旧通知，不设阈值会把历史交易拉进来。
     *
     * @param now 仅用于测试注入固定时间，生产调用方保持默认值即可。
     */
    suspend fun ingestNotification(
        incoming: IncomingNotification,
        now: Long = System.currentTimeMillis(),
    ): IngestResult {
        val parsed = NotificationParser.parse(incoming.packageName, incoming.title, incoming.text)
        if (parsed is NotificationParseResult.NotRelevant) return IngestResult.NotRelevant

        val postedTime = incoming.postedTime.takeIf { it > 0 } ?: now
        if (now - postedTime > STALE_NOTIFICATION_WINDOW_MILLIS) return IngestResult.Stale

        /**
         * 真实去重键 = 通知 key + 发布时间。
         *
         * 微信的「微信支付」通知是**复用同一条通知**逐笔更新的：连续两笔支付的
         * `StatusBarNotification.key` 完全相同（同一通知 id），只有正文和发布时间变化。
         * 只用 key 去重会把第二笔当成"同一通知的重复推送"直接判成 Duplicate，
         * 表现就是「付了钱但没记账，自检显示已存在」。
         *
         * 同一条通知的更新不会改变 `postTime`，因此把发布时间并入键后：
         * 更新 → 键相同（仍是重复）；新交易 → 新 postTime（正常记账）。
         */
        val dedupeKey = "${incoming.notificationKey}|$postedTime"

        val existing = eventDao.byNotificationKey(dedupeKey)
        if (existing?.billId != null) {
            if (existing.title != incoming.title || existing.text != incoming.text) {
                eventDao.update(existing.copy(title = incoming.title, text = incoming.text))
            }
            return IngestResult.Duplicate(existing.billId)
        }

        val appSource = when (parsed) {
            is NotificationParseResult.Parsed -> parsed.appSource
            is NotificationParseResult.NeedsManual -> parsed.appSource
            is NotificationParseResult.Ignored -> parsed.appSource
            NotificationParseResult.NotRelevant -> return IngestResult.NotRelevant
        }

        return database.withTransaction {
            val outcome = when (parsed) {
                is NotificationParseResult.Parsed -> NotificationEvent.OUTCOME_PARSED
                is NotificationParseResult.NeedsManual -> NotificationEvent.OUTCOME_NEEDS_MANUAL
                is NotificationParseResult.Ignored -> NotificationEvent.OUTCOME_IGNORED
                NotificationParseResult.NotRelevant -> return@withTransaction IngestResult.NotRelevant
            }
            val eventId = upsertEvent(existing, incoming, postedTime, outcome, appSource, now, dedupeKey)

            when (parsed) {
                is NotificationParseResult.Parsed -> {
                    val billId = add(
                        Bill(
                            amount = parsed.amount,
                            category = "",
                            time = postedTime,
                            isIncome = parsed.isIncome,
                            note = parsed.note,
                            source = Bill.SOURCE_NOTIFICATION,
                            status = Bill.STATUS_PENDING,
                            // 与事件表共用同一个去重键：同一通知的更新不会产生第二条账单。
                            externalKey = dedupeKey,
                            appSource = parsed.appSource,
                        ),
                    )
                    // 事件与账单互相关联：事件用于去重与追溯，账单用于统计与归类。
                    eventDao.byId(eventId)?.let { event ->
                        if (event.billId != billId) {
                            eventDao.update(
                                event.copy(outcome = NotificationEvent.OUTCOME_PARSED, billId = billId),
                            )
                        }
                    }
                    purgeResolvedEvents(now)
                    IngestResult.Parsed(eventId, billId)
                }

                is NotificationParseResult.NeedsManual -> IngestResult.NeedsManual(eventId)
                is NotificationParseResult.Ignored -> IngestResult.Ignored(eventId)
                NotificationParseResult.NotRelevant -> IngestResult.NotRelevant
            }
        }
    }

    /** 忽略一条「无法识别」事件；已关联账单的事件不允许忽略。 */
    suspend fun ignoreEvent(id: Long) {
        val event = eventDao.byId(id)
            ?: throw UconomyException.NotFound("通知事件不存在：id=$id")
        if (event.billId != null) {
            throw UconomyException.InvalidArgument("事件 $id 已关联账单，不能忽略")
        }
        eventDao.updateOutcome(id, NotificationEvent.OUTCOME_IGNORED)
    }

    /** 手动补录完成后，把事件标记为已解析并关联账单；重复调用无副作用。 */
    suspend fun linkEventToBill(eventId: Long, billId: Long) {
        val event = eventDao.byId(eventId)
            ?: throw UconomyException.NotFound("通知事件不存在：id=$eventId")
        if (event.billId != null) return
        eventDao.update(event.copy(outcome = NotificationEvent.OUTCOME_PARSED, billId = billId))
    }

    /** 删除 [cutoff] 之前已处理的事件，保留 `needs_manual`（用户还没处理）。 */
    suspend fun purgeResolvedEventsBefore(cutoff: Long): Int =
        eventDao.deleteResolvedBefore(NotificationEvent.OUTCOME_NEEDS_MANUAL, cutoff)

    private suspend fun upsertEvent(
        existing: NotificationEventEntity?,
        incoming: IncomingNotification,
        postedTime: Long,
        outcome: String,
        appSource: String,
        now: Long,
        dedupeKey: String,
    ): Long {
        if (existing == null) {
            return eventDao.insert(
                NotificationEventEntity(
                    notificationKey = dedupeKey,
                    appSource = appSource,
                    packageName = incoming.packageName,
                    title = incoming.title,
                    text = incoming.text,
                    postedTime = postedTime,
                    outcome = outcome,
                    billId = null,
                    createdAt = now,
                ),
            )
        }
        eventDao.update(
            existing.copy(
                appSource = appSource,
                packageName = incoming.packageName,
                title = incoming.title,
                text = incoming.text,
                postedTime = postedTime,
                outcome = outcome,
            ),
        )
        return existing.id
    }

    private suspend fun purgeResolvedEvents(now: Long) {
        purgeResolvedEventsBefore(now - EVENT_RETENTION_MILLIS)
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

    /**
     * 分类名规范化与校验：去首尾空格后 1–10 字，且不能是保留名。
     *
     * 长度按 **Unicode 码点** 而不是 `String.length` 计算：`🍜` 在 UTF-16 里占 2 个单元，
     * 用 `length` 会让一个 emoji 吃掉两个字的额度，输入框与列表的截断位置也会错位，
     * 表现为「输入的名字和显示的不一样」。
     */
    private fun validateCategoryName(raw: String): String {
        val trimmed = raw.trim()
        val length = trimmed.codePointCount(0, trimmed.length)
        if (length !in Category.NAME_MIN_LENGTH..Category.NAME_MAX_LENGTH) {
            throw UconomyException.InvalidArgument(
                "分类名称去首尾空格后必须为 ${Category.NAME_MIN_LENGTH}–${Category.NAME_MAX_LENGTH} 字，实际为 $length 字"
            )
        }
        if (trimmed == Category.RESERVED_NAME) {
            throw UconomyException.InvalidArgument("「${Category.RESERVED_NAME}」是保留名称，不能用作分类名")
        }
        return trimmed
    }

    /**
     * 分类图标规范化与校验：必须是**一个** emoji。
     *
     * 判定逻辑全部在 [EmojiIcon]：先按 grapheme cluster 分簇（`👨‍👩‍👧`、`🇨🇳`、`1️⃣` 都算 1 个），
     * 再查 Unicode 的 Emoji 属性，并对旧系统认不出的新 emoji 用区块兜底。
     * UI 侧调用同一个函数做实时提示，因此"页面显示合法、保存却报错"不会发生。
     */
    private fun validateEmoji(raw: String): String = when (val result = EmojiIcon.parse(raw)) {
        is EmojiIconResult.Valid -> result.icon
        else -> throw UconomyException.InvalidArgument(
            result.errorMessage() ?: "分类图标不合法",
        )
    }

    companion object {
        /** 通知超过该窗口即视为历史回放，不记账（10 分钟）。 */
        private const val STALE_NOTIFICATION_WINDOW_MILLIS = 10L * 60 * 1000

        /** 已处理事件的保留时长（30 天）。 */
        private const val EVENT_RETENTION_MILLIS = 30L * 24 * 60 * 60 * 1000

        /** 便捷入口：用默认数据库构建 Repository。 */
        fun create(context: Context): LedgerRepository =
            LedgerRepository(UconomyDatabase.build(context))
    }
}
