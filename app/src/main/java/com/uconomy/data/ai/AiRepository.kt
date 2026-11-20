package com.uconomy.data.ai

import com.uconomy.data.local.UconomyDatabase
import com.uconomy.data.local.entity.AiMessageEntity
import com.uconomy.data.local.entity.AiSessionEntity
import com.uconomy.data.local.toDomain
import com.uconomy.data.local.toEntity
import com.uconomy.data.model.AiMessage
import com.uconomy.data.model.AiSession
import com.uconomy.data.model.Bill
import com.uconomy.data.model.PendingAction
import com.uconomy.data.model.UconomyException
import com.uconomy.data.model.monthOf
import com.uconomy.data.model.pastDays
import com.uconomy.data.model.weekOf
import com.uconomy.data.repository.LedgerRepository
import androidx.room.withTransaction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import java.time.ZoneId

/** 一次压缩的结果。 */
data class CompressResult(
    val archivedCount: Int,
    val summary: String,
)

/** 对话页消费的事件流。 */
sealed interface ChatEvent {
    data class Delta(val text: String) : ChatEvent

    data class ToolStarted(val name: String) : ChatEvent

    data class ToolFinished(val name: String) : ChatEvent

    data class Done(val assistantMessageId: Long) : ChatEvent

    data class Failed(val message: String) : ChatEvent
}

/**
 * AI 对话域的唯一入口（对应记账域的 `LedgerRepository`）。
 *
 * 职责：
 * - 会话与消息的读写（UI 只依赖这里）；
 * - 把一次用户输入跑成「模型回答 + 待确认卡片」；
 * - 用户确认卡片时，账目**通过 `LedgerRepository`** 落库，设置**通过 `SettingsGateway`** 写入
 *   （校验、去重、统计口径全部复用）；
 * - 把 token 用量累加进设置。
 *
 * 不直接暴露 DAO，也不让 UI 触碰 `ChatEngine`。
 */
