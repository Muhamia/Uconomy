package com.uconomy.data.repository

import com.uconomy.data.model.Bill
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 通知解析规则测试（纯 JVM，不需要 Robolectric）。
 *
 * 覆盖：收支方向、金额格式、余额/尾号干扰、退款与收益忽略、信息不足落 needs_manual、
 * 非目标包名与聊天消息不落库。
 */
class NotificationParserTest {

    private fun parse(
        packageName: String = NotificationParser.PACKAGE_WECHAT,
        title: String = "微信支付",
        text: String,
    ): NotificationParseResult = NotificationParser.parse(packageName, title, text)

    private fun assertParsed(
        packageName: String = NotificationParser.PACKAGE_WECHAT,
        title: String = "微信支付",
        text: String,
    ): NotificationParseResult.Parsed {
        val result = parse(packageName, title, text)
        assertTrue("期望解析成功，实际为 $result", result is NotificationParseResult.Parsed)
        return result as NotificationParseResult.Parsed
    }

    // ------------------------------------------------------------------ 方向

    @Test
    fun `微信支付支出`() {
        val result = assertParsed(text = "微信支付凭证，已支付 ¥12.34")

        assertEquals(12.34, result.amount, 0.001)
        assertFalse(result.isIncome)
        assertEquals(Bill.APP_SOURCE_WECHAT, result.appSource)
    }

    @Test
    fun `微信收款为收入`() {
        val result = assertParsed(text = "微信支付收款 0.01 元")

        assertEquals(0.01, result.amount, 0.001)
        assertTrue(result.isIncome)
    }

    @Test
    fun `支付宝到账为收入`() {
        val result = assertParsed(
            packageName = NotificationParser.PACKAGE_ALIPAY,
            title = "支付宝",
            text = "支付宝到账 100.00 元",
        )

        assertEquals(100.0, result.amount, 0.001)
        assertTrue(result.isIncome)
        assertEquals(Bill.APP_SOURCE_ALIPAY, result.appSource)
    }

    @Test
    fun `支付宝付款为支出`() {
        val result = assertParsed(
            packageName = NotificationParser.PACKAGE_ALIPAY,
            title = "支付宝",
            text = "你已成功付款 12.34 元",
        )

        assertEquals(12.34, result.amount, 0.001)
        assertFalse(result.isIncome)
    }

    // ------------------------------------------------------------------ 金额

    @Test
    fun `金额只在标题里也能解析`() {
        val result = assertParsed(title = "支付成功 ¥12.34", text = "点击查看详情")

        assertEquals(12.34, result.amount, 0.001)
        assertFalse(result.isIncome)
    }

    @Test
    fun `千分位金额`() {
        val result = assertParsed(text = "你已成功付款 1,234.00 元")

        assertEquals(1234.0, result.amount, 0.001)
    }

    @Test
    fun `跳过余额干扰取交易金额`() {
        val result = assertParsed(text = "本次支付 12 元，余额 1000 元")

        assertEquals(12.0, result.amount, 0.001)
    }

    @Test
    fun `CNY 前缀金额`() {
        val result = assertParsed(text = "微信支付凭证，已支付 CNY 50.00")

        assertEquals(50.0, result.amount, 0.001)
        assertFalse(result.isIncome)
    }

    @Test
    fun `微信支付通知的已支简写判为支出`() {
        // 实测真实通知：标题「微信支付」，正文「已支￥0.01」。
        val result = assertParsed(text = "已支￥0.01")

        assertEquals(0.01, result.amount, 0.001)
        assertFalse(result.isIncome)
    }

    @Test
    fun `跳过尾号干扰`() {
        val result = assertParsed(text = "尾号 1234 的卡支付 8.80 元")

        assertEquals(8.8, result.amount, 0.001)
    }

    @Test
    fun `无金额进入无法识别`() {
        val result = parse(text = "微信支付凭证")

        assertTrue(result is NotificationParseResult.NeedsManual)
    }

    @Test
    fun `无方向进入无法识别`() {
        val result = parse(title = "微信支付", text = "微信支付凭证 ¥12.34")

        // 去掉应用名后没有方向关键字，宁可让用户补录，也不猜。
        assertTrue(result is NotificationParseResult.NeedsManual)
    }

    // ------------------------------------------------------------------ 忽略

