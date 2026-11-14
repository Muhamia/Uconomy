package com.uconomy.ui.common

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * [takeCodePoints] / [codePointLength] 的口径测试。
 *
 * 这两个函数决定了「用户能输入几个字」和「后端允许几个字」，
 * 一旦退回到按 UTF-16 单元计算，分类管理里就会看到名字被截断或被切出半个字符。
 */
class TextInputTest {

    @Test
    fun `中文按一个字计数`() {
        assertEquals(3, "餐饮类".codePointLength())
        assertEquals("餐饮类", "餐饮类".takeCodePoints(10))
    }

    @Test
    fun `emoji 按一个字计数`() {
        assertEquals(1, "🍜".codePointLength())
        assertEquals("🍜", "🍜".takeCodePoints(1))
    }

    @Test
    fun `十个 emoji 不会被截断`() {
        val name = "🍜".repeat(10)

        assertEquals(10, name.codePointLength())
        assertEquals(name, name.takeCodePoints(10))
    }

    @Test
    fun `截断点落在字符边界上不留半个代理对`() {
        val truncated = "🍜🍔☕".takeCodePoints(2)

        assertEquals("🍜🍔", truncated)
        // 半截的代理对会让 UI 显示成乱码，这里断言长度与码点都可整除。
        assertEquals(truncated.length, truncated.codePointLength() * 2)
    }

    @Test
    fun `上限为零或负数时返回空串`() {
        assertEquals("", "餐饮".takeCodePoints(0))
        assertEquals("", "餐饮".takeCodePoints(-1))
    }
}
