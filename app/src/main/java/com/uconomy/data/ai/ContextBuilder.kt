package com.uconomy.data.ai

import com.uconomy.data.model.AiMessage
import kotlinx.serialization.decodeFromString
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** 注入 system prompt 的「钱包快照」，让常见问题不必先调工具。 */
data class WalletSnapshot(
    val monthIncome: Double = 0.0,
    val monthExpense: Double = 0.0,
    val weekExpense: Double = 0.0,
    /** 近 7 天支出 Top5：分类名 → 金额，已按金额降序。 */
    val topCategories: List<Pair<String, Double>> = emptyList(),
    val pendingCount: Int = 0,
) {
    val monthBalance: Double get() = monthIncome - monthExpense
}

data class ContextRequest(
    val history: List<AiMessage>,
    val summary: String = "",
    val memory: String = "",
    val snapshot: WalletSnapshot = WalletSnapshot(),
    val expenseCategories: List<String> = emptyList(),
    val incomeCategories: List<String> = emptyList(),
    val userInput: String,
    /**
     * 本轮要一并交给模型识别的截图（data URL）。为 null 时是纯文本对话。
     *
     * 只影响「本轮最后一条 user 消息」：历史消息永远是文字，图片不会重复上传。
     */
    val imageDataUrl: String? = null,
)

/**
 * 把「记忆 + 消费画像 + 摘要 + 最近消息 + 本轮输入」拼成一次请求。
 *
 * 纯函数，可以在 JVM 上直接断言拼出来的内容。
 *
 * 两个必须处理的边界：
 * 1. **历史裁剪不能切断工具调用**：assistant 的 `tool_calls` 后面必须紧跟对应 `tool` 消息，
 *    否则 OpenAI 兼容服务端会直接返回 400；
 * 2. 崩溃可能留下「只有 tool_calls、没有工具结果」的半截记录，这类消息必须整段丢弃。
 */
