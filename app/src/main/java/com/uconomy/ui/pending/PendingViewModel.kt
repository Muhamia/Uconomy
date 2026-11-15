package com.uconomy.ui.pending

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.uconomy.data.model.Bill
import com.uconomy.data.repository.LedgerRepository
import com.uconomy.ui.common.TransientMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** 分类页返回后要提示的“刚归类”结果，用于显示带「撤销」的 Snackbar。 */
data class JustClassified(val billId: Long, val categoryName: String)

data class PendingUiState(
    val bills: List<Bill> = emptyList(),
    val isLoading: Boolean = true,
    val justClassified: JustClassified? = null,
    val infoMessage: TransientMessage? = null,
    val errorMessage: TransientMessage? = null,
)

sealed interface PendingEvent {
    data class Classified(val billId: Long, val categoryName: String) : PendingEvent
    data object ClassifiedShown : PendingEvent
    data class UndoRequested(val billId: Long) : PendingEvent

    /** 误读取（余额、优惠前金额被当成交易）只能整条丢弃；确认对话框在页面层，这里只执行写入。 */
    data class DeleteRequested(val billId: Long) : PendingEvent
    data object InfoShown : PendingEvent
    data object ErrorShown : PendingEvent
}

/**
 * 待归类页：只负责列表、撤销与删除。
 *
 * 归类交互被拆到独立的分类页（[com.uconomy.ui.classify.ClassifyScreen]），
 * 因此这里不再持有分类候选与弹窗状态——两个来源（列表点击、分类页返回）都只是“结果回传”。
 *
 * 撤销、删除与归类是三条独立的写路径：
 * - 归类在分类页内完成（`confirmBill` 同时改金额与分类）；
 * - 撤销在这里完成（`revertToPending`），因为用户点 Snackbar 时分类页已经出栈；
 * - 删除也在这里完成（`delete`），用于丢弃误读取的通知条目，确认对话框由页面负责。
 */
class PendingViewModel(private val repository: LedgerRepository) : ViewModel() {

    private val _uiState = MutableStateFlow(PendingUiState())
    val uiState: StateFlow<PendingUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            repository.pendingBills().collect { bills ->
                _uiState.update { it.copy(bills = bills, isLoading = false) }
            }
        }
    }

    fun onEvent(event: PendingEvent) {
        when (event) {
            is PendingEvent.Classified -> _uiState.update {
                it.copy(justClassified = JustClassified(event.billId, event.categoryName))
            }

            PendingEvent.ClassifiedShown -> _uiState.update { it.copy(justClassified = null) }
            PendingEvent.InfoShown -> _uiState.update { it.copy(infoMessage = null) }
            PendingEvent.ErrorShown -> _uiState.update { it.copy(errorMessage = null) }

            is PendingEvent.UndoRequested -> undo(event.billId)
            is PendingEvent.DeleteRequested -> delete(event.billId)
        }
    }

    private fun undo(billId: Long) {
        viewModelScope.launch {
            try {
                repository.revertToPending(billId)
                _uiState.update { it.copy(infoMessage = TransientMessage("已撤销，记录回到待归类")) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                _uiState.update { it.copy(errorMessage = TransientMessage(error.message ?: "撤销失败")) }
            }
        }
    }

    /**
     * 删除一条待归类账单（误读取时使用）。
     *
     * 只删账单、不动 `notification_events`：该事件仍带着原来的 `billId`，
     * 同一条通知被系统再次推送时依旧走 `Duplicate` 分支，不会把误读取的条目重新生成出来。
     */
    private fun delete(billId: Long) {
        viewModelScope.launch {
            try {
                repository.delete(billId)
                _uiState.update { it.copy(infoMessage = TransientMessage("已删除")) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                _uiState.update { it.copy(errorMessage = TransientMessage(error.message ?: "删除失败")) }
            }
        }
    }

    companion object {
        fun factory(repository: LedgerRepository): ViewModelProvider.Factory = viewModelFactory {
            initializer { PendingViewModel(repository) }
        }
    }
}
