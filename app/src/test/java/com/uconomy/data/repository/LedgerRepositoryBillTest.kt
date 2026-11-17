package com.uconomy.data.repository

import com.uconomy.data.model.Bill
import com.uconomy.data.model.Granularity
import com.uconomy.data.model.Range
import com.uconomy.data.model.UconomyException
import com.uconomy.data.model.monthOf
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 账单相关行为测试（设计书 3.3 / 3.4 / 3.5 / 3.7）。
 */
class LedgerRepositoryBillTest : RepositoryTestBase() {

    // ---------------------------------------------------------------- 3.3 增

    @Test
    fun `add 保存账单返回新 id 并把金额四舍五入到分`() = runTest {
        val id = repo.add(bill(amount = 12.345))

        assertTrue(id > 0)
        val saved = repo.billById(id)!!
        assertEquals(12.35, saved.amount, 0.0)
        assertEquals("餐饮", saved.category)
        assertEquals(Bill.STATUS_CONFIRMED, saved.status)
    }

    @Test
    fun `add 的入参不合法时抛 InvalidArgument`() = runTest {
        assertThrowsSuspend(UconomyException.InvalidArgument::class) {
            repo.add(bill(amount = -1.0))
        }
        assertThrowsSuspend(UconomyException.InvalidArgument::class) {
            repo.add(bill(category = "不存在的分类"))
        }
        assertThrowsSuspend(UconomyException.InvalidArgument::class) {
            repo.add(bill(status = Bill.STATUS_PENDING, category = "餐饮"))
        }
    }

    @Test
    fun `add 时 externalKey 已存在则返回已有条目的 id`() = runTest {
        val first = repo.add(bill(source = Bill.SOURCE_NOTIFICATION, externalKey = "wx-2026-11-12-001"))
        val second = repo.add(bill(source = Bill.SOURCE_NOTIFICATION, externalKey = "wx-2026-11-12-001"))

        assertEquals(first, second)
        assertEquals(1, repo.billsBetween(today()).first().size)
    }

    @Test
    fun `通知来源缺少 externalKey 时抛异常`() = runTest {
        assertThrowsSuspend(UconomyException.InvalidArgument::class) {
            repo.add(bill(source = Bill.SOURCE_NOTIFICATION, externalKey = null))
        }
    }

    @Test
    fun `confirmed 账单的分类方向必须匹配`() = runTest {
        // 工资是收入分类，不能用支出账单
        assertThrowsSuspend(UconomyException.InvalidArgument::class) {
            repo.add(bill(category = "工资", isIncome = false))
        }
        // 反过来可以
        val id = repo.add(bill(category = "工资", isIncome = true, amount = 5000.0))
        assertTrue(id > 0)
    }

    // ---------------------------------------------------------------- 3.3 改

    @Test
    fun `update 覆盖除 id 外的字段`() = runTest {
        val id = repo.add(bill(amount = 10.0))
        val original = repo.billById(id)!!

        repo.update(
            original.copy(amount = 20.0, category = "交通", note = "打车"),
        )

        val updated = repo.billById(id)!!
        assertEquals(20.0, updated.amount, 0.0)
        assertEquals("交通", updated.category)
        assertEquals("打车", updated.note)
    }

    @Test
    fun `update 的 id 不存在时抛 NotFound`() = runTest {
        assertThrowsSuspend(UconomyException.NotFound::class) {
            repo.update(bill().copy(id = 9999L))
        }
    }

    @Test
    fun `update 不能抢占其他账单的 externalKey`() = runTest {
        repo.add(bill(source = Bill.SOURCE_NOTIFICATION, externalKey = "key-a"))
        val other = repo.add(bill(amount = 3.0))

        assertThrowsSuspend(UconomyException.InvalidArgument::class) {
            repo.update(repo.billById(other)!!.copy(externalKey = "key-a"))
        }
    }

    // ---------------------------------------------------------------- 3.3 删

    @Test
    fun `delete 删除账单`() = runTest {
        val id = repo.add(bill())
        repo.delete(id)

        assertNull(repo.billById(id))
        assertEquals(0, repo.billsBetween(today()).first().size)
    }

    @Test
    fun `delete 不存在的 id 抛 NotFound`() = runTest {
        assertThrowsSuspend(UconomyException.NotFound::class) { repo.delete(12345L) }
    }

    // ---------------------------------------------------------------- 3.4 查

