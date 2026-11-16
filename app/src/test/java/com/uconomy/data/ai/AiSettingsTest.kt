package com.uconomy.data.ai

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AiSettingsTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Before
    fun clearPrefs() {
        context.getSharedPreferences(AiSettings.FILE_NAME, Context.MODE_PRIVATE)
            .edit().clear().commit()
    }

    @Test
    fun `默认值：AI 关闭、漏记提醒开启、启动页为首页`() {
        val config = AiSettings(context).current

        assertFalse(config.enabled)
        assertTrue(config.missedReminderEnabled)
        assertEquals(AiStartPage.HOME, config.startPage)
        assertEquals(AiConfig.DEFAULT_BASE_URL, config.baseUrl)
        assertEquals(AiConfig.DEFAULT_MODEL, config.model)
        assertFalse(config.privacyAccepted)
        assertEquals(0L, config.totalTokens)
    }

    @Test
    fun `写入后新实例能读到同一份配置`() {
        AiSettings(context).apply {
            setEnabled(true)
            setMissedReminderEnabled(false)
            setStartPage(AiStartPage.CHAT)
            setBaseUrl("https://example.com/v1/")
            setModel("custom-model")
            setPrivacyAccepted(true)
        }

        val reloaded = AiSettings(context).current
        assertTrue(reloaded.enabled)
        assertFalse(reloaded.missedReminderEnabled)
        assertEquals(AiStartPage.CHAT, reloaded.startPage)
        assertEquals("https://example.com/v1/", reloaded.baseUrl)
        assertEquals("custom-model", reloaded.model)
        assertTrue(reloaded.privacyAccepted)
    }

    @Test
    fun `chatCompletionsUrl 兼容尾部斜杠与完整路径`() {
        assertEquals(
            "https://api.deepseek.com/v1/chat/completions",
            AiConfig(baseUrl = "https://api.deepseek.com/v1").chatCompletionsUrl,
        )
        assertEquals(
            "https://api.deepseek.com/v1/chat/completions",
            AiConfig(baseUrl = "https://api.deepseek.com/v1///").chatCompletionsUrl,
        )
        assertEquals(
            "https://api.deepseek.com/v1/chat/completions",
            AiConfig(baseUrl = "https://api.deepseek.com/v1/chat/completions").chatCompletionsUrl,
        )
    }

    @Test
    fun `token 用量按轮累加`() {
        val settings = AiSettings(context)
        settings.addTokenUsage(100, 20)
        settings.addTokenUsage(50, 10)

        assertEquals(150L, settings.current.totalPromptTokens)
        assertEquals(30L, settings.current.totalCompletionTokens)
        assertEquals(180L, settings.current.totalTokens)
    }

    @Test
    fun `空白的 baseUrl 与 model 回退到默认值`() {
        AiSettings(context).apply {
            setBaseUrl("   ")
            setModel("")
        }

        val config = AiSettings(context).current
        assertEquals(AiConfig.DEFAULT_BASE_URL, config.baseUrl)
        assertEquals(AiConfig.DEFAULT_MODEL, config.model)
    }

    @Test
    fun `lastMissedRemindDate 是运行状态，不进入配置快照`() {
        val settings = AiSettings(context)
        settings.lastMissedRemindDate = "2026-11-15"

        val reloaded = AiSettings(context)
        assertEquals("2026-11-15", reloaded.lastMissedRemindDate)
        // 它不在 AiConfig 里，所以写它不会触发配置变化。
        assertEquals(0L, reloaded.current.totalTokens)
    }

    @Test
    fun `识图模型为空时回退到对话模型`() {
        val settings = AiSettings(context)
        settings.setModel("deepseek-chat")

        assertEquals("", settings.current.visionModel)
        assertEquals("deepseek-chat", settings.current.effectiveVisionModel)
    }

    @Test
    fun `识图模型可单独配置并持久化`() {
        AiSettings(context).apply {
            setModel("deepseek-chat")
            setVisionModel(" qwen-vl-plus ")
        }

        val reloaded = AiSettings(context).current
        assertEquals("qwen-vl-plus", reloaded.visionModel)
        assertEquals("qwen-vl-plus", reloaded.effectiveVisionModel)
        // 文字对话的模型不受影响。
        assertEquals("deepseek-chat", reloaded.model)
    }

    @Test
    fun `截图删除询问默认开启，可关闭并持久化`() {
        val settings = AiSettings(context)
        assertTrue(settings.current.askDeleteScreenshot)

        settings.setAskDeleteScreenshot(false)

        assertFalse(AiSettings(context).current.askDeleteScreenshot)
    }

    @Test
    fun `未知的启动页名称回退到首页`() {
        context.getSharedPreferences(AiSettings.FILE_NAME, Context.MODE_PRIVATE)
            .edit().putString("start_page", "SOMEWHERE").commit()

        assertEquals(AiStartPage.HOME, AiSettings(context).current.startPage)
    }
}
