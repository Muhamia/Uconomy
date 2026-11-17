package com.uconomy.ui.classify

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.uconomy.data.model.Bill
import com.uconomy.data.model.Category
import com.uconomy.data.repository.LedgerRepository
import com.uconomy.ui.common.TransientMessage
import com.uconomy.ui.common.formatMoneyForInput
import com.uconomy.ui.common.sanitizeMoneyInput
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ClassifyUiState(
    val bill: Bill? = null,
    val categories: List<Category> = emptyList(),
    val selectedCategory: String? = null,
    val amountText: String = "",
    /**
     * 备注：初始值是通知原文（通知导入的账单把它存在 `Bill.note` 里），
     * 用户可以整段改写成自己的备注，确认时原样写回。
     */
    val note: String = "",
    val isLoading: Boolean = true,
    val isSaving: Boolean = false,
    /** 账单不存在或已经不是待归类状态：页面只展示提示，不允许再确认。 */
    val missing: Boolean = false,
    val errorMessage: TransientMessage? = null,
) {
    val amountValid: Boolean
        get() = (amountText.toDoubleOrNull() ?: 0.0) > 0.0

    val canConfirm: Boolean
        get() = bill != null && selectedCategory != null && amountValid && !isSaving
}

sealed interface ClassifyEvent {
    data class CategorySelected(val name: String) : ClassifyEvent
    data class AmountChanged(val text: String) : ClassifyEvent
    data class NoteChanged(val note: String) : ClassifyEvent
    data object ConfirmClicked : ClassifyEvent
    data object ErrorShown : ClassifyEvent
}

sealed interface ClassifyEffect {
    data class Classified(val billId: Long, val categoryName: String) : ClassifyEffect
}

/**
 * 归类页：把一条待归类账单归到分类上。
 *
 * 与「新增记账」的区别：
 * - 收支方向、时间、来源都是**只读**的，来自通知，用户改这些等于伪造记录；
 * - 金额与备注允许修改：通知偶尔会把「余额」「优惠前金额」写进正文，真实成交价需要人工确认；
 *   备注字段本身就是通知原文，用户可以直接在上面改写或清空；
 * - 不提供“自定义分类”的自动回填：分类页只是临时页面，返回后分类网格会因 Flow 刷新而出现新分类。
 */
class ClassifyViewModel(
    private val repository: LedgerRepository,
    private val billId: Long,
) : ViewModel() {

    private val _uiState = MutableStateFlow(ClassifyUiState())
    val uiState: StateFlow<ClassifyUiState> = _uiState.asStateFlow()

    private val _effects = Channel<ClassifyEffect>(Channel.BUFFERED)
    val effects = _effects.receiveAsFlow()

    private var categoriesJob: Job? = null

    init {
        loadBill()
    }

    fun onEvent(event: ClassifyEvent) {
        when (event) {
            is ClassifyEvent.CategorySelected -> _uiState.update { state ->
                if (state.categories.any { it.name == event.name }) {
                    state.copy(selectedCategory = event.name)
                } else {
                    state
                }
            }

            is ClassifyEvent.AmountChanged -> _uiState.update {
                it.copy(amountText = sanitizeMoneyInput(event.text))
            }

            is ClassifyEvent.NoteChanged -> _uiState.update {
                it.copy(note = event.note.take(Bill.NOTE_MAX_LENGTH))
            }

            ClassifyEvent.ConfirmClicked -> confirm()
            ClassifyEvent.ErrorShown -> _uiState.update { it.copy(errorMessage = null) }
        }
    }

    private fun loadBill() {
        viewModelScope.launch {
            val bill = repository.billById(billId)
            if (bill == null || bill.status != Bill.STATUS_PENDING) {
                // 用户可能在两个页面之间来回切，期间这条记录已被处理（例如撤销后又归类）。
                _uiState.update { it.copy(isLoading = false, missing = true) }
                return@launch
            }
            _uiState.update {
                it.copy(
                    bill = bill,
                    amountText = formatMoneyForInput(bill.amount),
                    note = bill.note.take(Bill.NOTE_MAX_LENGTH),
                    isLoading = false,
                )
            }
            categoriesJob = viewModelScope.launch {
                repository.categories(bill.isIncome).collect { categories ->
                    _uiState.update { state ->
                        state.copy(
                            categories = categories,
                            // 分类可能被改名/删除，保留仍然存在的选中项。
                            selectedCategory = state.selectedCategory
                                ?.takeIf { name -> categories.any { it.name == name } },
                        )
                    }
                }
            }
        }
    }

    private fun confirm() {
        val state = _uiState.value
        val bill = state.bill ?: return
        val category = state.selectedCategory ?: return
        // canConfirm 已保证金额可解析且大于 0，这里再取一次是为了拿到 double。
        val amount = state.amountText.toDoubleOrNull() ?: return

        viewModelScope.launch {
            _uiState.update { it.copy(isSaving = true, errorMessage = null) }
            try {
                repository.confirmBill(bill.id, category, amount, note = state.note)
                _effects.send(ClassifyEffect.Classified(bill.id, category))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                _uiState.update {
                    it.copy(isSaving = false, errorMessage = TransientMessage(error.message ?: "归类失败"))
                }
            }
        }
    }

    companion object {
        fun factory(repository: LedgerRepository, billId: Long): ViewModelProvider.Factory =
            viewModelFactory {
                initializer { ClassifyViewModel(repository, billId) }
            }
    }
}
