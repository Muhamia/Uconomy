package com.uconomy.data.repository

import com.uconomy.data.model.Bill
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.OffsetDateTime
import java.time.ZoneId

/**
 * 关键字匹配规则（纯 JVM，不需要 Room / Robolectric）。
 *
 * 这是账单页与首页共用的唯一搜索口径，任何放宽/收紧都应该先在这里补用例。
 */
class BillSearchTest {

    private val zone: ZoneId = ZoneId.of("Asia/Shanghai")

    /** 2026-11-13 19:30（周五）。 */
    private val time: Long = OffsetDateTime.parse("2026-11-13T19:30:00+08:00").toInstant().toEpochMilli()

    private val lunch = Bill(
        amount = 1234.5,
        category = "餐饮",
        time = time,
        isIncome = false,
        note = "和 Alice 的 Lunch",
    )

    @Test
    fun `空关键字命中所有账单`() {
        assertTrue(BillSearch.matches(lunch, "", zone))
        assertTrue(BillSearch.matches(lunch, "   ", zone))
    }

    @Test
    fun `分类名支持部分匹配`() {
        assertTrue(BillSearch.matches(lunch, "餐", zone))
        assertTrue(BillSearch.matches(lunch, "餐饮", zone))
        assertFalse(BillSearch.matches(lunch, "交通", zone))
    }

    @Test
    fun `备注忽略大小写`() {
        assertTrue(BillSearch.matches(lunch, "alice", zone))
        assertTrue(BillSearch.matches(lunch, "LUNCH", zone))
        // 备注里的空格不能被当作噪声去掉，否则整句短语永远搜不到。
        assertTrue(BillSearch.matches(lunch, "的 Lunch", zone))
    }

    @Test
    fun `金额支持整数小数与千分位写法`() {
        // 数据库里存 1234.5，用户可能输入 1234、1234.5、1,234、¥1,234.5
        assertTrue(BillSearch.matches(lunch, "1234", zone))
        assertTrue(BillSearch.matches(lunch, "1234.5", zone))
        assertTrue(BillSearch.matches(lunch, "1234.50", zone))
        assertTrue(BillSearch.matches(lunch, "1,234", zone))
        assertTrue(BillSearch.matches(lunch, "¥1,234.5", zone))
        assertFalse(BillSearch.matches(lunch, "1235", zone))
    }

    @Test
    fun `日期支持多种常见写法`() {
        listOf(
            "2026/11/13",
            "2026-11-13",
            "2026年11月13日",
            "2026/11",
            "2026-11",
            "2026年11月",
            "11/13",
            "11-13",
            "11月13日",
        ).forEach { keyword ->
            assertTrue("关键字 $keyword 应命中 2026-11-13 的账单", BillSearch.matches(lunch, keyword, zone))
        }
        assertFalse(BillSearch.matches(lunch, "2026/12/13", zone))
    }

    @Test
    fun `不相关的关键字不命中`() {
        assertFalse(BillSearch.matches(lunch, "工资", zone))
        assertFalse(BillSearch.matches(lunch, "2025", zone))
    }

    @Test
    fun `分类为空串时不会因为空关键字之外的原因命中`() {
        val pending = lunch.copy(category = "", note = "")
        assertFalse(BillSearch.matches(pending, "餐饮", zone))
        assertTrue(BillSearch.matches(pending, "", zone))
    }
}
