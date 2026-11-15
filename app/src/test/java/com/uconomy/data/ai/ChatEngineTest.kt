package com.uconomy.data.ai

import com.uconomy.data.model.AiMessage
import com.uconomy.data.model.PendingAction
import com.uconomy.data.repository.RepositoryTestBase
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 对话引擎：工具循环、卡片聚合、失败与轮数上限。
 *
 * 用假 [ChatClient] 按「第几次调用」返回预设事件，不碰网络；
 * 工具执行走真实 [ToolExecutor] + 内存 Room，因此「写工具不落库」也被顺带验证。
 */
class ChatEngineTest : RepositoryTestBase() {

    private val config = AiConfig(enabled = true, model = "test-model")

    private lateinit var executor: ToolExecutor

    @Before
    fun setUpExecutor() {
        executor = ToolExecutor(repository = repo, zone = zone, now = { now })
    }

    private class FakeChatClient(
        private val rounds: List<List<ChatStreamEvent>>,
    ) : ChatClient {
        var callCount = 0
            private set

        override fun stream(request: ChatRequest): Flow<ChatStreamEvent> = flow {
            val events = rounds.getOrElse(callCount) { emptyList() }
            callCount++
            events.forEach { emit(it) }
        }

        override suspend fun ping(): Result<Unit> = Result.success(Unit)
    }

    private fun engine(client: ChatClient) = ChatEngine(
        client = client,
        executor = executor,
        contextBuilder = ContextBuilder(zone = zone, now = { now }),
    )

    private fun request(text: String) = ContextRequest(
        history = emptyList(),
        userInput = text,
    )

    private fun addBillCall(
        index: Int = 0,
        arguments: String,
    ): ChatStreamEvent.ToolCallDelta = ChatStreamEvent.ToolCallDelta(
        index = index,
        id = "c$index",
        name = ToolRegistry.PROPOSE_ADD_BILL,
        argumentsFragment = arguments,
    )

    @Test
    fun `纯文本回答直接完成`() = runTest {
        val client = FakeChatClient(
            listOf(
                listOf(
                    ChatStreamEvent.TextDelta("本月支出 "),
                    ChatStreamEvent.TextDelta("1200 元"),
                    ChatStreamEvent.Usage(100, 20),
                    ChatStreamEvent.Completed,
                ),
            ),
        )

        val events = engine(client).run(config, request("这个月花了多少")).toList()

        val completed = events.filterIsInstance<EngineEvent.Completed>().single()
        assertEquals("本月支出 1200 元", completed.turn.content)
        assertTrue(completed.turn.actions.isEmpty())
        assertEquals(1, completed.turn.messages.size)
        assertEquals(AiMessage.ROLE_ASSISTANT, completed.turn.messages.single().role)
        assertEquals(100L, completed.turn.promptTokens)
        assertEquals(20L, completed.turn.completionTokens)
        assertEquals(1, client.callCount)
    }

    @Test
    fun `工具调用会产生 assistant-tool-assistant 三段并带出卡片`() = runTest {
        val client = FakeChatClient(
            listOf(
                listOf(
                    addBillCall(arguments = """{"amount":50,"category":"餐饮","is_income":false}"""),
                    ChatStreamEvent.Completed,
                ),
                listOf(
                    ChatStreamEvent.TextDelta("已经准备好卡片了"),
                    ChatStreamEvent.Completed,
                ),
            ),
        )

        val events = engine(client).run(config, request("昨天吃饭 50")).toList()

        val completed = events.filterIsInstance<EngineEvent.Completed>().single()
        assertEquals(2, client.callCount)
        assertEquals(3, completed.turn.messages.size)

        val assistant = completed.turn.messages[0]
        assertEquals(AiMessage.ROLE_ASSISTANT, assistant.role)
        assertTrue(assistant.toolCallsJson!!.contains(ToolRegistry.PROPOSE_ADD_BILL))

        val tool = completed.turn.messages[1]
        assertEquals(AiMessage.ROLE_TOOL, tool.role)
        assertEquals("c0", tool.toolCallId)

        val final = completed.turn.messages[2]
        assertEquals(AiMessage.ROLE_ASSISTANT, final.role)
        assertEquals("已经准备好卡片了", final.content)
        assertTrue(final.actionsJson!!.contains(PendingAction.TYPE_ADD))

        assertEquals(1, completed.turn.actions.size)
        assertEquals(50.0, completed.turn.actions.single().amount!!, 0.0001)

        // 写工具绝不能自己落库。
        assertEquals(0, repo.billsBetween(com.uconomy.data.model.dayOf(now, zone)).first().size)

        // UI 也收到了工具开始/结束事件。
        assertTrue(events.any { it is EngineEvent.ToolStarted })
        assertTrue(events.any { it is EngineEvent.ToolFinished })
    }

    @Test
    fun `工具报错会回给模型而不是中断对话`() = runTest {
        val client = FakeChatClient(
            listOf(
                listOf(
                    addBillCall(arguments = """{"amount":10,"category":"咖啡","is_income":false}"""),
                    ChatStreamEvent.Completed,
                ),
                listOf(
                    ChatStreamEvent.TextDelta("没有「咖啡」这个分类，要不要用餐饮？"),
                    ChatStreamEvent.Completed,
                ),
            ),
        )

        val events = engine(client).run(config, request("咖啡 10 块")).toList()

        val completed = events.filterIsInstance<EngineEvent.Completed>().single()
        val tool = completed.turn.messages.first { it.role == AiMessage.ROLE_TOOL }
        assertTrue(tool.content.contains("error"))
        assertTrue(tool.content.contains("不存在"))
        assertTrue(completed.turn.actions.isEmpty())
        assertEquals(2, client.callCount)
    }

    @Test
    fun `模型连续调用工具超过五轮时停止`() = runTest {
        val loop = listOf(
            ChatStreamEvent.ToolCallDelta(
                index = 0,
                id = "c0",
                name = ToolRegistry.LIST_BILLS,
                argumentsFragment = """{"from":"2026-11-12","to":"2026-11-12"}""",
            ),
            ChatStreamEvent.Completed,
        )
        val client = FakeChatClient(List(10) { loop })

        val events = engine(client).run(config, request("一直查")).toList()

        val failed = events.filterIsInstance<EngineEvent.Failed>().single()
        assertTrue(failed.message.contains("5 轮"))
        assertTrue(events.none { it is EngineEvent.Completed })
        assertEquals(5, client.callCount)
    }

    @Test
    fun `流式失败直接上报`() = runTest {
        val client = FakeChatClient(
            listOf(listOf(ChatStreamEvent.Failed("网络连接失败"))),
        )

        val events = engine(client).run(config, request("你好")).toList()

        val failed = events.filterIsInstance<EngineEvent.Failed>().single()
        assertEquals("网络连接失败", failed.message)
        assertTrue(events.none { it is EngineEvent.Completed })
    }

    @Test
    fun `只有卡片没有文字时补一句提示`() = runTest {
        val client = FakeChatClient(
            listOf(
                listOf(
                    addBillCall(arguments = """{"amount":20,"category":"餐饮","is_income":false}"""),
                    ChatStreamEvent.Completed,
                ),
                listOf(ChatStreamEvent.Completed),
            ),
        )

        val events = engine(client).run(config, request("记 20")).toList()

        val completed = events.filterIsInstance<EngineEvent.Completed>().single()
        assertTrue(completed.turn.content.isNotBlank())
        assertEquals(1, completed.turn.actions.size)
    }

}
