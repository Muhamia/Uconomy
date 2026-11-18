package com.uconomy.ui.chat

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.uconomy.data.ai.AiConfig
import com.uconomy.data.ai.AiRepository
import com.uconomy.data.ai.AiSettings
import com.uconomy.data.ai.ChatEvent
import com.uconomy.data.ai.ScreenshotImage
import com.uconomy.data.ai.SecretStore
import com.uconomy.data.ai.ToolCall
import com.uconomy.data.model.AiMessage
import com.uconomy.data.model.AiSession
import com.uconomy.data.model.Category
import com.uconomy.data.model.PendingAction
import com.uconomy.ui.common.TransientMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json

/** 一次工具调用的可视化记录。 */
data class ToolTrace(
    val name: String,
    val arguments: String,
    val result: String,
    val isError: Boolean,
)

/** 一条消息 + 它附带的待确认卡片与工具调用记录。 */
data class ChatMessageUi(
    val message: AiMessage,
    val actions: List<PendingAction> = emptyList(),
    val toolTraces: List<ToolTrace> = emptyList(),
) {
    val id: Long get() = message.id
}

data class ChatUiState(
    val config: AiConfig = AiConfig(),
    val hasApiKey: Boolean = false,
    val sessions: List<AiSession> = emptyList(),
    val currentSessionId: Long = 0L,
    val messages: List<ChatMessageUi> = emptyList(),
    /** 正在流式输出的文本（尚未落库）。 */
    val streamingText: String = "",
    /** 正在执行的工具名，用来显示「正在查询账单…」。 */
    val activeTools: List<String> = emptyList(),
    val isSending: Boolean = false,
    /** 本轮是截图识别：占位文案显示「正在识别截图…」而不是「正在思考…」。 */
    val isRecognizing: Boolean = false,
    /**
     * 发送截图后等待用户决定「要不要删除相册里的原图」的 Uri（字符串形态）。
     *
     * 只存在内存里：询问是一次性交互，没必要落库；null 表示没有待处理的询问。
     * ViewModel 只存字符串不存 `android.net.Uri`，保持可在纯 JVM 上测试。
     */
    val pendingDeleteUri: String? = null,
    /** 正在压缩：顶栏按钮显示进度并禁用。 */
    val isCompressing: Boolean = false,
    /** 压缩会花一次模型调用，点按钮先弹确认。 */
    val showCompressConfirm: Boolean = false,
    /** 卡片编辑用的分类；按收支方向分开，避免把收入分类选进支出卡。 */
    val expenseCategories: List<Category> = emptyList(),
    val incomeCategories: List<Category> = emptyList(),
    val errorMessage: TransientMessage? = null,
    /** 删除卡片的二次确认：[messageId, actionIndex]。 */
    val pendingDelete: Pair<Long, Int>? = null,
) {
    /** 当前会话已生成的摘要；空串表示还没压缩过。 */
    val currentSummary: String
        get() = sessions.firstOrNull { it.id == currentSessionId }?.summary.orEmpty()

    val currentTitle: String
        get() = sessions.firstOrNull { it.id == currentSessionId }?.title ?: "AI 对话"

    /** 未开启 / 未配 Key / 未同意隐私时，主界面显示引导而不是输入框。 */
    val needsSetup: Boolean
        get() = !config.enabled || !hasApiKey || !config.privacyAccepted
}

sealed interface ChatUiEvent {
    data class Send(val text: String) : ChatUiEvent

    /** 用户在相册里选好了截图，交给模型识别记账。 */
    data class SendImage(
        val image: ScreenshotImage,
        /** 相册里的原始 Uri；发送后据此询问「要不要删除原图」。 */
        val sourceUri: String? = null,
    ) : ChatUiEvent

    /** 截图读取/压缩失败（Uri 失效、文件损坏）。 */
    data class ImageLoadFailed(val message: String) : ChatUiEvent

    /** 用户选择保留原图（或已经处理完删除询问）。 */
    data object KeepScreenshot : ChatUiEvent

