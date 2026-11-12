package com.uconomy.data.repository

import com.uconomy.data.model.Bill
import com.uconomy.data.model.Money
import com.uconomy.data.model.UconomyException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

/**
 * 纯函数校验测试，不需要 Android 环境。
 *
 * 覆盖设计书 3.3 全部约束：金额、时间、备注、source/status 取值、分类与状态一致性、
 * 通知来源必须带 externalKey、add/update 对 id 的不同要求。
 */
class BillValidatorTest {

    private fun bill(
        id: Long = 0,
        amount: Double = 12.34,
        category: String = "餐饮",
        time: Long = 1_700_000_000_000L,
        isIncome: Boolean = false,
        note: String = "",
        source: String = Bill.SOURCE_MANUAL,
        status: String = Bill.STATUS_CONFIRMED,
        externalKey: String? = null,
    ): Bill = Bill(
        id = id,
        amount = amount,
        category = category,
        time = time,
        isIncome = isIncome,
        note = note,
        source = source,
        status = status,
        externalKey = externalKey,
    )

    private inline fun assertInvalid(crossinline block: () -> Unit) {
        assertThrows(UconomyException.InvalidArgument::class.java) { block() }
    }

    // ------------------------------------------------------------------ 金额

    @Test
    fun `金额四舍五入到分`() {
        assertEquals(12.35, Money.roundToCents(12.345), 0.0)
        assertEquals(0.01, Money.roundToCents(0.005), 0.0)
        assertEquals(2.68, Money.roundToCents(2.675), 0.0)
        assertEquals(1.0, Money.roundToCents(0.999), 0.0)
    }

    @Test
    fun `normalize 会把金额四舍五入并把空 externalKey 视为 null`() {
        val normalized = BillValidator.normalize(bill(amount = 8.888, externalKey = ""))

        assertEquals(8.89, normalized.amount, 0.0)
        assertNull(normalized.externalKey)
    }

    @Test
    fun `四舍五入到分后为 0 的金额不合法`() {
        assertInvalid { BillValidator.validateForAdd(BillValidator.normalize(bill(amount = 0.004))) }
    }

    @Test
    fun `四舍五入到分后大于 0 的金额合法`() {
        BillValidator.validateForAdd(BillValidator.normalize(bill(amount = 0.005)))
    }

    @Test
    fun `负数金额不合法`() {
        assertInvalid { BillValidator.validateForAdd(bill(amount = -1.0)) }
    }

    @Test
    fun `NaN 与无穷大金额不合法`() {
        assertInvalid { BillValidator.validateForAdd(bill(amount = Double.NaN)) }
        assertInvalid { BillValidator.validateForAdd(bill(amount = Double.POSITIVE_INFINITY)) }
    }

    // ------------------------------------------------------------ 时间与备注

    @Test
    fun `时间必须为正数`() {
        assertInvalid { BillValidator.validateForAdd(bill(time = 0L)) }
        assertInvalid { BillValidator.validateForAdd(bill(time = -1L)) }
    }

    @Test
    fun `备注最长 200 字`() {
        BillValidator.validateForAdd(bill(note = "备".repeat(200)))
        assertInvalid { BillValidator.validateForAdd(bill(note = "备".repeat(201))) }
    }

    // ------------------------------------------------------- source / status

    @Test
    fun `source 只允许 manual notification ai`() {
        BillValidator.validateForAdd(bill(source = Bill.SOURCE_MANUAL))
        BillValidator.validateForAdd(bill(source = Bill.SOURCE_AI))
        BillValidator.validateForAdd(bill(source = Bill.SOURCE_NOTIFICATION, externalKey = "wx-1"))
        assertInvalid { BillValidator.validateForAdd(bill(source = "wechat")) }
    }

    @Test
    fun `status 只允许 confirmed pending`() {
        assertInvalid { BillValidator.validateForAdd(bill(status = "done")) }
        assertInvalid { BillValidator.validateForAdd(bill(status = "")) }
    }

    @Test
    fun `confirmed 必须带分类`() {
        assertInvalid {
            BillValidator.validateForAdd(bill(status = Bill.STATUS_CONFIRMED, category = ""))
        }
        assertInvalid {
            BillValidator.validateForAdd(bill(status = Bill.STATUS_CONFIRMED, category = "   "))
        }
    }

    @Test
    fun `pending 必须使用空分类`() {
        assertInvalid {
            BillValidator.validateForAdd(bill(status = Bill.STATUS_PENDING, category = "餐饮"))
        }
        BillValidator.validateForAdd(bill(status = Bill.STATUS_PENDING, category = ""))
    }

    @Test
    fun `通知来源必须携带 externalKey`() {
        assertInvalid {
            BillValidator.validateForAdd(
                bill(source = Bill.SOURCE_NOTIFICATION, externalKey = null),
            )
        }
        assertInvalid {
            BillValidator.validateForAdd(
                bill(source = Bill.SOURCE_NOTIFICATION, externalKey = ""),
            )
        }
    }

    // ----------------------------------------------------------------- id 规则

    @Test
    fun `add 要求 id 为 0`() {
        assertInvalid { BillValidator.validateForAdd(bill(id = 5L)) }
    }

    @Test
    fun `update 要求 id 为正数`() {
        assertInvalid { BillValidator.validateForUpdate(bill(id = 0L)) }
        BillValidator.validateForUpdate(bill(id = 7L))
    }
}