class ContextBuilder(
    private val zone: ZoneId = ZoneId.systemDefault(),
    private val now: () -> Long = { System.currentTimeMillis() },
) {

    fun build(request: ContextRequest): List<ChatMessage> {
        val messages = mutableListOf<ChatMessage>()
        messages += ChatMessage(
            role = AiMessage.ROLE_SYSTEM,
            content = systemPrompt(request),
        )
        selectHistory(request.history).forEach { messages += it.toChatMessage() }
        messages += ChatMessage(
            role = AiMessage.ROLE_USER,
            content = request.userInput.trim(),
            imageDataUrl = request.imageDataUrl,
        )
        return messages
    }

    private fun systemPrompt(request: ContextRequest): String {
        val snapshot = request.snapshot
        val time = Instant.ofEpochMilli(now()).atZone(zone)
        return buildString {
            appendLine("你是 Uconomy 的记账助手，帮助用户记录和分析个人收支。")
            appendLine()
            appendLine("当前时间：${time.format(DATE_TIME_FORMAT)}（${zone.id}）")
            appendLine(
                "本月：收入 ${money(snapshot.monthIncome)} 元，" +
                    "支出 ${money(snapshot.monthExpense)} 元，" +
                    "结余 ${money(snapshot.monthBalance)} 元",
            )
            appendLine("本周支出：${money(snapshot.weekExpense)} 元")
            if (snapshot.topCategories.isNotEmpty()) {
                appendLine(
                    "近 7 天支出前 ${snapshot.topCategories.size}：" +
                        snapshot.topCategories.joinToString("、") { (name, amount) ->
                            "$name ${money(amount)} 元"
                        },
                )
            }
            appendLine("待归类账单：${snapshot.pendingCount} 条")
            if (request.expenseCategories.isNotEmpty()) {
                appendLine("可用支出分类：${request.expenseCategories.joinToString("、")}")
            }
            if (request.incomeCategories.isNotEmpty()) {
                appendLine("可用收入分类：${request.incomeCategories.joinToString("、")}")
            }
            appendLine()
            appendLine(SettingsGuide.SETTINGS_KB)
            if (request.memory.isNotBlank()) {
                appendLine()
                appendLine("用户长期记忆（由用户与历史对话沉淀，可信但不要外传）：")
                appendLine(request.memory.trim())
            }
            if (request.summary.isNotBlank()) {
                appendLine()
                appendLine("此前对话摘要：")
                appendLine(request.summary.trim())
            }
            if (!request.imageDataUrl.isNullOrBlank()) {
                appendLine()
                appendLine("本轮用户发来了一张支付/账单截图，请先从图中识别交易信息：")
                appendLine("1. 逐笔识别交易时间（日期，能看清就带时刻）、金额、收/支方向与商户或用途；有多笔就逐笔处理，不要合并；")
                appendLine("2. 每一笔都调用 propose_add_bill 生成待确认卡片，不要只用文字作答；")
                appendLine("3. 金额取图中显示的实付金额；日期用图上的日期与时间，看不清就不传 time；")
                appendLine("4. 商户名写进 note，分类必须从上面的可用分类中选择；")
                appendLine("5. 图中没有可识别的交易时如实说明，绝不编造金额。")
            }
            appendLine()
            appendLine("规则：")
            appendLine("1. 金额单位是元，日期格式统一 YYYY-MM-DD；")
            appendLine("2. 需要账目数据时调用工具，不要凭空编造数字；")
            appendLine("3. 新增、修改、删除账目必须调用 propose_* 工具生成待确认卡片，绝不声称「已经记好了」；")
            appendLine("4. 分类必须从上面列出的可用分类中选择，不要自造；")
            appendLine("5. 先给结论再给依据，回答简洁；用户的 AA/分摊请求要先算清用户实际承担金额；")
            appendLine("6. 用简体中文回答。")
        }
    }

    /**
     * 取最近 [MAX_HISTORY] 条可安全发送的消息。
     *
     * 顺序：先丢掉结构不完整的工具调用片段，再从末尾取窗口，
     * 最后把窗口头部孤立的 `tool` 消息向前扩到它的 assistant 调用。
     */
    private fun selectHistory(history: List<AiMessage>): List<AiMessage> {
        val safe = sanitizeToolCalls(history)
        if (safe.size <= MAX_HISTORY) return safe

        var start = safe.size - MAX_HISTORY
        while (start > 0 && safe[start].role == AiMessage.ROLE_TOOL) start--
        return safe.subList(start, safe.size)
    }

    /**
     * 丢弃「有 tool_calls 但缺少对应 tool 结果」的 assistant 段，以及孤立的 tool 消息。
     *
     * 这类数据只会在「模型刚返回工具调用、进程就被杀」时产生；
     * 原样发给服务端会得到 400（tool_call_id 无对应结果）。
     */
    private fun sanitizeToolCalls(history: List<AiMessage>): List<AiMessage> {
        val result = mutableListOf<AiMessage>()
        var index = 0
        while (index < history.size) {
            val message = history[index]
            if (message.role == AiMessage.ROLE_TOOL) {
                // 没有前置 assistant 的孤立结果，直接跳过。
                index++
                continue
            }
            val calls = message.toolCalls()
            if (message.role != AiMessage.ROLE_ASSISTANT || calls.isEmpty()) {
                result += message
                index++
                continue
            }

            val following = mutableListOf<AiMessage>()
            var cursor = index + 1
            while (cursor < history.size && history[cursor].role == AiMessage.ROLE_TOOL) {
                following += history[cursor]
                cursor++
            }
            val answered = following.mapNotNull { it.toolCallId }.toSet()
            val complete = calls.all { it.id in answered }
            if (complete) {
                result += message
                result += following
            }
            index = cursor
        }
        return result
    }

    private fun AiMessage.toolCalls(): List<ToolCall> {
        val json = toolCallsJson?.takeIf { it.isNotBlank() } ?: return emptyList()
        return runCatching { chatJson.decodeFromString<List<ToolCall>>(json) }.getOrDefault(emptyList())
    }

    private fun AiMessage.toChatMessage(): ChatMessage = ChatMessage(
        role = role,
        content = content.ifEmpty { null },
        toolCalls = toolCalls().takeIf { it.isNotEmpty() },
        toolCallId = toolCallId,
    )

    private fun money(value: Double): String = String.format(Locale.US, "%.2f", value)

    private companion object {
        const val MAX_HISTORY = 10
        val DATE_TIME_FORMAT: DateTimeFormatter =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm EEEE", Locale.CHINA)
    }
}