    data object Stop : ChatUiEvent
    /** 点压缩按钮：先弹确认（会花一次模型调用）。 */
    data object CompressClicked : ChatUiEvent
    data object CompressConfirmed : ChatUiEvent
    data object CompressCancelled : ChatUiEvent
    data object NewSession : ChatUiEvent
    data class SwitchSession(val sessionId: Long) : ChatUiEvent
    data class RenameSession(val sessionId: Long, val title: String) : ChatUiEvent
    data class DeleteSession(val sessionId: Long) : ChatUiEvent
    data class ConfirmAction(val messageId: Long, val actionIndex: Int) : ChatUiEvent
    data class DismissAction(val messageId: Long, val actionIndex: Int) : ChatUiEvent
    data class UpdateAction(
        val messageId: Long,
        val actionIndex: Int,
        val action: PendingAction,
    ) : ChatUiEvent

    data class RequestDeleteAction(val messageId: Long, val actionIndex: Int) : ChatUiEvent
    data object CancelDeleteAction : ChatUiEvent
    data object ErrorShown : ChatUiEvent
    /** 去 API 配置页（已开启、已同意隐私，只差 Key）。 */
    data object ConfigureClicked : ChatUiEvent

    /** 去设置页（未开启或未同意隐私，需要在那里完成开关与隐私确认）。 */
    data object SettingsClicked : ChatUiEvent
    /** 空态快捷提问：直接发送一条预设文本。 */
    data class SuggestionClicked(val text: String) : ChatUiEvent
}

sealed interface ChatUiEffect {
    data object NavigateToAiConfig : ChatUiEffect
    data object NavigateToSettings : ChatUiEffect
}

