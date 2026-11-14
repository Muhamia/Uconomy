package com.uconomy.ui.pending

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.uconomy.data.model.Bill
import com.uconomy.data.repository.LedgerRepository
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
    val infoMessage: String? = null,
    val errorMessage: String? = null,
)

sealed interface PendingEvent {
    data class Classified(val billId: Long, val categoryName: String) : PendingEvent
    data object ClassifiedShown : PendingEvent
    data class UndoRequested(val billId: Long) : PendingEvent
    data object InfoShown : PendingEvent
    data object ErrorShown : PendingEvent
}

/**
 * 待归类页：只负责列表与撤销。
 *
 * 归类交互被拆到独立的分类页（[com.uconomy.ui.classify.ClassifyScreen]），
 * 因此这里不再持有分类候选与弹窗状态——两个来源（列表点击、分类页返回）都只是“结果回传”。
 *
 * 撤销与归类是两条独立的写路径：
 * - 归类在分类页内完成（`confirmBill` 同时改金额与分类）；
 * - 撤销在这里完成（`revertToPending`），因为用户点 Snackbar 时分类页已经出栈。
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
        }
    }

    private fun undo(billId: Long) {
        viewModelScope.launch {
            try {
                repository.revertToPending(billId)
                _uiState.update { it.copy(infoMessage = "已撤销，记录回到待归类") }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                _uiState.update { it.copy(errorMessage = error.message ?: "撤销失败") }
            }
        }
    }

    companion object {
        fun factory(repository: LedgerRepository): ViewModelProvider.Factory = viewModelFactory {
            initializer { PendingViewModel(repository) }
        }
    }
}