    @Test
    fun `billsBetween 只返回已确认条目并按时间倒序`() = runTest {
        val first = repo.add(bill(time = at("2026-11-12T08:00:00+08:00")))
        val second = repo.add(bill(time = at("2026-11-12T08:00:00+08:00")))
        val third = repo.add(bill(time = at("2026-11-12T09:00:00+08:00")))
        repo.add(bill(status = Bill.STATUS_PENDING, category = ""))

        val bills = repo.billsBetween(today()).first()

        // 时间倒序；时间相同按 id 倒序
        assertEquals(listOf(third, second, first), bills.map { it.id })
    }

    @Test
    fun `billsBetween 使用左闭右开区间`() = runTest {
        repo.add(bill(time = today().start))
        repo.add(bill(time = today().end - 1))
        repo.add(bill(time = today().end))

        val bills = repo.billsBetween(today()).first()

        assertEquals(2, bills.size)
    }

    @Test
    fun `billsOfDay 只返回当天条目`() = runTest {
        repo.add(bill(time = at("2026-11-12T00:00:00+08:00")))
        repo.add(bill(time = at("2026-11-12T23:59:59+08:00")))
        repo.add(bill(time = at("2026-11-11T23:59:59+08:00")))

        assertEquals(2, repo.billsOfDay(now).first().size)
    }

    @Test
    fun `pendingBills 返回待归类条目并按时间倒序`() = runTest {
        val early = repo.add(
            bill(
                time = at("2026-11-10T09:00:00+08:00"),
                status = Bill.STATUS_PENDING,
                category = "",
                source = Bill.SOURCE_NOTIFICATION,
                externalKey = "n-1",
            ),
        )
        val late = repo.add(
            bill(
                time = at("2026-11-11T09:00:00+08:00"),
                status = Bill.STATUS_PENDING,
                category = "",
                source = Bill.SOURCE_NOTIFICATION,
                externalKey = "n-2",
            ),
        )
        repo.add(bill())

        assertEquals(listOf(late, early), repo.pendingBills().first().map { it.id })
    }

    @Test
    fun `Flow 在写入后自动推送最新数据`() = runTest {
        assertEquals(0, repo.billsBetween(today()).first().size)

        repo.add(bill())

        assertEquals(1, repo.billsBetween(today()).first().size)
    }

    // ---------------------------------------------------------------- 3.5 归类

    @Test
    fun `confirmBill 把待归类条目改为已确认`() = runTest {
        val id = repo.add(
            bill(
                amount = 30.0,
                status = Bill.STATUS_PENDING,
                category = "",
                source = Bill.SOURCE_NOTIFICATION,
                externalKey = "n-confirm",
            ),
        )

        repo.confirmBill(id, "交通")

        val confirmed = repo.billById(id)!!
        assertEquals(Bill.STATUS_CONFIRMED, confirmed.status)
        assertEquals("交通", confirmed.category)
        assertEquals(0, repo.pendingBills().first().size)
        assertEquals(1, repo.billsBetween(today()).first().size)
    }

    @Test
    fun `confirmBill 可同时修改金额与备注`() = runTest {
        val id = repo.add(
            bill(
                amount = 30.0,
                status = Bill.STATUS_PENDING,
                category = "",
                note = "你已成功支付30.00元",
                source = Bill.SOURCE_NOTIFICATION,
                externalKey = "n-note",
            ),
        )

        repo.confirmBill(id, "交通", amount = 28.5, note = "打车回家")

        val confirmed = repo.billById(id)!!
        assertEquals(28.5, confirmed.amount, 0.0)
        assertEquals("打车回家", confirmed.note)
        assertEquals("交通", confirmed.category)
        assertEquals(Bill.STATUS_CONFIRMED, confirmed.status)
    }

    @Test
    fun `confirmBill 的 note 传 null 时保留原备注`() = runTest {
        val id = repo.add(
            bill(
                status = Bill.STATUS_PENDING,
                category = "",
                note = "你已成功支付10.00元",
                source = Bill.SOURCE_NOTIFICATION,
                externalKey = "n-keep-note",
            ),
        )

        repo.confirmBill(id, "交通")

        assertEquals("你已成功支付10.00元", repo.billById(id)!!.note)
    }

    @Test
    fun `confirmBill 的备注超长时抛异常且账单保持原样`() = runTest {
        val id = repo.add(
            bill(
                amount = 30.0,
                status = Bill.STATUS_PENDING,
                category = "",
                note = "通知原文",
                source = Bill.SOURCE_NOTIFICATION,
                externalKey = "n-note-too-long",
            ),
        )

        assertThrowsSuspend(UconomyException.InvalidArgument::class) {
            repo.confirmBill(
                id,
                "交通",
                amount = 28.5,
                note = "字".repeat(Bill.NOTE_MAX_LENGTH + 1),
            )
        }

        // 事务内抛异常必须整体回滚：金额、备注、分类、状态都不能留下半截修改。
        val unchanged = repo.billById(id)!!
        assertEquals(30.0, unchanged.amount, 0.0)
        assertEquals("通知原文", unchanged.note)
        assertEquals(Bill.STATUS_PENDING, unchanged.status)
        assertEquals("", unchanged.category)
    }

