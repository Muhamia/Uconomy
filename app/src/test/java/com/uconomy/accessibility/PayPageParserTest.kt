package com.uconomy.accessibility

import com.uconomy.data.model.Bill
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 读屏解析规则测试（纯 JVM）。
 *
 * 重点不是"能认出支付页"，而是"不能把聊天内容当成支付页"：
 * 判定成立需要三件事同时出现——独立成节点的成功标题、可解析的金额、结果页特征。
 */
class PayPageParserTest {

    private fun parse(vararg texts: String, appSource: String = Bill.APP_SOURCE_WECHAT) =
        PayPageParser.parse(appSource, texts.toList())

    private fun assertPayment(
        vararg texts: String,
        appSource: String = Bill.APP_SOURCE_WECHAT,
    ): PayPageResult.Payment {
        val result = parse(*texts, appSource = appSource)
        assertTrue("期望识别为支付，实际为 $result", result is PayPageResult.Payment)
        return result as PayPageResult.Payment
    }

    @Test
    fun `微信支付成功页解析为支出`() {
        val payment = assertPayment("支付成功", "¥50.00", "收款方全称", "肯德基", "零钱", "完成")

        assertEquals(50.0, payment.amount, 0.001)
        assertFalse(payment.isIncome)
        assertEquals("肯德基", payment.note)
        assertEquals(Bill.APP_SOURCE_WECHAT, payment.appSource)
    }

    @Test
    fun `支付宝付款成功页解析为支出`() {
        val payment = assertPayment(
            "付款成功",
            "12.34",
            "付款方式",
            "余额宝",
            "订单号 2026111422001",
            appSource = Bill.APP_SOURCE_ALIPAY,
        )

        assertEquals(12.34, payment.amount, 0.001)
        assertFalse(payment.isIncome)
        assertEquals(Bill.APP_SOURCE_ALIPAY, payment.appSource)
    }

    @Test
    fun `收款成功页解析为收入`() {
        val payment = assertPayment("收款到账", "¥0.01", "微信支付", "完成")

        assertEquals(0.01, payment.amount, 0.001)
        assertTrue(payment.isIncome)
    }

    @Test
    fun `只有完成按钮也能识别`() {
        // 有些版本不展示支付方式，页面上只剩标题、金额和「完成」。
        val payment = assertPayment("支付成功", "¥8.80", "完成")

        assertEquals(8.8, payment.amount, 0.001)
    }

    @Test
    fun `余额不会当成交易金额`() {
        val payment = assertPayment(
            "支付成功",
            "支付金额 ¥50.00",
            "零钱余额 ¥1000.00",
            "支付方式",
            "完成",
        )

        assertEquals(50.0, payment.amount, 0.001)
    }

    @Test
    fun `聊天里的支付成功整句不识别`() {
        // 成功标题必须是独立节点；整句出现在聊天记录里不算。
        val result = parse("张三", "在吗", "支付成功 ¥50.00 已收款", "余额")

        assertTrue("聊天内容不应生成账单，实际为 $result", result is PayPageResult.NotPayPage)
    }

    @Test
    fun `有标题无金额不识别`() {
        val result = parse("支付成功", "零钱", "完成")

        assertTrue(result is PayPageResult.NotPayPage)
    }

    @Test
    fun `有标题有金额但无结果页特征不识别`() {
        // 既没有支付方式/商户，也没有按钮或订单号：可能是被拼凑出来的页面。
        val result = parse("支付成功", "¥50.00")

        assertTrue(result is PayPageResult.NotPayPage)
    }

    @Test
    fun `空窗口不识别`() {
        assertTrue(parse() is PayPageResult.NotPayPage)
        assertTrue(parse("   ", "") is PayPageResult.NotPayPage)
    }

    @Test
    fun `已支付标题也能识别`() {
        val payment = assertPayment("已支付", "¥0.01", "给 妈妈", "零钱", "完成")

        assertEquals(0.01, payment.amount, 0.001)
        assertFalse(payment.isIncome)
    }

    @Test
    fun `账单详情页不重复记账`() {
        // 用户回看历史交易时，页面同样有「已支付」和金额，不能再记一笔。
        val result = parse("已支付", "¥0.01", "账单详情", "支付方式 零钱")

        assertTrue(result is PayPageResult.NotPayPage)
    }

    @Test
    fun `自检关键词判断`() {
        assertTrue(PayPageParser.hasPaymentKeyword(listOf("已支付", "0.01")))
        // 聊天消息也含“支付”：自检记录要留下证据，判定逻辑则不受影响。
        assertTrue(PayPageParser.hasPaymentKeyword(listOf("你支付了吗")))
        assertFalse(PayPageParser.hasPaymentKeyword(listOf("在吗", "晚上吃什么")))
    }

    @Test
    fun `同一页面生成相同指纹`() {
        val first = assertPayment("支付成功", "¥50.00", "肯德基", "零钱")
        val second = assertPayment("支付成功", "¥50.00", "肯德基", "零钱")

        assertEquals(first.signature, second.signature)
    }

    @Test
    fun `商户不同则指纹不同`() {
        val first = assertPayment("支付成功", "¥50.00", "肯德基", "零钱")
        val second = assertPayment("支付成功", "¥50.00", "麦当劳", "零钱")

        assertTrue(first.signature != second.signature)
    }
}
