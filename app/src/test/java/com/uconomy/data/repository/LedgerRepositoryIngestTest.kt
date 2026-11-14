package com.uconomy.data.repository

import com.uconomy.data.model.Bill
import com.uconomy.data.model.IncomingNotification
import com.uconomy.data.model.IngestResult
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 通知入库流程测试：解析结果落表、去重、升级、撤销。
 *
 * 重点关注“同一条通知只生成一笔账单”这条硬约束——监听服务会被系统重复回调。
 */
class LedgerRepositoryIngestTest : RepositoryTestBase() {

    private fun notification(
        key: String = "com.tencent.mm|1|支付|tag-1",
        packageName: String = NotificationParser.PACKAGE_WECHAT,
        title: String = "微信支付",
        text: String = "微信支付凭证，已支付 ¥12.34",
        postedTime: Long = now,
    ): IncomingNotification = IncomingNotification(
        notificationKey = key,
        packageName = packageName,
        title = title,
        text = text,
        postedTime = postedTime,
    )

    private suspend fun pendingBills(): List<Bill> = repo.pendingBills().first()

    // ------------------------------------------------------------------ 正常入库

    @Test
    fun `解析成功的通知生成待分类账单并带上来源`() = runTest {
        val result = repo.ingestNotification(notification(), now = now)

        assertTrue(result is IngestResult.Parsed)
        val bill = pendingBills().single()
        assertEquals(12.34, bill.amount, 0.001)
        assertFalse(bill.isIncome)
        assertEquals(Bill.STATUS_PENDING, bill.status)
        assertEquals(Bill.SOURCE_NOTIFICATION, bill.source)
        assertEquals(Bill.APP_SOURCE_WECHAT, bill.appSource)
        assertEquals(now, bill.time)
        // 账单分类为空，等待用户归类。
        assertEquals("", bill.category)
    }

    @Test
    fun `收入通知生成收入方向的待分类账单`() = runTest {
        repo.ingestNotification(
            notification(
                packageName = NotificationParser.PACKAGE_ALIPAY,
                title = "支付宝",
                text = "支付宝到账 100.00 元",
            ),
            now = now,
        )

        val bill = pendingBills().single()
        assertEquals(100.0, bill.amount, 0.001)
        assertTrue(bill.isIncome)
        assertEquals(Bill.APP_SOURCE_ALIPAY, bill.appSource)
    }

    @Test
    fun `交易时间取通知时间而不是入库时间`() = runTest {
        val posted = now - 3 * 60 * 1000

        repo.ingestNotification(notification(postedTime = posted), now = now)

        assertEquals(posted, pendingBills().single().time)
    }

    // ------------------------------------------------------------------ 去重

    @Test
    fun `同一通知重复回调只生成一笔账单`() = runTest {
        val first = repo.ingestNotification(notification(), now = now)
        val second = repo.ingestNotification(notification(), now = now)

        assertTrue(first is IngestResult.Parsed)
        assertTrue(second is IngestResult.Duplicate)
        assertEquals((first as IngestResult.Parsed).billId, (second as IngestResult.Duplicate).billId)
        assertEquals(1, pendingBills().size)
    }

    @Test
    fun `已生成账单后通知文本更新不改已有账单`() = runTest {
        repo.ingestNotification(notification(), now = now)

        // 微信常把同一条通知原地更新（例如补上“已退款”），这里不应改账单。
        val result = repo.ingestNotification(
            notification(text = "微信支付凭证，已支付 ¥12.34，商家已退款"),
            now = now,
        )

        assertTrue(result is IngestResult.Duplicate)
        val bill = pendingBills().single()
        assertEquals(12.34, bill.amount, 0.001)
        assertEquals(Bill.STATUS_PENDING, bill.status)
    }

    @Test
    fun `同一通知被复用通知 id 连续推送两笔交易时都生成账单`() = runTest {
        // 微信「微信支付」通知复用同一个 key，只有 postTime 与正文不同。
        // 只用 key 去重会把第二笔当成重复推送漏记（真实踩过的坑）。
        val first = repo.ingestNotification(
            notification(text = "微信支付凭证，已支付 ¥0.01", postedTime = now),
            now = now,
        )
        val second = repo.ingestNotification(
            notification(text = "微信支付凭证，已支付 ¥0.01", postedTime = now + 40_000),
            now = now + 40_000,
        )

        assertTrue("第一笔应记账，实际 $first", first is IngestResult.Parsed)
        assertTrue("第二笔应记账，实际 $second", second is IngestResult.Parsed)
        assertEquals(2, pendingBills().size)
    }

    @Test
    fun `同一条通知的原地更新不会因 postTime 相同而重复记账`() = runTest {
        repo.ingestNotification(notification(), now = now)

        val result = repo.ingestNotification(
            notification(text = "微信支付凭证，已支付 ¥12.34，已存零钱"),
            now = now + 1_000,
        )

        assertTrue(result is IngestResult.Duplicate)
        assertEquals(1, pendingBills().size)
    }