class AiRepository(
    db: UconomyDatabase,
    private val ledger: LedgerRepository,
    private val settings: AiSettings,
    private val secrets: SecretStore,
    private val engine: ChatEngine,
    private val memoryStore: AiMemory? = null,
    private val compressor: Compressor? = null,
    private val zone: ZoneId = ZoneId.systemDefault(),
    private val now: () -> Long = { System.currentTimeMillis() },
    private val settingsGateway: SettingsGateway? = null,
) {

    private val database = db
    private val dao = db.aiChatDao()

    // ---- 会话与消息 ----

    fun sessions(): Flow<List<AiSession>> =
        dao.sessions().map { list -> list.map { it.toDomain() } }

    fun messages(sessionId: Long): Flow<List<AiMessage>> =
        dao.messages(sessionId).map { list -> list.map { it.toDomain() } }

    suspend fun createSession(): Long {
        val timestamp = now()
        return dao.insertSession(
            AiSessionEntity(
                title = AiSession.titleFrom(""),
                summary = "",
                summaryUpToMessageId = 0,
                createdAt = timestamp,
                lastMessageAt = timestamp,
            ),
        )
    }

    /** 取最近一个会话；一个都没有时创建一个。 */
    suspend fun ensureSession(): Long =
        dao.sessions().first().firstOrNull()?.id ?: createSession()

    /** 供卡片编辑用的分类列表；直接复用记账域的口径。 */
    fun categories(isIncome: Boolean): Flow<List<com.uconomy.data.model.Category>> =
        ledger.categories(isIncome)

    /**
     * 卡片编辑时新建分类。
     *
     * 校验（名称长度/重名/保留名/图标合法性）全部由 [LedgerRepository.addCategory] 负责，
     * 这里只把可预期错误转成 `Result.failure`，让对话框内联展示，
     * 避免 UI 侧再写一套规则导致「卡片能建、分类页拒绝」。
     *
     * @return 规范化后的分类名（已去首尾空格），成功时由调用方直接选中。
     */
    suspend fun addCategory(name: String, isIncome: Boolean, emoji: String): Result<String> =
        try {
            ledger.addCategory(name, isIncome, emoji)
            Result.success(name.trim())
        } catch (e: UconomyException) {
            Result.failure(e)
        } catch (e: Exception) {
            Result.failure(IllegalStateException("创建分类失败：${e.message ?: "未知错误"}", e))
        }

    suspend fun renameSession(sessionId: Long, title: String) {
        val cleaned = title.trim()
        if (cleaned.isEmpty()) return
        dao.renameSession(
            sessionId,
            cleaned.take(AiSession.MAX_TITLE_LENGTH),
        )
    }

    suspend fun deleteSession(sessionId: Long) {
        database.withTransaction {
            dao.deleteMessagesOfSession(sessionId)
            dao.deleteSession(sessionId)
        }
    }

    // ---- 一轮对话 ----

    /**
     * 发送一条用户消息并把模型的回答流式发出来。
     *
     * 结束后由本方法负责落库（assistant / tool 消息与卡片），
     * 调用方只消费事件、不需要再写库。
     */
    fun send(sessionId: Long, text: String): Flow<ChatEvent> {
        val input = text.trim()
        // 空输入不落库、不请求模型。
        if (input.isEmpty()) return emptyFlow()
        return runTurn(
            sessionId = sessionId,
            userContent = input,
            userInput = input,
            imageDataUrl = null,
            config = settings.current,
        )
    }

    /**
     * 发一张截图给模型识别，之后与文字记账完全同一条路：
     * 模型逐笔调用 `propose_add_bill`，卡片落到 assistant 消息上等用户确认。
     *
     * 两个关键点：
     * 1. 图片只挂在本轮最后一条 user 消息上，落库的仍是文字——历史回放不会重复上传图片；
     * 2. 走 [AiConfig.effectiveVisionModel]，文字对话用的模型不受影响。
     */
    fun sendImage(sessionId: Long, image: ScreenshotImage): Flow<ChatEvent> {
        val config = settings.current
        return runTurn(
            sessionId = sessionId,
            userContent = SCREENSHOT_USER_CONTENT,
            userInput = SCREENSHOT_INSTRUCTION,
            imageDataUrl = image.dataUrl,
            config = config.copy(model = config.effectiveVisionModel),
        )
    }

    /**
     * 一次完整回合：校验 → 落 user 消息 → 拼上下文 → 跑引擎 → 落 assistant / tool 与卡片。
     *
     * [userContent] 是落库给用户看的文本，[userInput] 是真正发给模型的输入；
     * 截图场景下两者不同（气泡只显示一句「［截图记账］…」，图片与识别指令都不入库）。
     */
    private fun runTurn(
        sessionId: Long,
        userContent: String,
        userInput: String,
        imageDataUrl: String?,
        config: AiConfig,
    ): Flow<ChatEvent> = flow {
        if (!config.enabled) {
            emit(ChatEvent.Failed("AI 功能未开启，请先在设置中打开"))
            return@flow
        }
        if (secrets.load().isNullOrBlank()) {
            emit(ChatEvent.Failed("尚未配置 API Key，请先在「设置 → AI → API 配置」中填写"))
            return@flow
        }

        // 先取历史再插入本条，避免同一条用户消息既在 history 里又作为 userInput 发两遍。
        val history = dao.activeMessagesOnce(sessionId).map { it.toDomain() }
        val session = dao.sessionById(sessionId)
        val userMessageId = dao.insertMessage(
            AiMessageEntity(
                sessionId = sessionId,
                role = AiMessage.ROLE_USER,
                content = userContent,
                toolCallsJson = null,
                toolCallId = null,
                actionsJson = null,
                archived = false,
                createdAt = now(),
            ),
        )
        dao.touchSession(sessionId, now())

        // 首条消息顺手把「新对话」改成有意义的标题。
        if (session != null && dao.activeCount(sessionId) == 1) {
            dao.renameSession(sessionId, AiSession.titleFrom(userContent))
        }

        val request = ContextRequest(
            history = history,
            summary = session?.summary.orEmpty(),
            memory = memoryStore?.read().orEmpty(),
            snapshot = walletSnapshot(),
            expenseCategories = categoryNames(isIncome = false),
            incomeCategories = categoryNames(isIncome = true),
            userInput = userInput,
            imageDataUrl = imageDataUrl,
        )

        var produced: List<PendingMessage> = emptyList()
        var failed = false

        try {
            engine.run(config, request).collect { event ->
                when (event) {
                    is EngineEvent.TextDelta -> emit(ChatEvent.Delta(event.text))
                    is EngineEvent.ToolStarted -> emit(ChatEvent.ToolStarted(event.name))
                    is EngineEvent.ToolFinished -> emit(ChatEvent.ToolFinished(event.name))
                    is EngineEvent.Failed -> {
                        failed = true
                        emit(ChatEvent.Failed(event.message))
                    }

                    is EngineEvent.Completed -> {
                        produced = event.turn.messages
                        settings.addTokenUsage(event.turn.promptTokens, event.turn.completionTokens)
                    }
                }
            }
        } catch (e: CancellationException) {
            // 用户点「停止」：已收到的文本由 UI 按需保存，这里不写半成品。
            throw e
        } catch (e: Exception) {
            emit(ChatEvent.Failed("对话中断：${e.message ?: e.javaClass.simpleName}"))
            return@flow
        }

        if (failed) return@flow

        var lastId = userMessageId
        produced.forEach { message ->
            lastId = dao.insertMessage(
                AiMessageEntity(
                    sessionId = sessionId,
                    role = message.role,
                    content = message.content,
                    toolCallsJson = message.toolCallsJson,
                    toolCallId = message.toolCallId,
                    actionsJson = message.actionsJson,
                    archived = false,
                    createdAt = now(),
                ),
            )
        }
        dao.touchSession(sessionId, now())
        emit(ChatEvent.Done(lastId))
    }

    // ---- 卡片确认 ----

    /**
     * 用户点「确认」：按卡片内容调用 Repository。
     *
     * 返回失败原因而不是抛异常，UI 直接显示在卡片上；卡片状态只有成功后才改成 confirmed，
     * 失败时保持 pending，用户改完可以再点。
     */
    suspend fun confirmAction(messageId: Long, actionIndex: Int): Result<Unit> {
        val entity = dao.messageById(messageId)
            ?: return Result.failure(IllegalStateException("消息不存在"))
        val actions = parseActions(entity.actionsJson).toMutableList()
        val action = actions.getOrNull(actionIndex)
            ?: return Result.failure(IllegalStateException("卡片不存在"))
        if (!action.isPending) return Result.success(Unit)

        return try {
            applyAction(action)
            actions[actionIndex] = action.copy(status = PendingAction.STATUS_CONFIRMED)
            dao.updateActions(messageId, chatJson.encodeToString(actions))
            Result.success(Unit)
        } catch (e: UconomyException) {
            Result.failure(e)
        } catch (e: Exception) {
            Result.failure(IllegalStateException("保存失败：${e.message ?: "未知错误"}", e))
        }
    }

    suspend fun dismissAction(messageId: Long, actionIndex: Int): Result<Unit> {
        val entity = dao.messageById(messageId)
            ?: return Result.failure(IllegalStateException("消息不存在"))
        val actions = parseActions(entity.actionsJson).toMutableList()
        val action = actions.getOrNull(actionIndex)
            ?: return Result.failure(IllegalStateException("卡片不存在"))
        if (!action.isPending) return Result.success(Unit)

        actions[actionIndex] = action.copy(status = PendingAction.STATUS_DISMISSED)
        dao.updateActions(messageId, chatJson.encodeToString(actions))
        return Result.success(Unit)
    }

    /**
     * 用户在卡片上改完金额后回写。
     *
     * 只允许改仍处于 pending 的卡片；已确认/已忽略的卡片不允许再变，
     * 否则会出现「账单已经按旧金额记了，卡片却显示新金额」。
     */
    suspend fun updateAction(
        messageId: Long,
        actionIndex: Int,
        updated: PendingAction,
    ): Result<Unit> {
        val entity = dao.messageById(messageId)
            ?: return Result.failure(IllegalStateException("消息不存在"))
        val actions = parseActions(entity.actionsJson).toMutableList()
        val existing = actions.getOrNull(actionIndex)
            ?: return Result.failure(IllegalStateException("卡片不存在"))
        if (!existing.isPending) {
            return Result.failure(IllegalStateException("这张卡片已经处理过了"))
        }
        actions[actionIndex] = updated.copy(status = PendingAction.STATUS_PENDING)
        dao.updateActions(messageId, chatJson.encodeToString(actions))
        return Result.success(Unit)
    }

    private suspend fun applyAction(action: PendingAction) {
        when (action.type) {
            PendingAction.TYPE_ADD -> {
                val amount = action.amount
                    ?: throw UconomyException.InvalidArgument("卡片缺少金额")
                val category = action.category?.takeIf { it.isNotBlank() }
                    ?: throw UconomyException.InvalidArgument("卡片缺少分类")
                ledger.add(
                    Bill(
                        amount = amount,
                        category = category,
                        time = action.time ?: now(),
                        isIncome = action.isIncome ?: false,
                        note = action.note,
                        source = Bill.SOURCE_AI,
                    ),
                )
            }

            PendingAction.TYPE_UPDATE -> {
                val billId = action.billId
                    ?: throw UconomyException.InvalidArgument("卡片缺少账单 id")
                val existing = ledger.billById(billId)
                    ?: throw UconomyException.NotFound("账单已不存在，可能已被删除")
                ledger.update(
                    existing.copy(
                        amount = action.amount ?: existing.amount,
                        category = action.category ?: existing.category,
                        time = action.time ?: existing.time,
                        isIncome = action.isIncome ?: existing.isIncome,
                        note = action.note,
                    ),
                )
            }

            PendingAction.TYPE_DELETE -> {
                val billId = action.billId
                    ?: throw UconomyException.InvalidArgument("卡片缺少账单 id")
                ledger.delete(billId)
            }

            PendingAction.TYPE_SETTING -> {
                val gateway = settingsGateway
                    ?: throw UconomyException.InvalidArgument("设置功能不可用")
                val key = action.settingKey?.takeIf { it.isNotBlank() }
                    ?: throw UconomyException.InvalidArgument("卡片缺少设置项")
                val value = action.settingValue
                    ?: throw UconomyException.InvalidArgument("卡片缺少设置值")
                gateway.apply(key, value).getOrElse { error ->
                    // 网关已经用 UconomyException 表达可预期错误（值非法、未同意隐私），原样上抛；
                    // 其他异常统一包成 InvalidArgument，让卡片内联显示而不是闪退。
                    throw (error as? UconomyException
                        ?: UconomyException.InvalidArgument(error.message ?: "修改设置失败"))
                }
            }

            else -> throw UconomyException.InvalidArgument("未知的卡片类型：${action.type}")
        }
    }

    /**
     * 手动压缩：把较早的消息交给模型总结，写入会话摘要并标记归档。
     *
     * 两个保护：
     * 1. 至少保留 [KEEP_RECENT_MESSAGES] 条不压，保证上下文里仍有近期细节；
     * 2. 压缩边界不能落在工具往返中间（否则归档后会出现孤立 tool 消息）。
     */
    suspend fun compress(sessionId: Long): Result<CompressResult> {
        val compressor = compressor
            ?: return Result.failure(IllegalStateException("压缩功能不可用"))
        val session = dao.sessionById(sessionId)
            ?: return Result.failure(IllegalStateException("会话不存在"))

        val active = dao.activeMessagesOnce(sessionId)
        if (active.size <= KEEP_RECENT_MESSAGES) {
            return Result.failure(
                IllegalStateException("当前只有 ${active.size} 条消息，至少需要超过 $KEEP_RECENT_MESSAGES 条才值得压缩"),
            )
        }

        val boundary = active.dropLast(KEEP_RECENT_MESSAGES)
            .dropLastWhile { entity ->
                entity.role == AiMessage.ROLE_TOOL ||
                    (entity.role == AiMessage.ROLE_ASSISTANT && entity.toolCallsJson != null)
            }
        if (boundary.isEmpty()) {
            return Result.failure(IllegalStateException("可压缩的都是工具调用记录，跳过"))
        }

        val summary = compressor.summarize(
            config = settings.current,
            previousSummary = session.summary,
            messages = boundary.map { it.toDomain() },
        ).getOrElse { return Result.failure(it) }

        val upToId = boundary.last().id
        database.withTransaction {
            dao.updateSummary(sessionId, summary, upToId)
            dao.archiveUpTo(sessionId, upToId)
        }
        return Result.success(CompressResult(archivedCount = boundary.size, summary = summary))
    }

    private fun parseActions(json: String?): List<PendingAction> {
        if (json.isNullOrBlank()) return emptyList()
        return runCatching { chatJson.decodeFromString<List<PendingAction>>(json) }
            .getOrDefault(emptyList())
    }

    // ---- 上下文数据 ----

    private suspend fun walletSnapshot(): WalletSnapshot {
        val timestamp = now()
        val month = ledger.summary(monthOf(timestamp))
        val week = ledger.summary(weekOf(timestamp))
        val topCategories = ledger.categoryAmount(pastDays(7, timestamp), isIncome = false)
            .entries
            .sortedByDescending { it.value }
            .take(5)
            .map { it.key to it.value }
        return WalletSnapshot(
            monthIncome = month.income,
            monthExpense = month.expense,
            weekExpense = week.expense,
            topCategories = topCategories,
            pendingCount = ledger.pendingBills().first().size,
        )
    }

    private suspend fun categoryNames(isIncome: Boolean): List<String> =
        ledger.categories(isIncome).first().map { it.name }

    /** 仅用于调试/测试：确认某个会话当前有多少条可见消息。 */
    internal suspend fun activeMessageCount(sessionId: Long): Int = dao.activeCount(sessionId)

    internal suspend fun messageById(id: Long): AiMessage? = dao.messageById(id)?.toDomain()

    private companion object {
        /** 压缩时永远保留的最近消息数，保证上下文里仍有近期细节。 */
        const val KEEP_RECENT_MESSAGES = 10

        /** 截图轮次落库的文本：气泡与历史里只出现这一句，图片本身不入库。 */
        const val SCREENSHOT_USER_CONTENT = "［截图记账］识别截图里的交易"

        /** 发给模型的识别要求。只跟本轮请求走，不落库，避免历史里重复同一段指令。 */
        const val SCREENSHOT_INSTRUCTION =
            "请识别这张截图里的全部交易，并为每一笔生成记账卡片：" +
                "时间（日期，能看清就带时刻）、金额、收/支方向、商户或用途。" +
                "金额用图中显示的实付金额；有多笔就逐笔调用 propose_add_bill，不要漏也不要合并成一笔。" +
                "商户名写进 note，分类从可用分类中选择。识别不到交易时如实说明，不要编造。"
    }

}
