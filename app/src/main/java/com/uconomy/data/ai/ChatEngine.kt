package com.uconomy.data.ai

import com.uconomy.data.model.AiMessage
import com.uconomy.data.model.PendingAction
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.encodeToString

/** 一条待落库的消息（由 `AiRepository` 统一写入，引擎不碰数据库）。 */
data class PendingMessage(
    val role: String,
    val content: String = "",
    val toolCallsJson: String? = null,
    val toolCallId: String? = null,
    val actionsJson: String? = null,
)

/** 一轮完整回合的产物：中间的工具往返 + 最终回答 + 卡片。 */
data class EngineTurn(
    val messages: List<PendingMessage>,
    val content: String,
    val actions: List<PendingAction>,
    val promptTokens: Long,
    val completionTokens: Long,
)

sealed interface EngineEvent {
    data class TextDelta(val text: String) : EngineEvent

    /** 供 UI 显示「正在查询账单…」，比空白等待更有反馈。 */
    data class ToolStarted(val name: String) : EngineEvent

    data class ToolFinished(val name: String, val summary: String) : EngineEvent

    data class Completed(val turn: EngineTurn) : EngineEvent

    data class Failed(val message: String) : EngineEvent
}

/**
 * 对话引擎：发请求 → 处理工具调用 → 再发请求，最多 [MAX_TOOL_ROUNDS] 轮。
 *
 * 不依赖 Repository / DAO：工具执行、上下文组装、网络都由构造参数注入，
 * 因此可以用假 [ChatClient] 在纯 JVM 上验证「工具循环上限」「卡片聚合」等行为。
 */
class ChatEngine(
    private val client: ChatClient,
    private val executor: ToolExecutor,
    private val contextBuilder: ContextBuilder = ContextBuilder(),
) {

    fun run(config: AiConfig, request: ContextRequest): Flow<EngineEvent> = flow {
        val messages = contextBuilder.build(request).toMutableList()
        val produced = mutableListOf<PendingMessage>()
        val actions = mutableListOf<PendingAction>()
        var promptTokens = 0L
        var completionTokens = 0L
        var rounds = 0

        while (true) {
            if (rounds >= MAX_TOOL_ROUNDS) {
                emit(
                    EngineEvent.Failed(
                        "工具调用超过 $MAX_TOOL_ROUNDS 轮，已停止。请把问题拆小一点再试。",
                    ),
                )
                return@flow
            }
            rounds++

            val accumulator = ChatStreamAccumulator()
            var failure: String? = null

            client.stream(
                ChatRequest(
                    model = config.model,
                    messages = messages.toList(),
                    tools = ToolRegistry.specs,
                    toolChoice = "auto",
                    stream = true,
                ),
            ).collect { event ->
                when (event) {
                    is ChatStreamEvent.TextDelta -> {
                        accumulator.accept(event)
                        emit(EngineEvent.TextDelta(event.text))
                    }

                    is ChatStreamEvent.Failed -> failure = event.message
                    else -> accumulator.accept(event)
                }
            }

            failure?.let {
                emit(EngineEvent.Failed(it))
                return@flow
            }

            accumulator.usageOrNull()?.let {
                promptTokens += it.promptTokens
                completionTokens += it.completionTokens
            }

            val content = accumulator.content()
            val toolCalls = accumulator.buildToolCalls()

            if (toolCalls.isEmpty()) {
                if (content.isBlank() && actions.isEmpty()) {
                    emit(EngineEvent.Failed("模型没有返回内容，请重试或换一个模型"))
                    return@flow
                }
                val finalContent = content.ifBlank { FALLBACK_WITH_CARDS }
                produced += PendingMessage(
                    role = AiMessage.ROLE_ASSISTANT,
                    content = finalContent,
                    actionsJson = actions.takeIf { it.isNotEmpty() }
                        ?.let { chatJson.encodeToString(it) },
                )
                emit(
                    EngineEvent.Completed(
                        EngineTurn(
                            messages = produced.toList(),
                            content = finalContent,
                            actions = actions.toList(),
                            promptTokens = promptTokens,
                            completionTokens = completionTokens,
                        ),
                    ),
                )
                return@flow
            }

            // 有工具调用：先把这条 assistant（可能带一句说明）记下来，再逐个执行。
            val toolCallsJson = chatJson.encodeToString(toolCalls)
            produced += PendingMessage(
                role = AiMessage.ROLE_ASSISTANT,
                content = content,
                toolCallsJson = toolCallsJson,
            )
            messages += ChatMessage(
                role = AiMessage.ROLE_ASSISTANT,
                content = content.ifEmpty { null },
                toolCalls = toolCalls,
            )

            toolCalls.forEach { call ->
                emit(EngineEvent.ToolStarted(call.function.name))
                val outcome = executor.execute(call.function.name, call.function.arguments)
                emit(EngineEvent.ToolFinished(call.function.name, outcome.content.take(PREVIEW_LIMIT)))

                produced += PendingMessage(
                    role = AiMessage.ROLE_TOOL,
                    content = outcome.content,
                    toolCallId = call.id,
                )
                messages += ChatMessage(
                    role = AiMessage.ROLE_TOOL,
                    content = outcome.content,
                    toolCallId = call.id,
                )
                if (outcome is ToolOutcome.Write) actions += outcome.action
            }
        }
    }

    private companion object {
        const val MAX_TOOL_ROUNDS = 5
        const val PREVIEW_LIMIT = 120
        const val FALLBACK_WITH_CARDS = "已为你准备好待确认的账目，请核对后确认。"
    }
}
