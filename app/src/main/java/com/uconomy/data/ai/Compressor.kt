package com.uconomy.data.ai

import com.uconomy.data.model.AiMessage
import kotlinx.coroutines.flow.collect

/**
 * 手动压缩：把「较早的对话」交给模型总结成一段摘要。
 *
 * 只负责调模型出文本；写库（summary + archived）由 `AiRepository.compress` 在事务里完成，
 * 这样压缩失败时不会留下「摘要写了、消息却没归档」的半成品。
 */
class Compressor(private val client: ChatClient) {

    suspend fun summarize(
        config: AiConfig,
        previousSummary: String,
        messages: List<AiMessage>,
    ): Result<String> {
        if (messages.isEmpty()) {
            return Result.failure(IllegalArgumentException("没有可压缩的消息"))
        }

        val prompt = buildString {
            appendLine("请把下面这段记账助手的对话压缩成一段简洁摘要。要求：")
            appendLine("1. 保留用户的目标、偏好与约束（如预算、固定支出、忌口）；")
            appendLine("2. 保留已确认的结论与待办，不要罗列每一笔明细金额；")
            appendLine("3. 用简体中文，只输出摘要正文，不要加标题或客套话；")
            appendLine("4. 控制在 500 字以内。")
            if (previousSummary.isNotBlank()) {
                appendLine()
                appendLine("已有摘要（请合并，不要丢弃其中仍然有效的信息）：")
                appendLine(previousSummary.trim())
            }
            appendLine()
            appendLine("对话记录：")
            messages.forEach { message ->
                val text = message.content.ifBlank {
                    // 工具调用没有正文，用一句占位让模型知道这里发生过什么。
                    if (message.toolCallsJson != null) "[工具调用]" else ""
                }
                if (text.isNotBlank()) {
                    appendLine("${message.role}: ${text.take(MAX_MESSAGE_CHARS)}")
                }
            }
        }

        val request = ChatRequest(
            model = config.model,
            messages = listOf(ChatMessage(role = AiMessage.ROLE_USER, content = prompt)),
            stream = true,
            temperature = 0.2,
        )

        val accumulator = ChatStreamAccumulator()
        var failure: String? = null
        client.stream(request).collect { event ->
            when (event) {
                is ChatStreamEvent.Failed -> failure = event.message
                else -> accumulator.accept(event)
            }
        }

        failure?.let { return Result.failure(IllegalStateException(it)) }

        val text = accumulator.content().trim()
        if (text.isEmpty()) {
            return Result.failure(IllegalStateException("模型没有返回摘要，请重试"))
        }
        return Result.success(text.take(MAX_SUMMARY_CHARS))
    }

    private companion object {
        /** 单条消息进入摘要请求时的截断长度，避免压缩本身把上下文撑爆。 */
        const val MAX_MESSAGE_CHARS = 500
        const val MAX_SUMMARY_CHARS = 2_000
    }
}
