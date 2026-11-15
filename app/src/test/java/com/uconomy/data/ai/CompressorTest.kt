package com.uconomy.data.ai

import com.uconomy.data.model.AiMessage
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CompressorTest {

    private class CapturingClient(
        private val events: List<ChatStreamEvent>,
    ) : ChatClient {
        var lastRequest: ChatRequest? = null

        override fun stream(request: ChatRequest): Flow<ChatStreamEvent> = flow {
            lastRequest = request
            events.forEach { emit(it) }
        }

        override suspend fun ping(): Result<Unit> = Result.success(Unit)
    }

    private fun message(role: String, content: String, id: Long = 1) = AiMessage(
        id = id,
        sessionId = 1,
        role = role,
        content = content,
        createdAt = id,
    )

    private fun config() = AiConfig(model = "test-model")

    @Test
    fun `返回模型给出的摘要`() = runTest {
        val client = CapturingClient(
            listOf(ChatStreamEvent.TextDelta("用户主要关注餐饮支出"), ChatStreamEvent.Completed),
        )

        val result = Compressor(client).summarize(config(), "", listOf(message("user", "你好")))

        assertEquals("用户主要关注餐饮支出", result.getOrThrow())
    }

    @Test
    fun `没有消息时直接失败且不调用模型`() = runTest {
        val client = CapturingClient(emptyList())

        val result = Compressor(client).summarize(config(), "", emptyList())

        assertTrue(result.isFailure)
        assertEquals(null, client.lastRequest)
    }

    @Test
    fun `模型失败时透出原因`() = runTest {
        val client = CapturingClient(listOf(ChatStreamEvent.Failed("网络连接失败")))

        val result = Compressor(client).summarize(config(), "", listOf(message("user", "你好")))

        assertTrue(result.isFailure)
        assertEquals("网络连接失败", result.exceptionOrNull()?.message)
    }

    @Test
    fun `模型返回空文本时失败`() = runTest {
        val client = CapturingClient(listOf(ChatStreamEvent.Completed))

        val result = Compressor(client).summarize(config(), "", listOf(message("user", "你好")))

        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()?.message.orEmpty().contains("没有返回摘要"))
    }

    @Test
    fun `已有摘要会被一起送进请求`() = runTest {
        val client = CapturingClient(
            listOf(ChatStreamEvent.TextDelta("合并后的摘要"), ChatStreamEvent.Completed),
        )

        Compressor(client).summarize(
            config(),
            "旧的摘要内容",
            listOf(message("user", "新的一轮对话")),
        )

        val prompt = client.lastRequest!!.messages.single().content.orEmpty()
        assertTrue(prompt.contains("旧的摘要内容"))
        assertTrue(prompt.contains("新的一轮对话"))
    }

    @Test
    fun `超长摘要会被截断`() = runTest {
        val client = CapturingClient(
            listOf(ChatStreamEvent.TextDelta("啊".repeat(5_000)), ChatStreamEvent.Completed),
        )

        val result = Compressor(client).summarize(config(), "", listOf(message("user", "你好")))

        assertEquals(2_000, result.getOrThrow().length)
    }

    @Test
    fun `请求使用非零温度以便稳定复述`() = runTest {
        val client = CapturingClient(
            listOf(ChatStreamEvent.TextDelta("摘要"), ChatStreamEvent.Completed),
        )

        Compressor(client).summarize(config(), "", listOf(message("user", "你好")))

        assertEquals(0.2, client.lastRequest!!.temperature!!, 0.0001)
        assertEquals("test-model", client.lastRequest!!.model)
    }

    @Test
    fun `工具调用消息不会导致摘要请求为空`() = runTest {
        val client = CapturingClient(
            listOf(ChatStreamEvent.TextDelta("摘要"), ChatStreamEvent.Completed),
        )

        val toolMessage = AiMessage(
            id = 2,
            sessionId = 1,
            role = AiMessage.ROLE_ASSISTANT,
            toolCallsJson = """[{"id":"c1","type":"function","function":{"name":"list_bills","arguments":"{}"}}]""",
            createdAt = 2,
        )

        val result = Compressor(client).summarize(config(), "", listOf(toolMessage))

        assertTrue(result.isSuccess)
        assertTrue(client.lastRequest!!.messages.single().content.orEmpty().contains("[工具调用]"))
    }
}
