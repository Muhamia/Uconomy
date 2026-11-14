package com.uconomy.ui.common

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 金额输入过滤是纯函数，直接在 JVM 上验证即可，无需 Robolectric。
 */
class MoneyInputTest {

    @Test
    fun `只保留数字与第一个小数点`() {
        assertEquals("12.34", sanitizeMoneyInput("¥12.34元"))
        assertEquals("12.34", sanitizeMoneyInput("1a2.3b4"))
        assertEquals("12.34", sanitizeMoneyInput("12.34.56"))
    }

    @Test
    fun `小数最多两位`() {
        assertEquals("12.3", sanitizeMoneyInput("12.3"))
        assertEquals("12.34", sanitizeMoneyInput("12.3456"))
        assertEquals("0.00", sanitizeMoneyInput("0.00"))
    }

    @Test
    fun `整数最多九位`() {
        assertEquals("123456789", sanitizeMoneyInput("1234567890"))
        assertEquals("123456789.99", sanitizeMoneyInput("1234567890.99"))
    }

    @Test
    fun `允许以小数点开头与结尾`() {
        assertEquals(".5", sanitizeMoneyInput(".5"))
        assertEquals("12.", sanitizeMoneyInput("12."))
    }

    @Test
    fun `空串与纯符号返回空串`() {
        assertEquals("", sanitizeMoneyInput(""))
        assertEquals("", sanitizeMoneyInput("¥"))
    }
}
