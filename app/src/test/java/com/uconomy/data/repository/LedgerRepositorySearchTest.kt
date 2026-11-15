package com.uconomy.data.repository

import com.uconomy.data.model.Bill
import com.uconomy.data.model.Range
import com.uconomy.data.model.monthOf
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * `LedgerRepository.searchBills` 的契约：区间、状态、排序与空关键字语义。
 *
 * 匹配规则本身由 [BillSearchTest] 覆盖，这里只验证 SQL 查询与匹配器的组合结果。
 */
class LedgerRepositorySearchTest : RepositoryTestBase() {

    private fun thisMonth(): Range = monthOf(now, zone)

    @Test
    fun `按分类搜索只返回区间内的已确认条目`() = runTest {
        val food = repo.add(bill(amount = 10.0, category = "餐饮", time = at("2026-11-05T12:00:00+08:00")))
        repo.add(bill(amount = 20.0, category = "交通", time = at("2026-11-06T12:00:00+08:00")))
        // 待归类条目不在账单页出现，搜索同样不能返回。
        repo.add(
            bill(
                amount = 30.0,
                category = "",
                time = at("2026-11-07T12:00:00+08:00"),
                status = Bill.STATUS_PENDING,
            ),
        )
        // 左闭右开：上月末、下月 1 日 00:00 都不在本月区间内。
        repo.add(bill(amount = 40.0, category = "餐饮", time = at("2026-10-31T23:59:59+08:00")))
        repo.add(bill(amount = 50.0, category = "餐饮", time = at("2026-12-01T00:00:00+08:00")))

        val results = repo.searchBills(thisMonth(), "餐饮").first()

        assertEquals(listOf(food), results.map { it.id })
    }

    @Test
    fun `按备注与金额搜索`() = runTest {
        val lunch = repo.add(
            bill(
                amount = 88.5,
                category = "餐饮",
                note = "Coffee with Bob",
                time = at("2026-11-05T12:00:00+08:00"),
            ),
        )
        repo.add(bill(amount = 25.0, category = "交通", note = "打车", time = at("2026-11-06T12:00:00+08:00")))

        assertEquals(listOf(lunch), repo.searchBills(thisMonth(), "coffee").first().map { it.id })
        assertEquals(listOf(lunch), repo.searchBills(thisMonth(), "88.5").first().map { it.id })
        assertEquals(listOf(lunch), repo.searchBills(thisMonth(), "88").first().map { it.id })
    }

    @Test
    fun `结果保持时间倒序`() = runTest {
        val older = repo.add(bill(category = "餐饮", time = at("2026-11-05T12:00:00+08:00")))
        val newer = repo.add(bill(category = "餐饮", time = at("2026-11-10T12:00:00+08:00")))

        assertEquals(listOf(newer, older), repo.searchBills(thisMonth(), "餐").first().map { it.id })
    }

    @Test
    fun `空关键字等价于区间查询`() = runTest {
        repo.add(bill(category = "餐饮", time = at("2026-11-05T12:00:00+08:00")))
        repo.add(bill(category = "交通", time = at("2026-11-06T12:00:00+08:00")))

        val between = repo.billsBetween(thisMonth()).first().map { it.id }
        val searched = repo.searchBills(thisMonth(), "   ").first().map { it.id }

        assertEquals(between, searched)
        assertEquals(2, searched.size)
    }

    @Test
    fun `搜索结果在写入后自动刷新`() = runTest {
        assertEquals(0, repo.searchBills(thisMonth(), "餐饮").first().size)

        repo.add(bill(category = "餐饮", time = at("2026-11-05T12:00:00+08:00")))

        assertEquals(1, repo.searchBills(thisMonth(), "餐饮").first().size)
    }
}
