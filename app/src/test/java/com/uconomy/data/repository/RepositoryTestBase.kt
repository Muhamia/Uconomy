package com.uconomy.data.repository

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.uconomy.data.local.UconomyDatabase
import com.uconomy.data.model.Bill
import com.uconomy.data.model.Range
import com.uconomy.data.model.UconomyException
import com.uconomy.data.model.dayOf
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.OffsetDateTime
import java.time.ZoneId
import kotlin.reflect.KClass

/**
 * Repository 测试基类：Robolectric 提供 Android 运行环境，Room 使用内存库。
 *
 * 用固定时区 `Asia/Shanghai`，保证 `pastDays` / `billsOfDay` 等按天计算的断言与机器时区无关。
 * 每个测试都新建一个内存库（[UconomyDatabase.buildInMemory]），互不影响。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
abstract class RepositoryTestBase {

    protected val zone: ZoneId = ZoneId.of("Asia/Shanghai")

    /** 固定的“当前时刻”：2026-11-12 12:00（周四）。 */
    protected val now: Long = at("2026-11-12T12:00:00+08:00")

    protected lateinit var db: UconomyDatabase

    protected lateinit var repo: LedgerRepository

    @Before
    fun setUpDatabase() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = UconomyDatabase.buildInMemory(context)
        repo = LedgerRepository(db, zone)
    }

    @After
    fun closeDatabase() {
        db.close()
    }

    protected fun at(isoText: String): Long =
        OffsetDateTime.parse(isoText).toInstant().toEpochMilli()

    /** 构造一条账单，默认是“餐饮 / 支出 / 已确认 / 手动 / 今天中午”。 */
    protected fun bill(
        amount: Double = 10.0,
        category: String = "餐饮",
        time: Long = now,
        isIncome: Boolean = false,
        note: String = "",
        source: String = Bill.SOURCE_MANUAL,
        status: String = Bill.STATUS_CONFIRMED,
        externalKey: String? = null,
    ): Bill = Bill(
        amount = amount,
        category = category,
        time = time,
        isIncome = isIncome,
        note = note,
        source = source,
        status = status,
        externalKey = externalKey,
    )

    /** 今天（2026-11-12）这一天的区间。 */
    protected fun today(): Range = dayOf(now, zone)

    /** 断言 suspend 代码块抛出指定类型的 [UconomyException] 子类。 */
    protected suspend fun assertThrowsSuspend(
        expected: KClass<out UconomyException>,
        message: String = "期望抛出 ${expected.simpleName}",
        block: suspend () -> Unit,
    ) {
        try {
            block()
        } catch (error: Throwable) {
            if (expected.isInstance(error)) return
            throw AssertionError("$message，实际抛出 ${error::class.simpleName}: ${error.message}", error)
        }
        assertTrue("$message，但没有抛出任何异常", false)
    }
}
