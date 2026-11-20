package com.uconomy.data.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 设置知识库与跳转标记的纯 JVM 契约。
 *
 * 这些内容会直接拼进 system prompt、决定卡片文案与按钮，写错了用户就会看到
 * 不存在的设置项或裸露的 `[[设置页:…]]`，因此在 JVM 上先卡住。
 */
class SettingsGuideTest {

    @Test
    fun `知识库覆盖四类设置入口与全部规则`() {
        val kb = SettingsGuide.SETTINGS_KB

        assertTrue(kb.contains("设置 → 自动记账"))
        assertTrue(kb.contains("设置 → AI"))
        assertTrue(kb.contains("设置 → 分类管理"))
        assertTrue(kb.contains("应用介绍"))
        assertTrue(kb.contains("使用说明QA"))
        assertTrue(kb.contains("propose_setting"))
        assertTrue(kb.contains("get_settings"))
        assertTrue(kb.contains(SettingsGuide.JUMP_PREFIX))
        SettingsGuide.Target.ALL.forEach { target ->
            assertTrue("规则里缺少跳转键 $target", kb.contains(target))
        }
    }

    @Test
    fun `布尔值兼容中文与 on off`() {
        val spec = SettingsGuide.specOf(SettingsGuide.AI_MISSED_REMINDER)!!

        assertEquals("true", SettingsGuide.normalize(spec, "开启").getOrThrow())
        assertEquals("false", SettingsGuide.normalize(spec, "关掉").getOrThrow())
        assertEquals("true", SettingsGuide.normalize(spec, "ON").getOrThrow())
        assertEquals("false", SettingsGuide.normalize(spec, "0").getOrThrow())
        assertTrue(SettingsGuide.normalize(spec, "也许").isFailure)
    }

    @Test
    fun `提醒时间补齐两位并拒绝越界值`() {
        val spec = SettingsGuide.specOf(SettingsGuide.AUTO_RECORD_REMIND_TIME)!!

        assertEquals("20:00", SettingsGuide.normalize(spec, "20:00").getOrThrow())
        assertEquals("09:05", SettingsGuide.normalize(spec, "9:5").getOrThrow())
        assertTrue(SettingsGuide.normalize(spec, "24:00").isFailure)
        assertTrue(SettingsGuide.normalize(spec, "20:60").isFailure)
        assertTrue(SettingsGuide.normalize(spec, "晚上八点").isFailure)
    }

    @Test
    fun `启动页只接受 home 与 chat`() {
        val spec = SettingsGuide.specOf(SettingsGuide.AI_START_PAGE)!!

        assertEquals("chat", SettingsGuide.normalize(spec, "CHAT").getOrThrow())
        assertEquals("home", SettingsGuide.normalize(spec, "home").getOrThrow())
        assertTrue(SettingsGuide.normalize(spec, "设置页").isFailure)
    }

    @Test
    fun `跳转标记被移除且只保留合法目标`() {
        val content = """
            打开「设置 → AI → API 配置」填写 Key。
            [[设置页:ai_config]]
            [[设置页:not_exist]]
        """.trimIndent()

        val parsed = SettingsGuide.parseJumps(content)

        assertEquals("打开「设置 → AI → API 配置」填写 Key。", parsed.text)
        assertEquals(listOf(SettingsGuide.Target.AI_CONFIG), parsed.targets)
        assertFalse(parsed.text.contains("[[设置页:"))
    }

    @Test
    fun `同一目标重复出现只保留一次`() {
        val parsed = SettingsGuide.parseJumps(
            "看这里[[设置页:ai]]再看[[设置页:ai]][[设置页:auto_record]]",
        )

        assertEquals(
            listOf(SettingsGuide.Target.AI, SettingsGuide.Target.AUTO_RECORD),
            parsed.targets,
        )
        assertEquals("看这里再看", parsed.text)
    }

    @Test
    fun `写错大小写或格式的标记也会从正文移除`() {
        val parsed = SettingsGuide.parseJumps(
            "去配置[[设置页:AI_CONFIG]]，再看[[设置页:]][[设置页:unknown]]",
        )

        assertEquals(emptyList<String>(), parsed.targets)
        assertEquals("去配置，再看", parsed.text)
        assertFalse(parsed.text.contains("[[设置页:"))
    }

    @Test
    fun `卡片文案与跳转按钮文案可读`() {
        assertEquals(
            "AI 漏记提醒：关闭",
            SettingsGuide.cardLine(SettingsGuide.AI_MISSED_REMINDER, "false"),
        )
        assertEquals(
            "启动时打开：AI 对话",
            SettingsGuide.cardLine(SettingsGuide.AI_START_PAGE, "chat"),
        )
        assertEquals(
            "提醒时间：20:00",
            SettingsGuide.cardLine(SettingsGuide.AUTO_RECORD_REMIND_TIME, "20:00"),
        )
        assertEquals("去「API 配置」页手动填写", SettingsGuide.targetLabel(SettingsGuide.Target.AI_CONFIG))
    }

    @Test
    fun `API Key 教程包含 DeepSeek 的完整步骤`() {
        val guide = SettingsGuide.API_KEY_GUIDE

        assertTrue(guide.contains("DeepSeek"))
        assertTrue(guide.contains("platform.deepseek.com"))
        assertTrue(guide.contains("实名认证"))
        assertTrue(guide.contains("创建 API Key"))
        assertTrue(guide.contains("只有这一次"))
        assertTrue(guide.contains("测试连接"))
    }
}
