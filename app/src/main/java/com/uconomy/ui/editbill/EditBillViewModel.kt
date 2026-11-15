package com.uconomy.ui.editbill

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

data class EditBillUiState(
    val bill: Bill? = null,
    val isIncome: Boolean = false,
    val categories: List<Category> = emptyList(),
    val selectedCategory: String? = null,
    val amountText: String = "",
    val time: Long = 0L,
    val note: String = "",
    val isLoading: Boolean = true,
    val isLoadingCategories: Boolean = true,
    val isSaving: Boolean = false,
    val isDeleting: Boolean = false,
    /** 账单不存在或不是已确认状态：页面只展示提示，不允许再编辑。 */
    val missing: Boolean = false,
    val showDeleteDialog: Boolean = false,
    val errorMessage: TransientMessage? = null,
) {
    val amountValid: Boolean
        get() = (amountText.toDoubleOrNull() ?: 0.0) > 0.0

    val canSave: Boolean
        get() = bill != null &&
            selectedCategory != null &&
            amountValid &&
            note.length <= Bill.NOTE_MAX_LENGTH &&
            !isSaving &&
            !isDeleting

    val canDelete: Boolean
        get() = bill != null && !isSaving && !isDeleting
}

sealed interface EditBillEvent {
    data class DirectionChanged(val isIncome: Boolean) : EditBillEvent
    data class CategorySelected(val name: String) : EditBillEvent
    data class AmountChanged(val text: String) : EditBillEvent
    data class TimeChanged(val millis: Long) : EditBillEvent
    data class NoteChanged(val note: String) : EditBillEvent
    data object SaveClicked : EditBillEvent
    data object DeleteClicked : EditBillEvent
    data object DeleteConfirmed : EditBillEvent
    data object DeleteDismissed : EditBillEvent
    data object AddCustomClicked : EditBillEvent
    data object ErrorShown : EditBillEvent
}

sealed interface EditBillEffect {
    data object NavigateBack : EditBillEffect
    data class NavigateToCategories(val isIncome: Boolean) : EditBillEffect
}

/**
 * 编辑记账：读取已有账单并允许修改分类、金额、时间、收支方向与备注，或直接删除。
 *
 * 与「新增记账」的区别：
 * - 保存走 `repository.update` 而不是 `add`，因此必须用 `bill.copy(...)` 只覆盖用户能改的字段：
 *   通知来源账单的 `externalKey`/`appSource` 是去重与来源标记，丢掉 `externalKey` 会让校验直接失败；
 * - 方向可以改，但分类按方向隔离，切换方向时清空已选分类并重新订阅分类列表；
 * - 只处理 `confirmed` 账单：`pending` 账单要求分类为空，应由「待归类」页处理。
 */
