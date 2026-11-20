package com.uconomy.data.ai

import com.uconomy.data.model.AiMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.OffsetDateTime
import java.time.ZoneId

/**
 * 上下文组装（纯 JVM）。
 *
 * 重点覆盖两个会导致 400 的历史裁剪问题：
 * - 窗口不能把 assistant 的 tool_calls 和对应 tool 结果切开；
 * - 崩溃留下的「只有 tool_calls 没有结果」的半截记录必须整段丢弃。
 */
class ContextBuilderTest {

    private val zone: ZoneId = ZoneId.of("Asia/Shanghai")
    private val now: Long = OffsetDateTime.parse("2026-11-12T12:00:00+08:00")
        .toInstant().toEpochMilli()

    private val builder = ContextBuilder(zone = zone, now = { now })

    private fun message(
        id: Long,
        role: String,
        content: String = "",
        toolCallsJson: String? = null,
        toolCallId: String? = null,
    ) = AiMessage(
        id = id,
        sessionId = 1,
        role = role,
        content = content,
        toolCallsJson = toolCallsJson,
        toolCallId = toolCallId,
        createdAt = id,
    )

    private fun toolCalls(vararg ids: String): String = ids.joinToString(
        prefix = "[",
        postfix = "]",
    ) { id ->
        """{"id":"$id","type":"function","function":{"name":"list_bills","arguments":"{}"}}"""
    }

    @Test
    fun `system prompt 包含当前日期、收支、分类与规则`() {
        val messages = builder.build(
            ContextRequest(
                history = emptyList(),
                snapshot = WalletSnapshot(
                    monthIncome = 8000.0,
                    monthExpense = 2300.5,
                    weekExpense = 600.0,
                    topCategories = listOf("餐饮" to 800.0, "交通" to 200.0),
                    pendingCount = 3,
                ),
                expenseCategories = listOf("餐饮", "交通"),
                incomeCategories = listOf("工资"),
                userInput = "这个月花了多少",
            ),
        )

        val system = messages.first()
        assertEquals(AiMessage.ROLE_SYSTEM, system.role)
        val text = system.content.orEmpty()
        assertTrue(text.contains("2026-11-12"))
        assertTrue(text.contains("8000.00"))
        assertTrue(text.contains("2300.50"))
        assertTrue(text.contains("结余 5699.50"))
        assertTrue(text.contains("餐饮 800.00"))
        assertTrue(text.contains("待归类账单：3 条"))
        assertTrue(text.contains("可用支出分类：餐饮、交通"))
        assertTrue(text.contains("可用收入分类：工资"))
        assertTrue(text.contains("propose_"))
    }

    @Test
    fun `system prompt 注入设置目录与跳转协议`() {
        val text = builder.build(
            ContextRequest(history = emptyList(), userInput = "怎么设置 API Key"),
        ).first().content.orEmpty()

        assertTrue(text.contains("设置目录"))
        assertTrue(text.contains("设置 → 自动记账"))
        assertTrue(text.contains("设置 → AI"))
        assertTrue(text.contains("API 配置"))
        assertTrue(text.contains(ToolRegistry.GET_SETTINGS))
        assertTrue(text.contains(ToolRegistry.PROPOSE_SETTING))
        assertTrue(text.contains(SettingsGuide.JUMP_PREFIX))
    }

    @Test
    fun `记忆与摘要都进入 system`() {
        val messages = builder.build(
            ContextRequest(
                history = emptyList(),
                memory = "房租每月 1 号 3000 元，别提醒我这是漏记。",
                summary = "用户本月重点关注餐饮支出。",
                userInput = "继续",
            ),
        )

        val text = messages.first().content.orEmpty()
        assertTrue(text.contains("用户长期记忆"))
        assertTrue(text.contains("房租每月 1 号 3000"))
        assertTrue(text.contains("此前对话摘要"))
        assertTrue(text.contains("用户本月重点关注餐饮支出"))
    }

    @Test
    fun `空记忆与空摘要不产生多余段落`() {
        val text = builder.build(
            ContextRequest(history = emptyList(), userInput = "你好"),
        ).first().content.orEmpty()

        assertFalse(text.contains("用户长期记忆"))
        assertFalse(text.contains("此前对话摘要"))
    }

    @Test
    fun `用户输入始终是最后一条`() {
        val messages = builder.build(
            ContextRequest(
                history = listOf(message(1, AiMessage.ROLE_USER, "之前的话")),
                userInput = "  现在的问题  ",
            ),
        )

        assertEquals(AiMessage.ROLE_USER, messages.last().role)
        assertEquals("现在的问题", messages.last().content)
    }