    @Test
    fun `退款不记账`() {
        val result = parse(text = "微信支付退款到账 ¥12.34")

        assertTrue(result is NotificationParseResult.Ignored)
    }

    @Test
    fun `理财收益不记账`() {
        val result = parse(title = "支付宝", text = "余额宝昨日收益 0.50 元")

        assertTrue(result is NotificationParseResult.Ignored)
    }

    // ------------------------------------------------------------------ 过滤

    @Test
    fun `非目标包名不相关`() {
        assertEquals(NotificationParseResult.NotRelevant, parse(packageName = "com.example.app", text = "已支付 10 元"))
    }

    @Test
    fun `聊天消息不相关`() {
        assertEquals(NotificationParseResult.NotRelevant, parse(title = "张三", text = "在吗"))
    }

    @Test
    fun `包名映射`() {
        assertEquals(Bill.APP_SOURCE_WECHAT, NotificationParser.appSourceOf(NotificationParser.PACKAGE_WECHAT))
        assertEquals(Bill.APP_SOURCE_ALIPAY, NotificationParser.appSourceOf(NotificationParser.PACKAGE_ALIPAY))
        assertEquals(null, NotificationParser.appSourceOf("com.example.app"))
    }

    @Test
    fun `备注保留原文并压缩空白`() {
        val result = assertParsed(text = "微信支付凭证\n\n已支付   ¥12.34")

        assertEquals("微信支付凭证 已支付 ¥12.34", result.note)
    }

    // ---------------------------------------- 支出方向回归（「收款方」曾被误判成收入）

    @Test
    fun `支出通知带收款方仍判为支出`() {
        // 微信支付凭证的真实格式：正文同时含「已支付」与「收款方：XX超市」。
        // 旧实现用裸「收款」判方向，一笔支出会被记成收入，用户侧表现就是「支出读不到」。
        val result = assertParsed(text = "已支付¥12.00，收款方：某某超市")

        assertEquals(12.0, result.amount, 0.001)
        assertFalse(result.isIncome)
    }

    @Test
    fun `已支简写加收款方仍判为支出`() {
        val result = assertParsed(text = "已支￥0.01，收款方：某某便利店")

        assertEquals(0.01, result.amount, 0.001)
        assertFalse(result.isIncome)
    }

    @Test
    fun `支付宝付款带收款方仍判为支出`() {
        val result = assertParsed(
            packageName = NotificationParser.PACKAGE_ALIPAY,
            title = "支付宝",
            text = "付款成功，收款方：某某便利店，金额 12.34 元",
        )

        assertEquals(12.34, result.amount, 0.001)
        assertFalse(result.isIncome)
    }

    @Test
    fun `转账给他人判为支出`() {
        // 「转账」本身没有方向，方向由介词决定；旧实现两侧词表都不命中，只能落到无法识别。
        val result = assertParsed(text = "转账给张三 12.00 元")

        assertEquals(12.0, result.amount, 0.001)
        assertFalse(result.isIncome)
    }

    @Test
    fun `收到他人转账判为收入`() {
        val result = assertParsed(text = "收到张三转账 12.00 元")

        assertEquals(12.0, result.amount, 0.001)
        assertTrue(result.isIncome)
    }

    @Test
    fun `收款成功带付款方仍判为收入`() {
        val result = assertParsed(text = "收款成功 0.01 元，付款方：李四")

        assertEquals(0.01, result.amount, 0.001)
        assertTrue(result.isIncome)
    }

    @Test
    fun `自动扣款与生活缴费判为支出`() {
        assertFalse(assertParsed(text = "京东白条自动扣款 99.00 元").isIncome)
        assertFalse(assertParsed(text = "本月电费缴费 88.00 元").isIncome)
    }

    @Test
    fun `只有对手标签没有方向仍进入无法识别`() {
        // 摘掉「收款方」后确实没有任何方向信号，应让用户补录而不是猜。
        val result = parse(text = "微信支付凭证 ¥12.34，收款方：某某超市")

        assertTrue(result is NotificationParseResult.NeedsManual)
    }

    @Test
    fun `零钱提现仍不记账`() {
        val result = parse(text = "零钱提现到银行卡 ¥100.00")

        assertTrue(result is NotificationParseResult.Ignored)
    }
}
