package com.uconomy.data.settings

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.uconomy.data.repository.NotificationParser
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 设置存储测试。
 *
 * 重点验证两件事：
 * 1. 写入后**立刻**可读（监听服务是同步读 `current` 的，不能等异步回调）；
 * 2. 同一个 SharedPreferences 文件被新实例读到同样的值（进程重启后设置不丢）。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AutoRecordSettingsTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun `默认值`() {
        val config = AutoRecordSettings(context).current

        assertFalse(config.enabled)
        assertTrue(config.remindEnabled)
        assertTrue(config.notifyEnabled)
        assertEquals(20, config.remindHour)
        assertEquals(0, config.remindMinute)
        assertTrue(config.watchWechat)
        assertTrue(config.watchAlipay)
    }

    @Test
    fun `写入后立即生效并持久化`() {
        val settings = AutoRecordSettings(context)

        settings.setEnabled(true)
        settings.setRemindTime(9, 30)
        settings.setWatchAlipay(false)
        settings.setNotifyEnabled(false)

        assertTrue(settings.current.enabled)
        assertEquals(9 * 60 + 30, settings.current.remindMinuteOfDay)
        assertFalse(settings.current.watchAlipay)
        assertFalse(settings.current.notifyEnabled)
        // 新实例（模拟进程重启）读到同一份文件。
        assertTrue(AutoRecordSettings(context).current.enabled)
        assertEquals(570, AutoRecordSettings(context).current.remindMinuteOfDay)
        assertFalse(AutoRecordSettings(context).current.notifyEnabled)
    }

    @Test
    fun `Flow 在写入后推送新值`() = runTest {
        val settings = AutoRecordSettings(context)

        settings.setRemindEnabled(false)

        assertFalse(settings.config.first().remindEnabled)
    }

    @Test
    fun `时间越界直接拒绝`() {
        val settings = AutoRecordSettings(context)

        assertThrows(IllegalArgumentException::class.java) { settings.setRemindTime(24, 0) }
        assertThrows(IllegalArgumentException::class.java) { settings.setRemindTime(20, 60) }
        // 拒绝后原值不变。
        assertEquals(20, settings.current.remindHour)
    }

    @Test
    fun `总开关关闭时不监听任何包`() {
        val settings = AutoRecordSettings(context)

        assertFalse(settings.current.watches(NotificationParser.PACKAGE_WECHAT))
        assertFalse(settings.current.watches(NotificationParser.PACKAGE_ALIPAY))
    }

    @Test
    fun `监听对象开关只影响对应应用`() {
        val settings = AutoRecordSettings(context)
        settings.setEnabled(true)
        settings.setWatchWechat(false)

        assertFalse(settings.current.watches(NotificationParser.PACKAGE_WECHAT))
        assertTrue(settings.current.watches(NotificationParser.PACKAGE_ALIPAY))
        assertFalse(settings.current.watches("com.example.app"))
    }

    @Test
    fun `两个监听对象都关闭时给出提示标记`() {
        val settings = AutoRecordSettings(context)
        settings.setEnabled(true)
        settings.setWatchWechat(false)
        settings.setWatchAlipay(false)

        assertFalse(settings.current.hasWatchTarget)
    }

    @Test
    fun `上次提醒日期默认空`() {
        // 没提醒过时为 null，ReminderPlan.shouldNotifyToday 才会判定「今天该提醒」。
        assertNull(AutoRecordSettings(context).lastRemindDate)
    }

    @Test
    fun `上次提醒日期持久化且不影响配置`() {
        val settings = AutoRecordSettings(context)
        val before = settings.current

        settings.lastRemindDate = "2026-11-14"

        assertEquals("2026-11-14", AutoRecordSettings(context).lastRemindDate)
        // 提醒状态是运行痕迹，不能混进用户配置（否则会被当成设置变更去重排闹钟）。
        assertEquals(before, settings.current)
    }
}