    @Test
    fun `confirmBill 对已确认条目不生效`() = runTest {
        val id = repo.add(bill(category = "餐饮"))

        repo.confirmBill(id, "购物")

        assertEquals("餐饮", repo.billById(id)!!.category)
    }

    @Test
    fun `confirmBill 的分类方向不匹配时抛异常`() = runTest {
        val id = repo.add(
            bill(
                status = Bill.STATUS_PENDING,
                category = "",
                isIncome = true,
                source = Bill.SOURCE_NOTIFICATION,
                externalKey = "n-mismatch",
            ),
        )

        assertThrowsSuspend(UconomyException.InvalidArgument::class) {
            repo.confirmBill(id, "餐饮")
        }
    }

    @Test
    fun `confirmBill 的 id 不存在时抛 NotFound`() = runTest {
        assertThrowsSuspend(UconomyException.NotFound::class) {
            repo.confirmBill(777L, "餐饮")
        }
    }

    // ---------------------------------------------------------------- 3.7 统计

    @Test
    fun `summary 只统计已确认条目`() = runTest {
        repo.add(bill(amount = 10.5))
        repo.add(bill(amount = 20.0, category = "交通"))
        repo.add(bill(amount = 5000.0, category = "工资", isIncome = true))
        repo.add(bill(amount = 999.0, status = Bill.STATUS_PENDING, category = ""))

        val summary = repo.summary(today())

        assertEquals(5000.0, summary.income, 0.0)
        assertEquals(30.5, summary.expense, 0.0)
        assertEquals(4969.5, summary.balance, 0.0)
    }

    @Test
    fun `categoryAmount 按金额降序 同金额按分类名升序`() = runTest {
        repo.add(bill(amount = 30.0, category = "餐饮"))
        repo.add(bill(amount = 30.0, category = "购物"))
        repo.add(bill(amount = 10.5, category = "交通"))
        // 收入不应出现在支出统计里
        repo.add(bill(amount = 8000.0, category = "工资", isIncome = true))

        val expense = repo.categoryAmount(today())

        assertEquals(listOf("购物", "餐饮", "交通"), expense.keys.toList())
        assertEquals(30.0, expense["餐饮"]!!, 0.0)
        assertEquals(10.5, expense["交通"]!!, 0.0)
    }

    @Test
    fun `categoryAmount 可以统计收入分类`() = runTest {
        repo.add(bill(amount = 8000.0, category = "工资", isIncome = true))
        repo.add(bill(amount = 200.0, category = "奖金", isIncome = true))
        repo.add(bill(amount = 50.0))

        val income = repo.categoryAmount(today(), isIncome = true)

        assertEquals(listOf("工资", "奖金"), income.keys.toList())
    }

    @Test
    fun `categoryAmount 不包含未归类条目`() = runTest {
        repo.add(bill(amount = 66.0, status = Bill.STATUS_PENDING, category = ""))

        assertEquals(emptyMap<String, Double>(), repo.categoryAmount(today()))
    }

    @Test
    fun `trend 按天补齐空桶`() = runTest {
        repo.add(bill(amount = 10.0, time = at("2026-11-12T08:00:00+08:00")))
        repo.add(bill(amount = 5.0, time = at("2026-11-12T18:00:00+08:00")))

        val points = repo.trend(today(), Granularity.DAY)

        assertEquals(1, points.size)
        assertEquals(today().start, points[0].periodStart)
        assertEquals(15.0, points[0].expense, 0.0)
    }

    @Test
    fun `trend 默认粒度为 DAY 且支持月粒度`() = runTest {
        repo.add(bill(amount = 10.0, time = at("2026-11-02T08:00:00+08:00")))
        repo.add(bill(amount = 7.0, time = at("2026-12-03T08:00:00+08:00")))

        val range = Range(
            at("2026-11-01T00:00:00+08:00"),
            at("2027-01-01T00:00:00+08:00"),
        )

        val dayPoints = repo.trend(range)
        assertEquals(61, dayPoints.size)
        assertEquals(17.0, dayPoints.sumOf { it.expense }, 0.0)

        val monthPoints = repo.trend(monthOf(now), Granularity.MONTH)
        assertEquals(1, monthPoints.size)
        assertEquals(10.0, monthPoints[0].expense, 0.0)
    }
}
