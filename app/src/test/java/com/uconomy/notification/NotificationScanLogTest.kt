package com.uconomy.notification

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.uconomy.data.model.IncomingNotification
import com.uconomy.data.model.IngestResult
import com.uconomy.data.repository.NotificationParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 通知自检记录。
 *
 * 这份记录是用户判断「支付通知有没有到达」的唯一手段（没有电脑时），
 * 所以要钉住：结果映射正确、最多保留 10 条、最新在后。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NotificationScanLogTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun incoming(
        packageName: String = NotificationParser.PACKAGE_WECHAT,
        title: String = "微信支付",
        text: String = "已支付 ¥50.00",
    ) = IncomingNotification(
        notificationKey = "key-${System.nanoTime()}",
        packageName = packageName,
        title = title,
        text = text,
        postedTime = System.currentTimeMillis(),
    )

    @Test
    fun `没有记录时为空`() {
        NotificationScanLog.clear(context)

        assertTrue(NotificationScanLog.recent(context).isEmpty())
    }

    @Test
    fun `解析成功记录为已记账`() {
        NotificationScanLog.clear(context)

        NotificationScanLog.record(
            context,
            incoming(),
            IngestResult.Parsed(eventId = 1, billId = 34),
        )

        val latest = NotificationScanLog.recent(context).last()
        assertTrue("实际为 $latest", latest.contains("com.tencent.mm"))
        assertTrue("实际为 $latest", latest.contains("已记账 bill#34"))
    }

    @Test
    fun `判定无关也能记录`() {
        NotificationScanLog.clear(context)

        NotificationScanLog.record(context, incoming(text = "在吗"), IngestResult.NotRelevant)

        val latest = NotificationScanLog.recent(context).last()
        assertTrue("实际为 $latest", latest.contains("判定无关"))
        assertTrue("实际为 $latest", latest.contains("在吗"))
    }

    @Test
    fun `处理失败不会丢失记录`() {
        NotificationScanLog.clear(context)

        NotificationScanLog.record(context, incoming(), null)

        assertTrue(NotificationScanLog.recent(context).last().contains("处理失败"))
    }

    @Test
    fun `只保留最近 10 条`() {
        NotificationScanLog.clear(context)

        repeat(13) { index ->
            NotificationScanLog.record(
                context,
                incoming(text = "第 $index 笔"),
                IngestResult.NotRelevant,
            )
        }

        val entries = NotificationScanLog.recent(context)
        assertEquals(10, entries.size)
        assertTrue(entries.last().contains("第 12 笔"))
    }

    @Test
    fun `正文过长会被截断`() {
        NotificationScanLog.clear(context)

        NotificationScanLog.record(
            context,
            incoming(text = "很长的正文".repeat(100)),
            IngestResult.NotRelevant,
        )

        val latest = NotificationScanLog.recent(context).last()
        assertTrue("长度应受限，实际 ${latest.length}", latest.length < 200)
    }
}
