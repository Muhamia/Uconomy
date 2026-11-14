package com.uconomy.ui.bills

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.uconomy.data.model.Bill
import com.uconomy.data.model.Granularity
import com.uconomy.data.model.Point
import com.uconomy.data.model.Range
import com.uconomy.data.model.Summary
import com.uconomy.data.repository.LedgerRepository
import com.uconomy.ui.common.dayRange
import com.uconomy.ui.common.monthRange
import com.uconomy.ui.common.shiftMonth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class BillsViewMode { LIST, CALENDAR }

data class BillsUiState(
    val monthAnchor: Long = System.currentTimeMillis(),
    val viewMode: BillsViewMode = BillsViewMode.LIST,
    val selectedDay: Long? = null,
    val bills: List<Bill> = emptyList(),
    val dayHasExpense: Set<Long> = emptySet(),
    val monthSummary: Summary? = null,
    val categoryEmoji: Map<String, String> = emptyMap(),
    /** 点击某条账单后弹出的操作菜单目标；null 表示菜单未打开。 */
    val actionTarget: Bill? = null,
    /** 等待二次确认删除的账单；null 表示确认框未打开。 */
    val deleteTarget: Bill? = null,
    val infoMessage: String? = null,
    val isLoading: Boolean = true,
    val errorMessage: String? = null,
)

sealed interface BillsEvent {
    data object ToggleViewMode : BillsEvent
    data object PreviousMonth : BillsEvent
    data object NextMonth : BillsEvent
    data class DaySelected(val dayStartMillis: Long) : BillsEvent
    data object AddClicked : BillsEvent
    data class BillClicked(val bill: Bill) : BillsEvent
    data object ActionDismissed : BillsEvent
    data object EditClicked : BillsEvent
    data object DeleteClicked : BillsEvent
    data object DeleteDismissed : BillsEvent
    data object DeleteConfirmed : BillsEvent
    data object InfoShown : BillsEvent
    data object ErrorShown : BillsEvent
}

sealed interface BillsEffect {
    data object NavigateToAddBill : BillsEffect
    data class NavigateToEditBill(val billId: Long) : BillsEffect
}

/**
 * 账单页：按月浏览，列表视图按天分组，日历视图按日期筛选。
 *
 * 月份切换时重新订阅该月账单 Flow，并单独加载月汇总与日历标记（支出 > 0 的日期）。
 */
class BillsViewModel(private val repository: LedgerRepository) : ViewModel() {

    private val _uiState = MutableStateFlow(BillsUiState())
    val uiState: StateFlow<BillsUiState> = _uiState.asStateFlow()

    private val _effects = Channel<BillsEffect>(Channel.BUFFERED)
    val effects = _effects.receiveAsFlow()

    private var monthJob: Job? = null
    private var monthBills: List<Bill> = emptyList()
    private var monthTrend: List<Point> = emptyList()

    init {
        bindMonth(_uiState.value.monthAnchor)
        viewModelScope.launch {
            combine(
                repository.categories(isIncome = false),
                repository.categories(isIncome = true),
            ) { expense, income ->
                (expense + income).associate { it.name to it.emoji }
            }.collect { emojiByName ->
                _uiState.update { it.copy(categoryEmoji = emojiByName) }
            }
        }
    }

