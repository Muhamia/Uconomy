package com.uconomy.accessibility

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 读屏自检记录的存取。
 *
 * 这些记录是用户没有电脑时的唯一排查手段，所以「最多保留 8 条」「最新一条可读」都要钉住。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PayScanLogTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun `没有记录时返回 null`() {
        PayScanLog.clear(context)

        assertNull(PayScanLog.latest(context))
        assertTrue(PayScanLog.recent(context).isEmpty())
    }

    @Test
    fun `记录后可读到最新一条`() {
        PayScanLog.clear(context)

        PayScanLog.record(context, "wechat", "未识别", listOf("已支付", "0.01", "给 妈妈"))
        PayScanLog.record(context, "wechat", "已识别 0.01", listOf("支付成功", "¥0.01"))

        val latest = PayScanLog.latest(context)
        assertTrue("实际为 $latest", latest.orEmpty().contains("已识别 0.01"))
        assertTrue("实际为 $latest", latest.orEmpty().contains("支付成功"))
    }

    @Test
    fun `只保留最近 8 条`() {
        PayScanLog.clear(context)

        repeat(12) { index -> PayScanLog.record(context, "wechat", "未识别 $index", listOf("支付")) }

        val recent = PayScanLog.recent(context)
        assertEquals(8, recent.size)
        assertTrue(recent.last().contains("未识别 11"))
        assertTrue(recent.none { it.contains("未识别 0 ") })
    }

    @Test
    fun `单条文本摘要会被截断`() {
        PayScanLog.clear(context)

        PayScanLog.record(context, "wechat", "未识别", List(200) { "很长的页面文本$it" })

        val latest = PayScanLog.latest(context).orEmpty()
        assertTrue("摘要长度应受限，实际 ${latest.length}", latest.length < 200)
    }

    @Test
    fun `服务生命周期记录可读`() {
        PayScanLog.clear(context)

        PayScanLog.recordLifecycle(context, "服务已连接")
        PayScanLog.recordLifecycle(context, "处理异常：IllegalStateException")

        val latest = PayScanLog.latestLifecycle(context).orEmpty()
        assertTrue("实际为 $latest", latest.contains("处理异常"))
        assertEquals(2, PayScanLog.lifecycle(context).size)
    }

    @Test
    fun `事件记录包含包名与文本数量`() {
        PayScanLog.clear(context)

        PayScanLog.recordEvent(
            context = context,
            packageName = "com.tencent.mm",
            eventType = 2048,
            textCount = 12,
            looksLikePayPage = true,
            sample = "已支付,0.01,给 妈妈",
        )

        val latest = PayScanLog.latestEvent(context).orEmpty()
        assertTrue("实际为 $latest", latest.contains("com.tencent.mm"))
        assertTrue("实际为 $latest", latest.contains("texts=12"))
        assertTrue("实际为 $latest", latest.contains("pay=true"))
        assertTrue("实际为 $latest", latest.contains("已支付"))
    }

    @Test
    fun `没读到文本时判定为不可用`() {
        PayScanLog.clear(context)

        PayScanLog.recordEvent(context, "com.tencent.mm", 2048, 0, false, "roots=3,children=0")

        // 设置页据此把功能标成“本机读不到”，避免用户一直开着无效权限。
        assertEquals(false, PayScanLog.hasReadableText(context))
    }

    @Test
    fun `读到文本时判定为可用`() {
        PayScanLog.clear(context)

        PayScanLog.recordEvent(context, "com.tencent.mm", 2048, 30, true, "张三,在吗")

        assertEquals(true, PayScanLog.hasReadableText(context))
    }
}
