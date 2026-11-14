package com.uconomy.ui.editbill

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.uconomy.data.local.UconomyDatabase
import com.uconomy.data.model.Bill
import com.uconomy.data.repository.LedgerRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.OffsetDateTime
import java.time.ZoneId

/**
 * 编辑记账 ViewModel 的行为测试。
 *
 * 用 Robolectric + 内存库真跑 Room，`Dispatchers.setMain` 让 `viewModelScope` 正常启动；
 * 异步查询完成时间不确定，因此断言前统一 `first { … }` 等状态到位，而不是 sleep。
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class EditBillViewModelTest {

    private val now: Long = OffsetDateTime.parse("2026-11-12T12:00:00+08:00")
        .toInstant()
        .toEpochMilli()

    private lateinit var db: UconomyDatabase
    private lateinit var repo: LedgerRepository

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = UconomyDatabase.buildInMemory(context)
        repo = LedgerRepository(db, ZoneId.of("Asia/Shanghai"))
    }

    @After
    fun tearDown() {
        db.close()
        Dispatchers.resetMain()
    }

    @Test
    fun `加载后预填分类金额时间与备注`() = runTest {
        val id = addBill(amount = 12.5, note = "午饭")

        val viewModel = EditBillViewModel(repo, id)
        val state = viewModel.uiState.first { !it.isLoading }

        assertNotNull(state.bill)
        assertFalse(state.missing)
        assertEquals("餐饮", state.selectedCategory)
        assertEquals("12.5", state.amountText)
        assertEquals(now, state.time)
        assertEquals("午饭", state.note)
        assertFalse(state.isIncome)
    }

    @Test
    fun `保存后写回可编辑字段并保留来源信息`() = runTest {
        val id = repo.add(
            Bill(
                amount = 20.0,
                category = "餐饮",
                time = now,
                isIncome = false,
                source = Bill.SOURCE_NOTIFICATION,
                status = Bill.STATUS_CONFIRMED,
                externalKey = "notify-key-1",
                appSource = Bill.APP_SOURCE_WECHAT,
            ),
        )
        val newTime = now + 3_600_000L

        val viewModel = EditBillViewModel(repo, id)
        viewModel.uiState.first { !it.isLoading && !it.isLoadingCategories }
        viewModel.onEvent(EditBillEvent.AmountChanged("35.5"))
        viewModel.onEvent(EditBillEvent.TimeChanged(newTime))
        viewModel.onEvent(EditBillEvent.NoteChanged("改过的备注"))
        viewModel.onEvent(EditBillEvent.CategorySelected("交通"))
        viewModel.onEvent(EditBillEvent.SaveClicked)
        viewModel.effects.first { it is EditBillEffect.NavigateBack }

        val updated = repo.billById(id)
        assertNotNull(updated)
        assertEquals(35.5, updated!!.amount, 0.001)
        assertEquals("交通", updated.category)
        assertEquals(newTime, updated.time)
        assertEquals("改过的备注", updated.note)
        // 通知来源的字段不在编辑页展示，保存时必须原样保留，否则去重键会丢。
        assertEquals(Bill.SOURCE_NOTIFICATION, updated.source)
        assertEquals("notify-key-1", updated.externalKey)
        assertEquals(Bill.APP_SOURCE_WECHAT, updated.appSource)
    }

    @Test
    fun `切换方向会清空分类并换成收入分类`() = runTest {
        val id = addBill()

        val viewModel = EditBillViewModel(repo, id)
        viewModel.uiState.first { !it.isLoadingCategories }
        viewModel.onEvent(EditBillEvent.DirectionChanged(isIncome = true))
        val state = viewModel.uiState.first { it.isIncome && !it.isLoadingCategories }

        assertNull(state.selectedCategory)
        assertTrue(state.categories.any { it.name == "工资" })
        assertFalse(state.categories.any { it.name == "餐饮" })
        assertFalse(state.canSave)
    }

    @Test
    fun `改成收入并选好分类后可以保存`() = runTest {
        val id = addBill()

        val viewModel = EditBillViewModel(repo, id)
        viewModel.uiState.first { !it.isLoadingCategories }
        viewModel.onEvent(EditBillEvent.DirectionChanged(isIncome = true))
        viewModel.uiState.first { it.isIncome && !it.isLoadingCategories }
        viewModel.onEvent(EditBillEvent.CategorySelected("工资"))
        viewModel.onEvent(EditBillEvent.SaveClicked)
        viewModel.effects.first { it is EditBillEffect.NavigateBack }

        val updated = repo.billById(id)
        assertNotNull(updated)
        assertTrue(updated!!.isIncome)
        assertEquals("工资", updated.category)
    }

    @Test
    fun `删除需要先确认`() = runTest {
        val id = addBill()

        val viewModel = EditBillViewModel(repo, id)
        viewModel.uiState.first { !it.isLoading }

        viewModel.onEvent(EditBillEvent.DeleteClicked)
        assertTrue(viewModel.uiState.value.showDeleteDialog)
        // 只是弹框，账单还在。
        assertNotNull(repo.billById(id))

        viewModel.onEvent(EditBillEvent.DeleteDismissed)
        assertFalse(viewModel.uiState.value.showDeleteDialog)
        assertNotNull(repo.billById(id))

        viewModel.onEvent(EditBillEvent.DeleteClicked)
        viewModel.onEvent(EditBillEvent.DeleteConfirmed)
        viewModel.effects.first { it is EditBillEffect.NavigateBack }

        assertNull(repo.billById(id))
    }

    @Test
    fun `账单不存在时标记为不可编辑`() = runTest {
        val viewModel = EditBillViewModel(repo, 999L)
        val state = viewModel.uiState.first { !it.isLoading }

        assertTrue(state.missing)
        assertNull(state.bill)
        assertFalse(state.canSave)
        assertFalse(state.canDelete)
    }

    @Test
    fun `待归类账单不进入编辑`() = runTest {
        val id = repo.add(
            Bill(
                amount = 8.0,
                category = "",
                time = now,
                isIncome = false,
                status = Bill.STATUS_PENDING,
            ),
        )

        val viewModel = EditBillViewModel(repo, id)
        val state = viewModel.uiState.first { !it.isLoading }

        assertTrue(state.missing)
        assertNull(state.bill)
    }

    private suspend fun addBill(amount: Double = 10.0, note: String = ""): Long =
        repo.add(
            Bill(
                amount = amount,
                category = "餐饮",
                time = now,
                isIncome = false,
                note = note,
                source = Bill.SOURCE_MANUAL,
                status = Bill.STATUS_CONFIRMED,
            ),
        )
}