    // ------------------------------------------------------------------ 无法识别

    @Test
    fun `无金额的通知进入无法识别列表`() = runTest {
        val result = repo.ingestNotification(notification(text = "微信支付凭证"), now = now)

        assertTrue(result is IngestResult.NeedsManual)
        assertEquals(1, repo.pendingEvents().first().size)
        assertTrue(pendingBills().isEmpty())
    }

    @Test
    fun `无法识别的通知后续补全金额时升级为账单`() = runTest {
        repo.ingestNotification(notification(text = "微信支付凭证"), now = now)

        val result = repo.ingestNotification(
            notification(text = "微信支付凭证，已支付 ¥5.00"),
            now = now,
        )

        assertTrue(result is IngestResult.Parsed)
        // 事件升级后不再出现在「无法识别」列表里。
        assertTrue(repo.pendingEvents().first().isEmpty())
        assertEquals(5.0, pendingBills().single().amount, 0.001)
    }

    @Test
    fun `忽略无法识别的事件后列表清空`() = runTest {
        val result = repo.ingestNotification(notification(text = "微信支付凭证"), now = now)
        val eventId = (result as IngestResult.NeedsManual).eventId

        repo.ignoreEvent(eventId)

        assertTrue(repo.pendingEvents().first().isEmpty())
    }

    @Test
    fun `补录后关联账单使事件移出无法识别列表`() = runTest {
        val result = repo.ingestNotification(notification(text = "微信支付凭证"), now = now)
        val eventId = (result as IngestResult.NeedsManual).eventId
        val billId = repo.add(bill(amount = 5.0, category = "餐饮"))

        repo.linkEventToBill(eventId, billId)

        assertTrue(repo.pendingEvents().first().isEmpty())
    }

    // ------------------------------------------------------------------ 过滤

    @Test
    fun `退款和收益不落库`() = runTest {
        val refund = repo.ingestNotification(notification(text = "微信支付退款到账 ¥12.34"), now = now)
        val profit = repo.ingestNotification(
            notification(
                key = "com.eg.android.AlipayGphone|1|支付宝|tag-2",
                packageName = NotificationParser.PACKAGE_ALIPAY,
                title = "支付宝",
                text = "余额宝昨日收益 0.50 元",
            ),
            now = now,
        )

        assertTrue(refund is IngestResult.Ignored)
        assertTrue(profit is IngestResult.Ignored)
        assertTrue(pendingBills().isEmpty())
        assertTrue(repo.pendingEvents().first().isEmpty())
        assertEquals(2, repo.captureCountOfDay(now).first())
    }

    @Test
    fun `非目标包名与聊天消息不落库`() = runTest {
        val foreign = repo.ingestNotification(
            notification(key = "other|1", packageName = "com.example.app", text = "已支付 10 元"),
            now = now,
        )
        val chat = repo.ingestNotification(
            notification(key = "wechat-chat|1", title = "张三", text = "在吗"),
            now = now,
        )

        assertEquals(IngestResult.NotRelevant, foreign)
        assertEquals(IngestResult.NotRelevant, chat)
        assertEquals(0, repo.captureCountOfDay(now).first())
    }

    @Test
    fun `超过保护窗口的旧通知被丢弃`() = runTest {
        val result = repo.ingestNotification(
            notification(postedTime = now - 11 * 60 * 1000),
            now = now,
        )

        assertEquals(IngestResult.Stale, result)
        assertTrue(pendingBills().isEmpty())
        assertTrue(repo.pendingEvents().first().isEmpty())
        assertEquals(0, repo.captureCountOfDay(now).first())
    }

    // ------------------------------------------------------------------ 撤销

    @Test
    fun `撤销分类把账单退回待分类`() = runTest {
        val billId = repo.add(
            bill(
                category = "",
                status = Bill.STATUS_PENDING,
                source = Bill.SOURCE_NOTIFICATION,
                externalKey = "com.tencent.mm|1|支付|tag-1",
            ),
        )
        repo.confirmBill(billId, "餐饮")
        assertEquals(0, pendingBills().size)

        repo.revertToPending(billId)

        assertEquals(billId, pendingBills().single().id)
        assertEquals(Bill.STATUS_PENDING, pendingBills().single().status)
    }

    @Test
    fun `对已待分类的账单撤销无副作用`() = runTest {
        val billId = repo.add(
            bill(
                category = "",
                status = Bill.STATUS_PENDING,
                source = Bill.SOURCE_NOTIFICATION,
                externalKey = "key-pending",
            ),
        )

        repo.revertToPending(billId)

        assertEquals(1, pendingBills().size)
    }

    @Test
    fun `撤销不存在的账单抛 NotFound`() = runTest {
        assertThrowsSuspend(com.uconomy.data.model.UconomyException.NotFound::class) {
            repo.revertToPending(9999L)
        }
    }
}
