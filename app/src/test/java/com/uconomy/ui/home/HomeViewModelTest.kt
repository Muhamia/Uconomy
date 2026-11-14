package com.uconomy.ui.home

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.uconomy.data.local.UconomyDatabase
import com.uconomy.data.model.Bill
import com.uconomy.data.repository.LedgerRepository
import com.uconomy.ui.common.monthRange
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.ZoneId

/**
 * 首页 ViewModel 的回归测试。
 *
 * 重点覆盖两个曾经的线上问题：
 * 1. 统计卡片（今日/本月/饼图/折线图）挂在账单 `Flow` 上，账单变化后必须自动重算；
 * 2. 账单条目必须能进入编辑/删除流程，而不是点了没反应。
 *
 * 用 Robolectric + 内存库真跑 SQLite；`viewModelScope` 依赖的 `Dispatchers.Main` 换成 Unconfined，
 * 断言通过轮询 `uiState` 等待后台查询回填，避免依赖虚拟时间的调度细节。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@OptIn(ExperimentalCoroutinesApi::class)
class HomeViewModelTest {

    private val zone: ZoneId = ZoneId.of("Asia/Shanghai")

    private lateinit var db: UconomyDatabase
    private lateinit var repository: LedgerRepository
    private lateinit var viewModel: HomeViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(Dispatchers.Unconfined)
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = UconomyDatabase.buildInMemory(context)
        repository = LedgerRepository(db, zone)
        viewModel = HomeViewModel(repository)
    }

    @After
    fun tearDown() {
        db.close()
        Dispatchers.resetMain()
    }

    @Test
    fun `删除账单后列表与统计一起刷新`() = runBlocking {
        val now = System.currentTimeMillis()
        repository.add(bill(amount = 10.0, time = now, category = "餐饮"))
        repository.add(bill(amount = 20.0, time = now, category = "交通"))

        val loaded = await { it.bills.size == 2 && it.month?.expense == 30.0 }
        assertEquals(30.0, loaded.today?.expense ?: 0.0, 0.001)

        val target = loaded.bills.first { it.category == "餐饮" }
        viewModel.onEvent(HomeEvent.BillClicked(target))
        assertEquals(target.id, viewModel.uiState.value.actionTarget?.id)

        viewModel.onEvent(HomeEvent.DeleteClicked)
        assertEquals(target.id, viewModel.uiState.value.deleteTarget?.id)
        viewModel.onEvent(HomeEvent.DeleteConfirmed)

        // 账单 Flow 重发 → refresh 重算统计：列表、今日/本月汇总必须同时变小，而不是停在旧值。
        val afterDelete = await { it.bills.size == 1 && it.month?.expense == 20.0 }
        assertEquals("交通", afterDelete.bills.single().category)
        assertEquals(20.0, afterDelete.today?.expense ?: 0.0, 0.001)
        assertEquals(20.0, afterDelete.month?.expense ?: 0.0, 0.001)
        assertEquals("已删除「餐饮」账单", afterDelete.infoMessage)

        // 仓库里也确实删掉了，刷新页面不会“复活”。
        assertEquals(listOf(20.0), repository.billsBetween(monthRange(now)).first().map { it.amount })
    }

    @Test
    fun `取消删除时账单保持不变`() = runBlocking {
        val now = System.currentTimeMillis()
        repository.add(bill(amount = 15.0, time = now, category = "餐饮"))

        val loaded = await { it.bills.size == 1 }
        viewModel.onEvent(HomeEvent.BillClicked(loaded.bills.single()))
        viewModel.onEvent(HomeEvent.DeleteClicked)
        viewModel.onEvent(HomeEvent.DeleteDismissed)

        assertNull(viewModel.uiState.value.deleteTarget)
        // 给后台线程留出可能的误删窗口，再确认数据还在。
        Thread.sleep(200)
        assertEquals(15.0, viewModel.uiState.value.month?.expense ?: 0.0, 0.001)
        assertEquals(1, repository.billsBetween(monthRange(now)).first().size)
    }

    @Test
    fun `点击编辑发出带账单 id 的跳转`() = runBlocking {
        val now = System.currentTimeMillis()
        val id = repository.add(bill(amount = 12.0, time = now, category = "餐饮"))

        val loaded = await { state -> state.bills.any { it.id == id } }
        viewModel.onEvent(HomeEvent.BillClicked(loaded.bills.first { it.id == id }))

        val target = viewModel.uiState.value.actionTarget
        assertNotNull(target)
        assertEquals(id, target?.id)

        viewModel.onEvent(HomeEvent.EditClicked)
        assertNull("编辑跳转后应关闭操作菜单", viewModel.uiState.value.actionTarget)

        val effect = withTimeout(5_000) { viewModel.effects.first() }
        assertTrue("期望 NavigateToEditBill，实际 $effect", effect is HomeEffect.NavigateToEditBill)
        assertEquals(id, (effect as HomeEffect.NavigateToEditBill).billId)
    }

    /** 轮询等待条件成立；失败时把当前状态带进断言信息，便于定位。 */
    private fun await(
        timeoutMillis: Long = 10_000,
        predicate: (HomeUiState) -> Boolean,
    ): HomeUiState {
        val deadline = System.currentTimeMillis() + timeoutMillis
        while (System.currentTimeMillis() < deadline) {
            val state = viewModel.uiState.value
            if (predicate(state)) return state
            Thread.sleep(20)
        }
        throw AssertionError("等待超时（${timeoutMillis}ms），当前状态：${viewModel.uiState.value}")
    }

    private fun bill(amount: Double, time: Long, category: String): Bill = Bill(
        amount = amount,
        category = category,
        time = time,
        isIncome = false,
        note = "",
        source = Bill.SOURCE_MANUAL,
        status = Bill.STATUS_CONFIRMED,
        externalKey = null,
    )
}
