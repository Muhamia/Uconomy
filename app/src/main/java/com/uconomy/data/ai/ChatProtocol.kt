package com.uconomy.data.ai

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * OpenAI Chat Completions 协议的数据结构。
 *
 * 只覆盖本应用用到的字段；`ignoreUnknownKeys` 让厂商新增字段不会导致解析失败。
 */
@OptIn(ExperimentalSerializationApi::class)
internal val chatJson: Json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    // 不输出 null 字段：assistant 的 tool_calls 消息不应该带 "tool_call_id": null。
    explicitNulls = false
}

@Serializable
data class ChatRequest(
    val model: String,
    val messages: List<ChatMessage>,
    val tools: List<ToolSpec>? = null,
    @SerialName("tool_choice") val toolChoice: String? = null,
    val stream: Boolean = true,
    val temperature: Double? = null,
    @SerialName("max_tokens") val maxTokens: Int? = null,
)

@Serializable
data class ChatMessage(
    val role: String,
    val content: String? = null,
    @SerialName("tool_calls") val toolCalls: List<ToolCall>? = null,
    @SerialName("tool_call_id") val toolCallId: String? = null,
)

@Serializable
data class ToolCall(
    val id: String,
    val type: String = "function",
    val function: ToolFunction,
)

@Serializable
data class ToolFunction(
    val name: String,
    val arguments: String,
)

@Serializable
data class ToolSpec(
    val type: String = "function",
    val function: FunctionSpec,
)

@Serializable
data class FunctionSpec(
    val name: String,
    val description: String,
    val parameters: JsonObject,
)

/** 流式响应中只暴露引擎需要的东西。 */
sealed interface ChatStreamEvent {
    data class TextDelta(val text: String) : ChatStreamEvent

    /**
     * 工具调用的一个增量片段。
     *
     * `index` 是同一轮里的序号；不同厂商对 `id` / `name` 的重复下发方式不同，
     * 累加规则见 [ToolCallAccumulator]。
     */
    data class ToolCallDelta(
        val index: Int,
        val id: String?,
        val name: String?,
        val argumentsFragment: String?,
    ) : ChatStreamEvent

    data class Usage(val promptTokens: Long, val completionTokens: Long) : ChatStreamEvent

    /** 网络、鉴权或服务端错误。UI 直接展示 [message]，不重试由上层决定。 */
    data class Failed(val message: String) : ChatStreamEvent

    data object Completed : ChatStreamEvent
}

/**
 * 把 `data:` 行解析成事件。
 *
 * 独立成纯函数是为了可单测：半包、多行、空 delta、`[DONE]`、usage 帧都能直接覆盖，
 * 不需要起网络或假服务器。
 */
internal object SseParser {

    private const val DATA_PREFIX = "data:"

    fun parse(line: String): List<ChatStreamEvent> {
        val trimmed = line.trim()
        // 空行是事件分隔符，":" 开头是 SSE 注释/心跳。
        if (trimmed.isEmpty() || trimmed.startsWith(":")) return emptyList()
        if (!trimmed.startsWith(DATA_PREFIX)) return emptyList()

        val data = trimmed.removePrefix(DATA_PREFIX).trim()
        if (data.isEmpty()) return emptyList()
        if (data == "[DONE]") return listOf(ChatStreamEvent.Completed)

        val root = runCatching { chatJson.parseToJsonElement(data).jsonObject }.getOrNull()
            ?: return emptyList()

        val events = mutableListOf<ChatStreamEvent>()

        root["usage"]?.let { usageElement ->
            val usage = usageElement as? JsonObject ?: return@let
            val prompt = usage["prompt_tokens"]?.jsonPrimitive?.intOrNull?.toLong() ?: 0L
            val completion = usage["completion_tokens"]?.jsonPrimitive?.intOrNull?.toLong() ?: 0L
            if (prompt > 0 || completion > 0) {
                events += ChatStreamEvent.Usage(prompt, completion)
            }
        }

        val choices = root["choices"] as? JsonArray
        val delta = choices?.firstOrNull()?.jsonObject?.get("delta") as? JsonObject
        if (delta != null) {
            delta["content"]?.jsonPrimitive?.contentOrNull
                ?.takeIf { it.isNotEmpty() }
                ?.let { events += ChatStreamEvent.TextDelta(it) }

            (delta["tool_calls"] as? JsonArray)?.forEach { element ->
                val call = element.jsonObject
                val index = call["index"]?.jsonPrimitive?.intOrNull ?: 0
                val function = call["function"] as? JsonObject
                events += ChatStreamEvent.ToolCallDelta(
                    index = index,
                    id = call["id"]?.jsonPrimitive?.contentOrNull,
                    name = function?.get("name")?.jsonPrimitive?.contentOrNull,
                    argumentsFragment = function?.get("arguments")?.jsonPrimitive?.contentOrNull,
                )
            }
        }

        return events
    }
}

/**
 * 按 `index` 归并工具调用增量。
 *
 * 兼容三种真实厂商行为：
 * - 每个分片都带 `id`（OpenAI）；
 * - 只有首片带 `id`（部分国内厂商）；
 * - `name` 被拆成多片下发（少数网关）。
 *
 * 规则：`id` 取首个非空值，`name` 与 `arguments` 一律追加。
 */
internal class ToolCallAccumulator {

    private class MutableCall {
        var id: String? = null
        var name: String = ""
        val arguments = StringBuilder()
    }

    private val calls = linkedMapOf<Int, MutableCall>()

    fun apply(delta: ChatStreamEvent.ToolCallDelta) {
        val call = calls.getOrPut(delta.index) { MutableCall() }
        if (call.id.isNullOrBlank() && !delta.id.isNullOrBlank()) call.id = delta.id
        if (!delta.name.isNullOrBlank()) call.name += delta.name
        if (!delta.argumentsFragment.isNullOrBlank()) call.arguments.append(delta.argumentsFragment)
    }

    fun build(): List<ToolCall> = calls.entries.mapNotNull { (index, call) ->
        val name = call.name.trim()
        if (name.isEmpty()) return@mapNotNull null
        ToolCall(
            // 个别网关不给 id：用 index 造一个稳定标识，保证 tool 结果能对回去。
            id = call.id?.takeIf { it.isNotBlank() } ?: "call_$index",
            function = ToolFunction(name = name, arguments = call.arguments.toString()),
        )
    }
}

/** 把一整轮流式片段累积成「文本 + 工具调用 + 用量」。 */
internal class ChatStreamAccumulator {

    private val text = StringBuilder()
    private val toolCalls = ToolCallAccumulator()
    private var usage: ChatStreamEvent.Usage? = null

    fun accept(event: ChatStreamEvent) {
        when (event) {
            is ChatStreamEvent.TextDelta -> text.append(event.text)
            is ChatStreamEvent.ToolCallDelta -> toolCalls.apply(event)
            is ChatStreamEvent.Usage -> usage = event
            is ChatStreamEvent.Failed -> Unit
            ChatStreamEvent.Completed -> Unit
        }
    }

    fun content(): String = text.toString()

    fun buildToolCalls(): List<ToolCall> = toolCalls.build()

    fun usageOrNull(): ChatStreamEvent.Usage? = usage
}
