package com.uconomy.data.ai

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.uconomy.data.settings.AutoRecordSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 设置网关的持久化行为。
 *
 * 重点是三条不变量：
 * 1. 写入后共享快照立刻可读（设置页与 AI 不会看到两份状态）；
 * 2. 影响提醒的键必须触发一次重排；
 * 3. 非法值、未同意隐私、不可代改项一律拒绝且不落盘。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AndroidSettingsGatewayTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private lateinit var aiSettings: AiSettings
    private lateinit var autoSettings: AutoRecordSettings
    private var rescheduleCount = 0

    @Before
    fun setUp() {
        context.getSharedPreferences(AiSettings.FILE_NAME, Context.MODE_PRIVATE)
            .edit().clear().commit()
        context.getSharedPreferences(AUTO_RECORD_PREFS, Context.MODE_PRIVATE)
            .edit().clear().commit()
        aiSettings = AiSettings(context)
        autoSettings = AutoRecordSettings(context)
        rescheduleCount = 0
    }

    private fun gateway(hasKey: Boolean = true): AndroidSettingsGateway =
        AndroidSettingsGateway(
            aiSettings = aiSettings,
            autoSettings = autoSettings,
            hasApiKey = { hasKey },
            reschedule = { rescheduleCount++ },
        )

    @Test
    fun `写入布尔与时间后立即生效并重排提醒`() {
        val gateway = gateway()

        assertTrue(gateway.apply(SettingsGuide.AUTO_RECORD_REMIND_TIME, "9:5").isSuccess)
        assertEquals(9, autoSettings.current.remindHour)
        assertEquals(5, autoSettings.current.remindMinute)
        assertEquals(1, rescheduleCount)

        assertTrue(gateway.apply(SettingsGuide.WATCH_WECHAT, "关闭").isSuccess)
        assertFalse(autoSettings.current.watchWechat)
        // 监听对象不影响闹钟，不应多一次重排。
        assertEquals(1, rescheduleCount)
    }

    @Test
    fun `AI 开关未同意隐私时拒绝开启`() {
        val result = gateway().apply(SettingsGuide.AI_ENABLED, "true")

        assertTrue(result.isFailure)
        assertFalse(aiSettings.current.enabled)
        assertEquals(0, rescheduleCount)
    }

    @Test
    fun `非法值与非可改项都不会落盘`() {
        val gateway = gateway()

        assertTrue(gateway.apply(SettingsGuide.WATCH_WECHAT, "也许").isFailure)
        assertTrue(autoSettings.current.watchWechat)

        // API Key 必须由用户在配置页填写，网关不提供入口。
        assertTrue(gateway.apply("api_key", "sk-test").isFailure)
        assertTrue(aiSettings.current.missedReminderEnabled)
    }

    @Test
    fun `snapshot 同时包含可改项与只读项`() {
        val snapshot = gateway(hasKey = false).snapshot()

        assertEquals("false", snapshot[SettingsGuide.AI_ENABLED])
        assertEquals("home", snapshot[SettingsGuide.AI_START_PAGE])
        assertEquals("20:00", snapshot[SettingsGuide.AUTO_RECORD_REMIND_TIME])
        assertEquals("false", snapshot[SettingsGuide.READ_ONLY_HAS_API_KEY])
        assertEquals(AiConfig.DEFAULT_BASE_URL, snapshot[SettingsGuide.READ_ONLY_BASE_URL])
    }

    private companion object {
        /** 与 AutoRecordSettings 的 FILE_NAME 保持一致；该常量目前是 private。 */
        const val AUTO_RECORD_PREFS = "auto_record_settings"
    }
}
