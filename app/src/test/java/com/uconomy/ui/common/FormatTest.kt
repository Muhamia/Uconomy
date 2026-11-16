package com.uconomy.ui.common

import org.junit.Assert.assertEquals
import org.junit.Test

/** 金额格式化：千分位、两位小数、负数与图表缩写。 */
class FormatTest {

    @Test
    fun `金额保留两位小数并加千分位`() {
        assertEquals("0.00", formatMoney(0.0))
        assertEquals("1,234.50", formatMoney(1234.5))
    }

    @Test
    fun `负数符号放在货币符号之前`() {
        assertEquals("¥12.00", formatAmount(12.0))
        assertEquals("-¥12.00", formatAmount(-12.0))
        assertEquals("-¥0.01", formatAmount(-0.01))
    }

    @Test
    fun `收支方向金额带正负号`() {
        assertEquals("+¥12.00", formatSignedAmount(12.0, isIncome = true))
        assertEquals("-¥12.00", formatSignedAmount(12.0, isIncome = false))
    }

    @Test
    fun `图表金额超过一万时用万为单位`() {
        assertEquals("120", formatChartValue(120.4))
        assertEquals("1.2万", formatChartValue(12_000.0))
    }

    @Test
    fun `折线图单点标签保留必要小数并缩写万`() {
        assertEquals("12.5", formatPointValue(12.5))
        assertEquals("120", formatPointValue(120.0))
        assertEquals("1.2万", formatPointValue(12_000.0))
    }
}
