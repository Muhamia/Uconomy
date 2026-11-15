package com.uconomy.ui.pending

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.uconomy.data.local.UconomyDatabase
import com.uconomy.data.model.Bill
import com.uconomy.data.repository.LedgerRepository
import com.uconomy.ui.common.MESSAGE_VISIBLE_MILLIS
import com.uconomy.ui.common.TransientMessage
import com.uconomy.ui.common.remainingVisibleMillis
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.ZoneId

/**
 * 待归类页「删除」写路径的行为测试。
 *
 * 删除是编辑页之外唯一会销毁账单的入口（误读取的通知条目），所以要钉住三件事：
 * 1. 只删目标条目，其余待归类账单不受影响；
 * 2. 删除成功后给出「已删除」提示（Snackbar 文案由 ViewModel 提供）；
 * 3. 重复删除（仓库抛 `NotFound`）只落到错误提示，列表不会“复活”或崩溃。
 *
 * 用 Robolectric + 内存库真跑 Room，`Dispatchers.setMain` 换成 Unconfined 让 `viewModelScope` 可启动，
 * 断言通过轮询 `uiState` 等待 Flow 回填，避免依赖调度细节。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@OptIn(ExperimentalCoroutinesApi::class)
class PendingViewModelTest {

    private lateinit var db: UconomyDatabase
    private lateinit var repository: LedgerRepository
    private lateinit var viewModel: PendingViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(Dispatchers.Unconfined)
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = UconomyDatabase.buildInMemory(context)
        repository = LedgerRepository(db, ZoneId.of("Asia/Shanghai"))
        viewModel = PendingViewModel(repository)
    }

    @After
    fun tearDown() {
        db.close()
        Dispatchers.resetMain()
    }

    @Test
    fun `删除只移除目标条目并提示已删除`() = runBlocking {
        val targetId = addPendingBill(amount = 18.0)
        val keepId = addPendingBill(amount = 25.0)
        await { !it.isLoading && it.bills.size == 2 }

        viewModel.onEvent(PendingEvent.DeleteRequested(targetId))

        val after = await { it.bills.size == 1 && it.infoMessage != null }
        assertEquals("已删除", after.infoMessage?.text)
        assertNull(after.errorMessage)
        assertEquals(listOf(keepId), after.bills.map { it.id })
        // 提示带上产生时刻，页面才能按系统时间算剩余时长（切走再回来不会重播）。
        assertTrue("提示应当带产生时刻", (after.infoMessage?.remainingVisibleMillis() ?: 0L) > 0L)

        // 仓库里也确实删掉了：刷新页面不会“复活”。
        assertEquals(listOf(25.0), repository.pendingBills().first().map { it.amount })
    }

    @Test
    fun `重复删除只写错误提示且列表保持为空`() = runBlocking {
        val id = addPendingBill(amount = 9.9)
        await { !it.isLoading && it.bills.size == 1 }

        viewModel.onEvent(PendingEvent.DeleteRequested(id))
        await { it.bills.isEmpty() }

        // 第二次删除：仓库抛 NotFound，页面只应拿到错误文案。
        viewModel.onEvent(PendingEvent.DeleteRequested(id))
        val failed = await { it.errorMessage != null }
        assertTrue(
            "期望包含“账单不存在”，实际 ${failed.errorMessage?.text}",
            failed.errorMessage!!.text.contains("账单不存在"),
        )
        assertTrue(failed.bills.isEmpty())
    }

    /**
     * 提示的可见时长纯函数：页面用它决定"还能显示多久"，过期的直接丢弃。
     *
     * 这条覆盖用户报过的问题——提示显示中切到别的页面，回来时它会再播一遍。
     * 现在按系统时间算剩余时长，切走的时间也算在 3 秒里。
     */
    @Test
    fun `提示按系统时间计算剩余可见时长`() {
        val message = TransientMessage(text = "已删除", createdAt = 1_000L)

        assertEquals(MESSAGE_VISIBLE_MILLIS, message.remainingVisibleMillis(now = 1_000L))
        assertEquals(1_500L, message.remainingVisibleMillis(now = 2_500L))
        assertTrue(message.remainingVisibleMillis(now = 4_000L) <= 0L)
        assertTrue(message.remainingVisibleMillis(now = 60_000L) <= 0L)
    }

    /** 通知条目形态的待归类账单：`pending` 且分类为空，`notification` 来源必须带去重键。 */
    private suspend fun addPendingBill(amount: Double): Long = repository.add(
        Bill(
            amount = amount,
            category = "",
            time = System.currentTimeMillis(),
            isIncome = false,
            note = "微信支付",
            source = Bill.SOURCE_NOTIFICATION,
            status = Bill.STATUS_PENDING,
            externalKey = "notif-$amount",
            appSource = Bill.APP_SOURCE_WECHAT,
        ),
    )

    /** 轮询等待条件成立；失败时把当前状态带进断言信息，便于定位。 */
    private fun await(
        timeoutMillis: Long = 10_000,
        predicate: (PendingUiState) -> Boolean,
    ): PendingUiState {
        val deadline = System.currentTimeMillis() + timeoutMillis
        while (System.currentTimeMillis() < deadline) {
            val state = viewModel.uiState.value
            if (predicate(state)) return state
            Thread.sleep(20)
        }
        throw AssertionError("等待超时（${timeoutMillis}ms），当前状态：${viewModel.uiState.value}")
    }
}
