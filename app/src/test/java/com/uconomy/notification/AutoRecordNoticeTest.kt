package com.uconomy.notification

import com.uconomy.data.model.Bill
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 「已生成一笔自动记账」通知的文案规则。
 *
 * 纯 JVM 测试：文案只由账单字段决定，不需要 Android 通知 API。
 */
class AutoRecordNoticeTest {

    @Test
    fun `支出通知标题带方向金额与来源`() {
        val notice = AutoRecordNotice.of(
            amount = 23.5,
            isIncome = false,
            appSource = Bill.APP_SOURCE_WECHAT,
            rawText = "已支￥23.50 收款方：XX超市",
        )

        assertEquals("已生成一笔自动记账：支出 ¥23.50（微信）", notice.title)
        assertEquals("已支￥23.50 收款方：XX超市", notice.text)
    }

    @Test
    fun `收入通知标题带正方向与支付宝`() {
        val notice = AutoRecordNotice.of(
            amount = 1234.5,
            isIncome = true,
            appSource = Bill.APP_SOURCE_ALIPAY,
            rawText = "收款成功 1,234.50",
        )

        assertEquals("已生成一笔自动记账：收入 ¥1,234.50（支付宝）", notice.title)
    }

    @Test
    fun `来源为空时标题不带括号`() {
        val notice = AutoRecordNotice.of(
            amount = 8.0,
            isIncome = false,
            appSource = null,
            rawText = "已支￥8.00",
        )

        assertEquals("已生成一笔自动记账：支出 ¥8.00", notice.title)
    }

    @Test
    fun `未知来源同样按无来源处理`() {
        // 历史数据的未知来源不应该被硬塞成某个应用名。
        val notice = AutoRecordNotice.of(
            amount = 1.0,
            isIncome = false,
            appSource = "unknown",
            rawText = "",
        )

        assertEquals("已生成一笔自动记账：支出 ¥1.00", notice.title)
    }

    @Test
    fun `原文首尾空白被清理`() {
        val notice = AutoRecordNotice.of(
            amount = 5.0,
            isIncome = false,
            appSource = Bill.APP_SOURCE_WECHAT,
            rawText = "  已支￥5.00  \n",
        )

        assertEquals("已支￥5.00", notice.text)
    }

    @Test
    fun `原文为空时退化为待归类提示`() {
        val notice = AutoRecordNotice.of(
            amount = 5.0,
            isIncome = false,
            appSource = Bill.APP_SOURCE_WECHAT,
            rawText = "   ",
        )

        assertEquals(AutoRecordNotice.FALLBACK_TEXT, notice.text)
    }
}
