package com.uconomy.data.settings

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.uconomy.data.ai.AiSettings
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 「不再显示」标记：默认关闭、写入后永久生效、且不污染两个功能配置。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NoticeGateTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun `默认不抑制`() {
        assertFalse(NoticeGate(context).suppressed)
    }

    @Test
    fun `点过不再显示后跨实例仍生效`() {
        NoticeGate(context).suppress()

        // 新实例模拟进程重启：读的是同一份偏好文件。
        assertTrue(NoticeGate(context).suppressed)
    }

    @Test
    fun `写标记不改变功能开关`() {
        AutoRecordSettings(context).setEnabled(true)
        AiSettings(context).setEnabled(true)

        NoticeGate(context).suppress()

        assertTrue(AutoRecordSettings(context).current.enabled)
        assertTrue(AiSettings(context).current.enabled)
    }
}
