package com.uconomy.ui.bills

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.uconomy.data.local.UconomyDatabase
import com.uconomy.data.model.Bill
import com.uconomy.data.model.Range
import com.uconomy.data.model.yearOf
import com.uconomy.data.repository.LedgerRepository
import com.uconomy.ui.common.BillSearchRange
import com.uconomy.ui.common.monthRange
import com.uconomy.ui.common.startOfDay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 账单页搜索的 ViewModel 行为。
 *
 * 用 Robolectric + 内存库真跑 SQLite；`Dispatchers.Main` 换成 Unconfined，
 * 断言通过轮询 `uiState` 等待后台查询回填（与 `HomeViewModelTest` 同一套写法）。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@OptIn(ExperimentalCoroutinesApi::class)
class BillsViewModelTest {

    private lateinit var db: UconomyDatabase
    private lateinit var repository: LedgerRepository
    private lateinit var viewModel: BillsViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(Dispatchers.Unconfined)
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = UconomyDatabase.buildInMemory(context)
        repository = LedgerRepository(db)
        viewModel = BillsViewModel(repository)
    }

    @After
    fun tearDown() {
        db.close()
        Dispatchers.resetMain()
    }

    @Test
    fun `输入关键字后列表变为搜索结果，清空后恢复按月列表`() = runBlocking {
        val now = System.currentTimeMillis()
        val lunchId = repository.add(bill(amount = 12.0, category = "餐饮", note = "午饭", time = now))
        val metroId = repository.add(bill(amount = 4.0, category = "交通", note = "地铁", time = now - 60_000))

        await { it.bills.size == 2 && !it.isLoading }

        viewModel.onEvent(BillsEvent.SearchKeywordChanged("地铁"))
        val searched = await { it.isSearching && it.bills.map { bill -> bill.id } == listOf(metroId) }

        // 汇总行跟随搜索口径，不是当月合计。
        assertEquals(4.0, searched.summary?.expense ?: 0.0, 0.001)
        assertEquals(0.0, searched.summary?.income ?: 0.0, 0.001)

        viewModel.onEvent(BillsEvent.SearchKeywordChanged(""))
        val restored = await { !it.isSearching && it.bills.size == 2 && !it.isLoading }

        assertEquals(setOf(lunchId, metroId), restored.bills.map { it.id }.toSet())
    }

    @Test
    fun `切换搜索范围会改变匹配区间`() = runBlocking {
        val now = System.currentTimeMillis()
        // 今年 1 月 1 日 12:00：一定落在「本年」，通常不在「本月」。
        val january = yearOf(now).start + 12 * 3_600_000L
        val januaryId = repository.add(bill(amount = 99.0, category = "餐饮", time = january))
        val todayId = repository.add(bill(amount = 10.0, category = "餐饮", time = now))

        viewModel.onEvent(BillsEvent.SearchKeywordChanged("餐饮"))
        await { it.isSearching && !it.isLoading }

        viewModel.onEvent(BillsEvent.SearchRangeChanged(BillSearchRange.YEAR))
        val yearResults = await {
            it.isSearching && it.searchRange == BillSearchRange.YEAR && it.bills.any { bill -> bill.id == januaryId }
        }
        assertTrue(yearResults.bills.any { it.id == todayId })

        val month: Range = monthRange(now)
        viewModel.onEvent(BillsEvent.SearchRangeChanged(BillSearchRange.MONTH))
        val monthResults = await {
            it.isSearching &&
                it.searchRange == BillSearchRange.MONTH &&
                !it.isLoading &&
                it.bills.all { bill -> bill.time in month.start until month.end }
        }
        // 1 月 1 日运行时，1 月账单本来就在本月，这条断言自动放宽。
        if (january !in month.start until month.end) {
            assertFalse(monthResults.bills.any { it.id == januaryId })
        }
    }

    @Test
    fun `搜索时忽略日历选中的日期`() = runBlocking {
        val month: Range = monthRange(System.currentTimeMillis())
        val firstDay = month.start + 12 * 3_600_000L
        val thirdDay = month.start + 2 * 24 * 3_600_000L + 12 * 3_600_000L
        repository.add(bill(amount = 1.0, category = "餐饮", time = firstDay))
        repository.add(bill(amount = 2.0, category = "餐饮", time = thirdDay))

        await { it.bills.size == 2 && !it.isLoading }

        viewModel.onEvent(BillsEvent.ToggleViewMode)
        viewModel.onEvent(BillsEvent.DaySelected(startOfDay(firstDay)))
        await { it.selectedDay != null && it.bills.size == 1 }

        viewModel.onEvent(BillsEvent.SearchKeywordChanged("餐饮"))
        val searched = await { it.isSearching && it.bills.size == 2 }

        // 搜索结果不再叠加 selectedDay，两天的账单都出现。
        assertEquals(2, searched.bills.size)
    }

    @Test
    fun `日历选中日期后新增记账默认时间取该日零点`() = runBlocking {
        val month: Range = monthRange(System.currentTimeMillis())
        // 当月第 3 天的 12:00：选中后默认时间应被拉回这一天 00:00，而不是保留 12:00。
        val afternoon = month.start + 2 * 24 * 3_600_000L + 12 * 3_600_000L
        val selectedDay = startOfDay(afternoon)

        viewModel.onEvent(BillsEvent.ToggleViewMode)
        viewModel.onEvent(BillsEvent.DaySelected(selectedDay))
        await { it.selectedDay == selectedDay }

        val effect = async { viewModel.effects.first() }
        viewModel.onEvent(BillsEvent.AddClicked)

        assertEquals(BillsEffect.NavigateToAddBill(selectedDay), effect.await())
    }

    @Test
    fun `未选日期时新增记账沿用当前时间`() = runBlocking {
        val effect = async { viewModel.effects.first() }
        viewModel.onEvent(BillsEvent.AddClicked)

        // 0 表示不预填，由新增页回落到 System.currentTimeMillis()。
        assertEquals(BillsEffect.NavigateToAddBill(0L), effect.await())
    }

    /** 轮询等待条件成立；失败时把当前状态带进断言信息，便于定位。 */
    private fun await(
        timeoutMillis: Long = 10_000,
        predicate: (BillsUiState) -> Boolean,
    ): BillsUiState {
        val deadline = System.currentTimeMillis() + timeoutMillis
        while (System.currentTimeMillis() < deadline) {
            val state = viewModel.uiState.value
            if (predicate(state)) return state
            Thread.sleep(20)
        }
        throw AssertionError("等待超时（${timeoutMillis}ms），当前状态：${viewModel.uiState.value}")
    }

    private fun bill(amount: Double, category: String, time: Long, note: String = ""): Bill = Bill(
        amount = amount,
        category = category,
        time = time,
        isIncome = false,
        note = note,
        source = Bill.SOURCE_MANUAL,
        status = Bill.STATUS_CONFIRMED,
    )
}