    fun onEvent(event: BillsEvent) {
        when (event) {
            BillsEvent.ToggleViewMode -> {
                val next = if (_uiState.value.viewMode == BillsViewMode.LIST) {
                    BillsViewMode.CALENDAR
                } else {
                    BillsViewMode.LIST
                }
                _uiState.update {
                    it.copy(
                        viewMode = next,
                        selectedDay = if (next == BillsViewMode.LIST) null else it.selectedDay,
                    )
                }
                rebuild()
            }

            BillsEvent.PreviousMonth -> bindMonth(shiftMonth(_uiState.value.monthAnchor, -1))
            BillsEvent.NextMonth -> bindMonth(shiftMonth(_uiState.value.monthAnchor, 1))
            is BillsEvent.DaySelected -> {
                _uiState.update {
                    it.copy(selectedDay = if (it.selectedDay == event.dayStartMillis) null else event.dayStartMillis)
                }
                rebuild()
            }

            BillsEvent.AddClicked -> _effects.trySend(BillsEffect.NavigateToAddBill)
            is BillsEvent.BillClicked -> _uiState.update { it.copy(actionTarget = event.bill) }
            BillsEvent.ActionDismissed -> _uiState.update { it.copy(actionTarget = null) }
            BillsEvent.EditClicked -> {
                val bill = _uiState.value.actionTarget ?: return
                _uiState.update { it.copy(actionTarget = null) }
                _effects.trySend(BillsEffect.NavigateToEditBill(bill.id))
            }

            BillsEvent.DeleteClicked -> _uiState.update {
                val target = it.actionTarget
                it.copy(actionTarget = null, deleteTarget = target)
            }

            BillsEvent.DeleteDismissed -> _uiState.update {
                it.copy(deleteTarget = null, errorMessage = null)
            }

            BillsEvent.DeleteConfirmed -> deleteBill()
            BillsEvent.InfoShown -> _uiState.update { it.copy(infoMessage = null) }
            BillsEvent.ErrorShown -> _uiState.update { it.copy(errorMessage = null) }
        }
    }

    /**
     * 删除账单前只做一次仓库调用，列表与统计由账单 Flow 自动重发。
     *
     * 统计卡片不会自己刷新，是因为 [reloadStats] 挂在 Flow 的 collect 里——删完立刻能看到数字变小。
     */
    private fun deleteBill() {
        val target = _uiState.value.deleteTarget ?: return
        viewModelScope.launch {
            try {
                repository.delete(target.id)
                _uiState.update {
                    it.copy(deleteTarget = null, infoMessage = "已删除「${target.category.ifBlank { "未归类" }}」账单")
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                _uiState.update {
                    it.copy(deleteTarget = null, errorMessage = error.message ?: "删除账单失败")
                }
            }
        }
    }

    private fun bindMonth(anchor: Long) {
        monthJob?.cancel()
        monthBills = emptyList()
        monthTrend = emptyList()
        _uiState.update {
            it.copy(
                monthAnchor = anchor,
                selectedDay = null,
                bills = emptyList(),
                dayHasExpense = emptySet(),
                monthSummary = null,
                isLoading = true,
            )
        }

        val range = monthRange(anchor)
        monthJob = viewModelScope.launch {
            // 账单列表与统计共用同一个数据源：列表每次变化（新增/编辑/删除/改名）都重算一遍汇总。
            // 统计接口是 `suspend` 聚合查询而不是 Flow，只在切换月份时算一次的结果会停在旧值。
            repository.billsBetween(range).collect { bills ->
                monthBills = bills
                reloadStats(range)
                rebuild()
            }
        }
    }

    /** 重算月汇总与日历标记；失败只影响统计卡片，不推翻已经拿到的列表。 */
    private suspend fun reloadStats(range: Range) {
        try {
            val summary = repository.summary(range)
            val trend = repository.trend(range, Granularity.DAY)
            monthTrend = trend
            _uiState.update {
                it.copy(
                    monthSummary = summary,
                    dayHasExpense = trend
                        .filter { point -> point.expense > 0.0 }
                        .map { point -> point.periodStart }
                        .toSet(),
                    isLoading = false,
                    errorMessage = null,
                )
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            _uiState.update {
                it.copy(
                    isLoading = false,
                    errorMessage = error.message ?: "加载账单失败",
                )
            }
        }
    }

    private fun rebuild() {
        val state = _uiState.value
        val bills = when {
            state.viewMode == BillsViewMode.LIST -> monthBills
            state.selectedDay == null -> emptyList()
            else -> {
                val range = dayRange(state.selectedDay)
                monthBills.filter { it.time in range.start until range.end }
            }
        }
        _uiState.update {
            it.copy(
                bills = bills,
                dayHasExpense = monthTrend
                    .filter { point -> point.expense > 0.0 }
                    .map { point -> point.periodStart }
                    .toSet(),
            )
        }
    }

    companion object {
        fun factory(repository: LedgerRepository): ViewModelProvider.Factory = viewModelFactory {
            initializer { BillsViewModel(repository) }
        }
    }
}
