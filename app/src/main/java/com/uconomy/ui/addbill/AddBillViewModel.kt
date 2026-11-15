package com.uconomy.ui.addbill

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.uconomy.data.model.Bill
import com.uconomy.data.model.Category
import com.uconomy.data.repository.LedgerRepository
import com.uconomy.ui.common.TransientMessage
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

data class AddBillUiState(
    val isIncome: Boolean = false,
    val categories: List<Category> = emptyList(),
    val selectedCategory: String? = null,
    val amountText: String = "",
    val time: Long = System.currentTimeMillis(),
    val note: String = "",
    /** 编辑已有账单时为 true，标题与保存按钮文案据此切换。 */
    val isEditing: Boolean = false,
    val isSaving: Boolean = false,
    val isLoadingCategories: Boolean = true,
    val errorMessage: TransientMessage? = null,
) {
    val amountValid: Boolean
        get() = (amountText.toDoubleOrNull() ?: 0.0) > 0.0

    val canSave: Boolean
        get() = amountValid && selectedCategory != null && note.length <= Bill.NOTE_MAX_LENGTH && !isSaving
}

sealed interface AddBillEvent {
    data class DirectionChanged(val isIncome: Boolean) : AddBillEvent
    data class CategorySelected(val name: String) : AddBillEvent
    data class AmountChanged(val text: String) : AddBillEvent
    data class TimeChanged(val millis: Long) : AddBillEvent
    data class NoteChanged(val note: String) : AddBillEvent
    data object SaveClicked : AddBillEvent
    data object AddCustomClicked : AddBillEvent
    data object ErrorShown : AddBillEvent
}

sealed interface AddBillEffect {
    data object NavigateBack : AddBillEffect
    data class NavigateToCategories(val isIncome: Boolean) : AddBillEffect
}

/**
 * 新增/编辑记账：支出/收入切换、分类选择、金额、时间、备注。
 *
 * 「+ 自定义」跳转分类管理新建分类；返回后通过 [customCategoryCreated] 自动选中。
 * 传入 `editingBillId > 0` 时进入编辑模式：表单预填该账单，保存走更新而不是新增。
 */