class EditBillViewModel(
    private val repository: LedgerRepository,
    private val billId: Long,
) : ViewModel() {

    private val _uiState = MutableStateFlow(EditBillUiState())
    val uiState: StateFlow<EditBillUiState> = _uiState.asStateFlow()

    private val _effects = Channel<EditBillEffect>(Channel.BUFFERED)
    val effects = _effects.receiveAsFlow()

    private var categoriesJob: Job? = null
    private var pendingCreatedCategory: String? = null

    init {
        loadBill()
    }

    fun onEvent(event: EditBillEvent) {
        when (event) {
            is EditBillEvent.DirectionChanged -> {
                if (_uiState.value.isIncome == event.isIncome) return
                pendingCreatedCategory = null
                _uiState.update {
                    it.copy(
                        isIncome = event.isIncome,
                        selectedCategory = null,
                        categories = emptyList(),
                        isLoadingCategories = true,
                    )
                }
                loadCategories(event.isIncome)
            }

            is EditBillEvent.CategorySelected -> _uiState.update { state ->
                if (state.categories.any { it.name == event.name }) {
                    state.copy(selectedCategory = event.name)
                } else {
                    state
                }
            }

            is EditBillEvent.AmountChanged -> _uiState.update {
                it.copy(amountText = sanitizeMoneyInput(event.text))
            }

            is EditBillEvent.TimeChanged -> {
                if (event.millis > 0L) _uiState.update { it.copy(time = event.millis) }
            }

            is EditBillEvent.NoteChanged -> _uiState.update {
                it.copy(note = event.note.take(Bill.NOTE_MAX_LENGTH))
            }

            EditBillEvent.SaveClicked -> save()
            EditBillEvent.DeleteClicked -> {
                if (_uiState.value.canDelete) {
                    _uiState.update { it.copy(showDeleteDialog = true, errorMessage = null) }
                }
            }

            EditBillEvent.DeleteConfirmed -> {
                _uiState.update { it.copy(showDeleteDialog = false) }
                delete()
            }

            EditBillEvent.DeleteDismissed -> _uiState.update { it.copy(showDeleteDialog = false) }

            EditBillEvent.AddCustomClicked -> _effects.trySend(
                EditBillEffect.NavigateToCategories(_uiState.value.isIncome),
            )

            EditBillEvent.ErrorShown -> _uiState.update { it.copy(errorMessage = null) }
        }
    }

    /** 分类管理页新建成功后回调：若分类已出现在当前列表则立即选中。 */
    fun customCategoryCreated(name: String) {
        val state = _uiState.value
        if (state.categories.any { it.name == name }) {
            _uiState.update { it.copy(selectedCategory = name) }
        } else {
            pendingCreatedCategory = name
        }
    }

    private fun loadBill() {
        viewModelScope.launch {
            val bill = repository.billById(billId)
            if (bill == null || bill.status != Bill.STATUS_CONFIRMED) {
                // 账单被别处删除，或这条记录还在待归类状态：没有可编辑的内容。
                _uiState.update { it.copy(isLoading = false, missing = true) }
                return@launch
            }
            _uiState.update {
                it.copy(
                    bill = bill,
                    isIncome = bill.isIncome,
                    amountText = formatMoneyForInput(bill.amount),
                    time = bill.time,
                    note = bill.note,
                    selectedCategory = bill.category,
                    isLoading = false,
                )
            }
            loadCategories(bill.isIncome)
        }
    }

    private fun loadCategories(isIncome: Boolean) {
        categoriesJob?.cancel()
        categoriesJob = viewModelScope.launch {
            repository.categories(isIncome).collect { categories ->
                val pending = pendingCreatedCategory
                val selectable = categories.map { it.name }
                val selected = when {
                    pending != null && pending in selectable -> {
                        pendingCreatedCategory = null
                        pending
                    }

                    else -> _uiState.value.selectedCategory?.takeIf { it in selectable }
                }
                _uiState.update {
                    it.copy(
                        categories = categories,
                        selectedCategory = selected,
                        isLoadingCategories = false,
                    )
                }
            }
        }
    }

    private fun save() {
        val state = _uiState.value
        val bill = state.bill ?: return
        if (!state.canSave) return
        val amount = state.amountText.toDoubleOrNull() ?: return
        val category = state.selectedCategory ?: return

        viewModelScope.launch {
            _uiState.update { it.copy(isSaving = true, errorMessage = null) }
            try {
                repository.update(
                    bill.copy(
                        amount = amount,
                        category = category,
                        time = state.time,
                        isIncome = state.isIncome,
                        note = state.note,
                    ),
                )
                _effects.send(EditBillEffect.NavigateBack)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                _uiState.update {
                    it.copy(isSaving = false, errorMessage = TransientMessage(error.message ?: "保存失败"))
                }
            }
        }
    }

    private fun delete() {
        val state = _uiState.value
        val bill = state.bill ?: return
        if (!state.canDelete) return

        viewModelScope.launch {
            _uiState.update { it.copy(isDeleting = true, errorMessage = null) }
            try {
                repository.delete(bill.id)
                _effects.send(EditBillEffect.NavigateBack)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                _uiState.update {
                    it.copy(isDeleting = false, errorMessage = TransientMessage(error.message ?: "删除失败"))
                }
            }
        }
    }

    companion object {
        fun factory(repository: LedgerRepository, billId: Long): ViewModelProvider.Factory =
            viewModelFactory {
                initializer { EditBillViewModel(repository, billId) }
            }
    }
}
