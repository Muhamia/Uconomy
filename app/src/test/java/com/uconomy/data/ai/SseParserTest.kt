package com.uconomy.data.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * SSE 解析与工具调用增量合并（纯 JVM，无网络、无 Android）。
 *
 * 这些用例覆盖真实厂商的差异：id 只在首片、name 拆片、usage 单独一帧、
 * 注释心跳、`[DONE]`、以及非法 JSON 不能把整轮对话炸掉。
 */
class SseParserTest {

    @Test
    fun `文本增量逐块解析`() {
        val events = SseParser.parse(
            """data: {"choices":[{"index":0,"delta":{"content":"你好"}}]}""",
        )

        assertEquals(1, events.size)
        assertEquals(ChatStreamEvent.TextDelta("你好"), events[0])
    }

    @Test
    fun `空行与注释心跳被忽略`() {
        assertTrue(SseParser.parse("").isEmpty())
        assertTrue(SseParser.parse("   ").isEmpty())
        assertTrue(SseParser.parse(": keep-alive").isEmpty())
        assertTrue(SseParser.parse("event: message").isEmpty())
    }

    @Test
    fun `DONE 表示流结束`() {
        assertEquals(listOf(ChatStreamEvent.Completed), SseParser.parse("data: [DONE]"))
    }

    @Test
    fun `usage 单独一帧也能解析`() {
        val events = SseParser.parse(
            """data: {"choices":[],"usage":{"prompt_tokens":120,"completion_tokens":35}}""",
        )

        assertEquals(listOf(ChatStreamEvent.Usage(120, 35)), events)
    }

    @Test
    fun `非法 JSON 不抛异常，只返回空事件`() {
        assertTrue(SseParser.parse("data: {not json}").isEmpty())
        assertTrue(SseParser.parse("""data: {"choices":"oops"}""").isEmpty())
    }

    @Test
    fun `工具调用分片按 index 合并成完整参数`() {
        val accumulator = ChatStreamAccumulator()

        listOf(
            """data: {"choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"id":"call_a","type":"function","function":{"name":"list_","arguments":"{\"from\":"}}]}}]}""",
            """data: {"choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"function":{"name":"bills","arguments":"\"2026-11-01\","}}]}}]}""",
            """data: {"choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"function":{"arguments":"\"to\":\"2026-11-15\"}"}}]}}]}""",
        ).forEach { line -> SseParser.parse(line).forEach(accumulator::accept) }

        val calls = accumulator.buildToolCalls()
        assertEquals(1, calls.size)
        assertEquals("call_a", calls[0].id)
        assertEquals("list_bills", calls[0].function.name)
        assertEquals("""{"from":"2026-11-01","to":"2026-11-15"}""", calls[0].function.arguments)
    }

    @Test
    fun `同一轮多个工具调用按 index 分开`() {
        val accumulator = ChatStreamAccumulator()

        SseParser.parse(
            """data: {"choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"id":"c0","function":{"name":"summarize","arguments":"{}"}},{"index":1,"id":"c1","function":{"name":"trend","arguments":"{}"}}]}}]}""",
        ).forEach(accumulator::accept)

        val calls = accumulator.buildToolCalls()
        assertEquals(listOf("c0", "c1"), calls.map { it.id })
        assertEquals(listOf("summarize", "trend"), calls.map { it.function.name })
    }

    @Test
    fun `缺少 id 时用 index 造稳定标识`() {
        val accumulator = ChatStreamAccumulator()

        SseParser.parse(
            """data: {"choices":[{"index":0,"delta":{"tool_calls":[{"index":2,"function":{"name":"trend","arguments":"{}"}}]}}]}""",
        ).forEach(accumulator::accept)

        assertEquals("call_2", accumulator.buildToolCalls().single().id)
    }

    @Test
    fun `没有 name 的空调用被丢弃`() {
        val accumulator = ChatStreamAccumulator()

        SseParser.parse(
            """data: {"choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"function":{"arguments":"{}"}}]}}]}""",
        ).forEach(accumulator::accept)

        assertTrue(accumulator.buildToolCalls().isEmpty())
    }

    @Test
    fun `文本与工具调用可以出现在同一帧`() {
        val events = SseParser.parse(
            """data: {"choices":[{"index":0,"delta":{"content":"我查一下","tool_calls":[{"index":0,"id":"c0","function":{"name":"summarize","arguments":"{"}}]}}]}""",
        )

        assertEquals(2, events.size)
        assertTrue(events[0] is ChatStreamEvent.TextDelta)
        assertTrue(events[1] is ChatStreamEvent.ToolCallDelta)
    }

    @Test
    fun `累加器汇总文本与用量`() {
        val accumulator = ChatStreamAccumulator()
        accumulator.accept(ChatStreamEvent.TextDelta("本月"))
        accumulator.accept(ChatStreamEvent.TextDelta("支出 1200 元"))
        accumulator.accept(ChatStreamEvent.Usage(80, 12))

        assertEquals("本月支出 1200 元", accumulator.content())
        assertEquals(ChatStreamEvent.Usage(80, 12), accumulator.usageOrNull())
        assertTrue(accumulator.buildToolCalls().isEmpty())
    }
}