class AddBillViewModel(
    private val repository: LedgerRepository,
    initialNote: String = "",
    initialTime: Long = 0L,
    /** 由「无法识别」页补录时传入的事件 id，保存成功后把事件标记为已解析。 */
    private val linkedEventId: Long = 0L,
    /** 编辑模式下的账单 id；0 表示新增。 */
    private val editingBillId: Long = 0L,
) : ViewModel() {

    private val _uiState = MutableStateFlow(
        AddBillUiState(
            // 补录场景预填通知原文，用户一眼能看到这笔是什么；时间取通知时间而非当前时间，
            // 否则补录昨天的通知会记成今天（账单按 time 排序与统计）。
            note = initialNote.take(Bill.NOTE_MAX_LENGTH),
            time = initialTime.takeIf { it > 0L } ?: System.currentTimeMillis(),
        ),
    )
    val uiState: StateFlow<AddBillUiState> = _uiState.asStateFlow()

    private val _effects = Channel<AddBillEffect>(Channel.BUFFERED)
    val effects = _effects.receiveAsFlow()

    private var categoriesJob: Job? = null
    private var pendingCreatedCategory: String? = null

    /** 编辑模式下的原始账单；保存时在它基础上覆盖用户改过的字段。 */
    private var originalBill: Bill? = null

    init {
        if (editingBillId > 0L) {
            loadEditingBill()
        } else {
            loadCategories(isIncome = false)
        }
    }

    /**
     * 编辑模式：把已有账单填进表单。
     *
     * 先回填表单再按账单的收支方向拉分类——顺序反了，[loadCategories] 的
     * 「选中项必须在可选项里」校验会把刚回填的分类清掉。
     */
    private fun loadEditingBill() {
        viewModelScope.launch {
            try {
                val bill = repository.billById(editingBillId)
                    ?: throw IllegalStateException("账单不存在或已被删除")
                originalBill = bill
                _uiState.update {
                    it.copy(
                        isEditing = true,
                        isIncome = bill.isIncome,
                        amountText = formatAmountForInput(bill.amount),
                        time = bill.time,
                        note = bill.note,
                        selectedCategory = bill.category.takeIf { name -> name.isNotBlank() },
                        isLoadingCategories = true,
                    )
                }
                loadCategories(bill.isIncome)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                _uiState.update {
                    it.copy(
                        isLoadingCategories = false,
                        errorMessage = TransientMessage(error.message ?: "加载账单失败"),
                    )
                }
            }
        }
    }

    /** 金额回填成「12」而不是「12.0」，避免用户看到多余的尾零。 */
    private fun formatAmountForInput(amount: Double): String =
        if (amount % 1.0 == 0.0) amount.toLong().toString() else amount.toString()

    fun onEvent(event: AddBillEvent) {
        when (event) {
            is AddBillEvent.DirectionChanged -> {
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

            is AddBillEvent.CategorySelected -> _uiState.update { state ->
                if (state.categories.any { it.name == event.name }) {
                    state.copy(selectedCategory = event.name)
                } else {
                    state
                }
            }

            is AddBillEvent.AmountChanged -> _uiState.update {
                it.copy(amountText = sanitizeMoneyInput(event.text))
            }

            is AddBillEvent.TimeChanged -> {
                if (event.millis > 0L) _uiState.update { it.copy(time = event.millis) }
            }

            is AddBillEvent.NoteChanged -> _uiState.update {
                it.copy(note = event.note.take(Bill.NOTE_MAX_LENGTH))
            }

            AddBillEvent.SaveClicked -> save()
            AddBillEvent.AddCustomClicked -> _effects.trySend(
                AddBillEffect.NavigateToCategories(_uiState.value.isIncome),
            )

            AddBillEvent.ErrorShown -> _uiState.update { it.copy(errorMessage = null) }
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
        if (!state.canSave) return
        val amount = state.amountText.toDoubleOrNull() ?: return
        val category = state.selectedCategory ?: return

        viewModelScope.launch {
            _uiState.update { it.copy(isSaving = true, errorMessage = null) }
            try {
                val original = originalBill
                if (original != null) {
                    // 编辑：保留 source/status/externalKey/appSource，只覆盖用户能改的字段。
                    // 否则通知自动录入的账单改一次金额就会退化成手动录入，并丢掉去重键。
                    repository.update(
                        original.copy(
                            amount = amount,
                            category = category,
                            time = state.time,
                            isIncome = state.isIncome,
                            note = state.note,
                        ),
                    )
                } else {
                    val billId = repository.add(
                        Bill(
                            amount = amount,
                            category = category,
                            time = state.time,
                            isIncome = state.isIncome,
                            note = state.note,
                            source = Bill.SOURCE_MANUAL,
                            status = Bill.STATUS_CONFIRMED,
                        ),
                    )
                    linkEventIfNeeded(billId)
                }
                _effects.send(AddBillEffect.NavigateBack)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                _uiState.update {
                    it.copy(isSaving = false, errorMessage = TransientMessage(error.message ?: "保存失败"))
                }
            }
        }
    }

    /**
     * 补录后把事件标记为已解析。
     *
     * 账单已经写库，这里的失败（例如事件被清理）不应让用户以为没记上，
     * 所以吞掉异常：事件留在「无法识别」里最多再被忽略一次，代价远小于误报保存失败。
     */
    private suspend fun linkEventIfNeeded(billId: Long) {
        if (linkedEventId <= 0L) return
        try {
            repository.linkEventToBill(linkedEventId, billId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // 见方法注释：账单已保存，事件关联失败可忽略。
        }
    }

    companion object {
        fun factory(
            repository: LedgerRepository,
            initialNote: String = "",
            initialTime: Long = 0L,
            linkedEventId: Long = 0L,
            editingBillId: Long = 0L,
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                AddBillViewModel(
                    repository = repository,
                    initialNote = initialNote,
                    initialTime = initialTime,
                    linkedEventId = linkedEventId,
                    editingBillId = editingBillId,
                )
            }
        }
    }
}