    @Test
    fun `截图只挂在最后一条用户消息上并追加识别规则`() {
        val messages = builder.build(
            ContextRequest(
                history = listOf(message(1, AiMessage.ROLE_USER, "早上好")),
                userInput = "识别这张截图",
                imageDataUrl = "data:image/jpeg;base64,QUJD",
            ),
        )

        val last = messages.last()
        assertEquals(AiMessage.ROLE_USER, last.role)
        assertEquals("data:image/jpeg;base64,QUJD", last.imageDataUrl)
        // 历史消息永远不带图，否则每轮都会把几 MB 的 base64 重新发一遍。
        assertTrue(messages.drop(1).dropLast(1).all { it.imageDataUrl == null })
        assertTrue(messages.first().content.orEmpty().contains("截图"))
    }

    @Test
    fun `纯文字对话不注入截图规则`() {
        val system = builder.build(ContextRequest(history = emptyList(), userInput = "你好"))
            .first().content.orEmpty()

        assertFalse(system.contains("本轮用户发来了一张支付/账单截图"))
    }

    @Test
    fun `历史只保留最近十条`() {
        val history = (1L..20L).map { message(it, AiMessage.ROLE_USER, "第 $it 条") }

        val messages = builder.build(ContextRequest(history = history, userInput = "新问题"))

        // 1 条 system + 10 条历史 + 1 条用户输入
        assertEquals(12, messages.size)
        assertEquals("第 11 条", messages[1].content)
        assertEquals("第 20 条", messages[10].content)
    }

    @Test
    fun `裁剪窗口落在 tool 上时向前扩展到对应 assistant`() {
        val history = mutableListOf<AiMessage>()
        history += message(1, AiMessage.ROLE_USER, "早")
        history += message(2, AiMessage.ROLE_ASSISTANT, "早呀")
        history += message(3, AiMessage.ROLE_ASSISTANT, toolCallsJson = toolCalls("c1"))
        history += message(4, AiMessage.ROLE_TOOL, """{"count":0}""", toolCallId = "c1")
        (5L..13L).forEach { history += message(it, AiMessage.ROLE_USER, "第 $it 条") }

        val messages = builder.build(ContextRequest(history = history, userInput = "新问题"))

        // 第一条历史必须是带 tool_calls 的 assistant，而不是孤立的 tool。
        assertEquals(AiMessage.ROLE_ASSISTANT, messages[1].role)
        assertEquals(1, messages[1].toolCalls?.size)
        assertEquals(AiMessage.ROLE_TOOL, messages[2].role)
        assertEquals("c1", messages[2].toolCallId)
    }

    @Test
    fun `缺少工具结果的半截 assistant 被整段丢弃`() {
        val history = listOf(
            message(1, AiMessage.ROLE_USER, "查一下"),
            message(2, AiMessage.ROLE_ASSISTANT, toolCallsJson = toolCalls("c1")),
            // 进程被杀：没有 id=3 的 tool 结果
            message(4, AiMessage.ROLE_USER, "还在吗"),
        )

        val messages = builder.build(ContextRequest(history = history, userInput = "继续"))

        assertEquals(4, messages.size) // system + 两条 user + 本轮输入
        assertTrue(messages.drop(1).all { it.role == AiMessage.ROLE_USER })
    }

    @Test
    fun `孤立的 tool 消息被丢弃`() {
        val history = listOf(
            message(1, AiMessage.ROLE_TOOL, """{"count":0}""", toolCallId = "c1"),
            message(2, AiMessage.ROLE_USER, "你好"),
        )

        val messages = builder.build(ContextRequest(history = history, userInput = "在吗"))

        assertEquals(3, messages.size)
        assertTrue(messages.drop(1).all { it.role == AiMessage.ROLE_USER })
    }

    @Test
    fun `完整的工具往返会原样保留`() {
        val history = listOf(
            message(1, AiMessage.ROLE_USER, "查账单"),
            message(2, AiMessage.ROLE_ASSISTANT, toolCallsJson = toolCalls("c1", "c2")),
            message(3, AiMessage.ROLE_TOOL, """{"a":1}""", toolCallId = "c1"),
            message(4, AiMessage.ROLE_TOOL, """{"b":2}""", toolCallId = "c2"),
            message(5, AiMessage.ROLE_ASSISTANT, "查到了"),
        )

        val messages = builder.build(ContextRequest(history = history, userInput = "继续"))

        assertEquals(7, messages.size)
        assertEquals(2, messages[2].toolCalls?.size)
        assertEquals(setOf("c1", "c2"), messages.drop(3).take(2).mapNotNull { it.toolCallId }.toSet())
    }
}