/**
 * 对话页状态机。
 *
 * 职责边界：
 * - 只调用 [AiRepository]，不碰 DAO、不拼请求；
 * - 流式文本先放内存（[ChatUiState.streamingText]），落库由 Repository 在回合结束时统一做；
 * - 卡片确认/忽略后由 Room 的 Flow 自动推送新状态，不做本地乐观更新。
 */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class ChatViewModel(
    private val aiRepository: AiRepository,
    private val aiSettings: AiSettings,
    private val secrets: SecretStore,
) : ViewModel() {

    private val _uiState = MutableStateFlow(ChatUiState())
    val uiState: StateFlow<ChatUiState> = _uiState.asStateFlow()

    private val _effects = MutableStateFlow<ChatUiEffect?>(null)
    val effects: StateFlow<ChatUiEffect?> = _effects.asStateFlow()

    private val currentSessionId = MutableStateFlow(0L)
    private var sendingJob: Job? = null

    private val json = Json { ignoreUnknownKeys = true }

    init {
        viewModelScope.launch {
            aiSettings.config.collect { config ->
                _uiState.update { it.copy(config = config) }
            }
        }
        viewModelScope.launch {
            aiRepository.sessions().collect { sessions ->
                _uiState.update { it.copy(sessions = sessions) }
                // 首次进入或当前会话被删：切到最近一个；一个都没有就建一个。
                if (currentSessionId.value == 0L ||
                    sessions.none { it.id == currentSessionId.value }
                ) {
                    val next = sessions.firstOrNull()?.id ?: aiRepository.createSession()
                    currentSessionId.value = next
                    _uiState.update { it.copy(currentSessionId = next) }
                }
            }
        }
        viewModelScope.launch {
            currentSessionId
                .filter { it > 0L }
                .flatMapLatest { aiRepository.messages(it) }
                .collect { messages ->
                    _uiState.update { state ->
                        state.copy(
                            messages = messages.map { message ->
                                ChatMessageUi(
                                    message = message,
                                    actions = parseActions(message),
                                    toolTraces = traceOf(message, messages),
                                )
                            },
                        )
                    }
                }
        }
        viewModelScope.launch {
            combine(
                aiRepository.categories(isIncome = false),
                aiRepository.categories(isIncome = true),
            ) { expense, income -> expense to income }
                .collect { (expense, income) ->
                    _uiState.update {
                        it.copy(expenseCategories = expense, incomeCategories = income)
                    }
                }
        }
        refreshKeyState()
    }

    /**
     * 供卡片编辑表单新建分类。
     *
     * 设计成 suspend 而不是事件：对话框需要「成功就选中、失败就内联报错」的一次性结果，
     * 走事件还得把结果塞回 UiState 再关联到是哪张卡片的对话框，反而更绕。
     * 分类列表本身由 Room Flow 自动刷新，创建成功后不需要手动 reload。
     */
    suspend fun createCategory(name: String, emoji: String, isIncome: Boolean): Result<String> =
        aiRepository.addCategory(name, isIncome, emoji)

    fun onEvent(event: ChatUiEvent) {
        when (event) {
            is ChatUiEvent.Send -> send(event.text)

            is ChatUiEvent.SendImage -> sendImage(event.image, event.sourceUri)

            is ChatUiEvent.KeepScreenshot -> _uiState.update { it.copy(pendingDeleteUri = null) }

            is ChatUiEvent.ImageLoadFailed -> _uiState.update {
                it.copy(errorMessage = TransientMessage(event.message))
            }

            ChatUiEvent.Stop -> stop()
            ChatUiEvent.CompressClicked -> _uiState.update {
                it.copy(showCompressConfirm = true)
            }

            ChatUiEvent.CompressCancelled -> _uiState.update {
                it.copy(showCompressConfirm = false)
            }

            ChatUiEvent.CompressConfirmed -> {
                _uiState.update { it.copy(showCompressConfirm = false) }
                compress()
            }
            ChatUiEvent.NewSession -> viewModelScope.launch { switchToNewSession() }
            is ChatUiEvent.SwitchSession -> {
                currentSessionId.value = event.sessionId
                _uiState.update { it.copy(currentSessionId = event.sessionId) }
            }

            is ChatUiEvent.RenameSession -> viewModelScope.launch {
                aiRepository.renameSession(event.sessionId, event.title)
            }

            is ChatUiEvent.DeleteSession -> viewModelScope.launch {
                aiRepository.deleteSession(event.sessionId)
            }

            is ChatUiEvent.ConfirmAction -> viewModelScope.launch {
                aiRepository.confirmAction(event.messageId, event.actionIndex)
                    .onFailure { error ->
                        _uiState.update {
                            it.copy(errorMessage = TransientMessage(error.message ?: "保存失败"))
                        }
                    }
            }

            is ChatUiEvent.DismissAction -> viewModelScope.launch {
                aiRepository.dismissAction(event.messageId, event.actionIndex)
            }

            is ChatUiEvent.UpdateAction -> viewModelScope.launch {
                aiRepository.updateAction(event.messageId, event.actionIndex, event.action)
                    .onFailure { error ->
                        _uiState.update {
                            it.copy(errorMessage = TransientMessage(error.message ?: "修改失败"))
                        }
                    }
            }

            is ChatUiEvent.RequestDeleteAction -> _uiState.update {
                it.copy(pendingDelete = event.messageId to event.actionIndex)
            }

            ChatUiEvent.CancelDeleteAction -> _uiState.update { it.copy(pendingDelete = null) }

            ChatUiEvent.ErrorShown -> _uiState.update { it.copy(errorMessage = null) }

            ChatUiEvent.ConfigureClicked -> _effects.value = ChatUiEffect.NavigateToAiConfig

            ChatUiEvent.SettingsClicked -> _effects.value = ChatUiEffect.NavigateToSettings

            is ChatUiEvent.SuggestionClicked -> send(event.text)
        }
    }

    /** 设置页返回后重新判断 Key 是否可用（用户可能刚填完）。 */
    fun refreshKeyState() {
        val available = secrets.load().isNullOrBlank().not()
        _uiState.update { it.copy(hasApiKey = available) }
    }

    fun consumeEffect() {
        _effects.value = null
    }

    private fun send(text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        startTurn(isRecognizing = false) { sessionId -> aiRepository.send(sessionId, trimmed) }
    }

    /**
     * 发送截图，并在同一时刻把「待删除的原图」记下来——
     * 需求是「发送后立刻询问」，所以询问与识别并行，不阻塞模型返回。
     */
    private fun sendImage(image: ScreenshotImage, sourceUri: String?) {
        val started = startTurn(isRecognizing = true) { sessionId ->
            aiRepository.sendImage(sessionId, image)
        }
        if (!started) return
        val shouldAsk = sourceUri != null && aiSettings.current.askDeleteScreenshot
        _uiState.update {
            it.copy(pendingDeleteUri = sourceUri.takeIf { shouldAsk })
        }
    }

    /**
     * 一轮对话的公共外壳：发送态、流式文本、工具提示与错误处理。
     *
     * 文字与截图两条入口只有「调哪个 Repository 函数」不同，
     * 因此把状态机放在这里，避免两份几乎一样的 collect 逻辑走偏。
     *
     * @return 是否真的发起了这一轮（会话未就绪或正在发送时返回 false）。
     */
    private fun startTurn(
        isRecognizing: Boolean,
        turn: (sessionId: Long) -> Flow<ChatEvent>,
    ): Boolean {
        val state = _uiState.value
        if (state.isSending) return false
        val sessionId = state.currentSessionId
        if (sessionId <= 0L) return false

        sendingJob = viewModelScope.launch {
            val builder = StringBuilder()
            _uiState.update {
                it.copy(
                    isSending = true,
                    isRecognizing = isRecognizing,
                    streamingText = "",
                    activeTools = emptyList(),
                    errorMessage = null,
                )
            }
            try {
                turn(sessionId).collect { event ->
                    when (event) {
                        is ChatEvent.Delta -> {
                            builder.append(event.text)
                            _uiState.update { it.copy(streamingText = builder.toString()) }
                        }

                        is ChatEvent.ToolStarted -> _uiState.update {
                            it.copy(activeTools = it.activeTools + event.name)
                        }

                        is ChatEvent.ToolFinished -> _uiState.update {
                            it.copy(activeTools = it.activeTools - event.name)
                        }

                        is ChatEvent.Done -> finishSending()

                        is ChatEvent.Failed -> {
                            finishSending()
                            _uiState.update {
                                it.copy(errorMessage = TransientMessage(event.message))
                            }
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                finishSending()
                _uiState.update {
                    it.copy(errorMessage = TransientMessage(error.message ?: "对话失败"))
                }
            } finally {
                finishSending()
            }
        }
        return true
    }

    private fun stop() {
        sendingJob?.cancel()
        sendingJob = null
        finishSending()
    }

    private fun compress() {
        val sessionId = _uiState.value.currentSessionId
        if (sessionId <= 0L || _uiState.value.isCompressing) return
        viewModelScope.launch {
            _uiState.update { it.copy(isCompressing = true) }
            val result = aiRepository.compress(sessionId)
            _uiState.update {
                it.copy(
                    isCompressing = false,
                    errorMessage = result.fold(
                        onSuccess = { outcome ->
                            TransientMessage("已压缩 ${outcome.archivedCount} 条消息")
                        },
                        onFailure = { error ->
                            TransientMessage(error.message ?: "压缩失败")
                        },
                    ),
                )
            }
        }
    }

    private fun finishSending() {
        _uiState.update {
            it.copy(
                isSending = false,
                isRecognizing = false,
                streamingText = "",
                activeTools = emptyList(),
            )
        }
    }

    private suspend fun switchToNewSession() {
        val id = aiRepository.createSession()
        currentSessionId.value = id
        _uiState.update { it.copy(currentSessionId = id) }
    }

    /** 把 assistant 的 tool_calls 与本轮后续的 tool 结果配对。 */
    private fun traceOf(message: AiMessage, all: List<AiMessage>): List<ToolTrace> {
        if (message.role != AiMessage.ROLE_ASSISTANT) return emptyList()
        val raw = message.toolCallsJson?.takeIf { it.isNotBlank() } ?: return emptyList()
        val calls = runCatching { json.decodeFromString<List<ToolCall>>(raw) }.getOrNull()
            ?: return emptyList()
        if (calls.isEmpty()) return emptyList()

        val results = all
            .filter { it.role == AiMessage.ROLE_TOOL && it.toolCallId != null }
            .associateBy { it.toolCallId }

        return calls.map { call ->
            val result = results[call.id]?.content.orEmpty()
            ToolTrace(
                name = call.function.name,
                arguments = call.function.arguments,
                result = result,
                isError = result.contains("\"error\""),
            )
        }
    }

    private fun parseActions(message: AiMessage): List<PendingAction> {
        val raw = message.actionsJson?.takeIf { it.isNotBlank() } ?: return emptyList()
        return runCatching { json.decodeFromString<List<PendingAction>>(raw) }
            .getOrDefault(emptyList())
    }

    companion object {
        fun factory(
            aiRepository: AiRepository,
            aiSettings: AiSettings,
            secrets: SecretStore,
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer { ChatViewModel(aiRepository, aiSettings, secrets) }
        }
    }
}
