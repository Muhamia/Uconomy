package com.uconomy.ui.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.uconomy.data.model.Bill
import com.uconomy.data.model.Point
import com.uconomy.data.model.Summary
import com.uconomy.data.repository.LedgerRepository
import com.uconomy.ui.common.dayRange
import com.uconomy.ui.common.monthRange
import com.uconomy.ui.common.recentDaysRange
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** 首页账单列表的收支筛选。 */
enum class BillFilter { ALL, INCOME, EXPENSE }

/** 首页账单列表排序：按时间倒序或按金额倒序。 */
enum class BillSort { TIME, AMOUNT }

data class HomeUiState(
    val today: Summary? = null,
    val month: Summary? = null,
    val categoryAmount: Map<String, Double> = emptyMap(),
    val trend: List<Point> = emptyList(),
    val bills: List<Bill> = emptyList(),
    val filter: BillFilter = BillFilter.ALL,
    val sort: BillSort = BillSort.TIME,
    val categoryEmoji: Map<String, String> = emptyMap(),
    /** 点击某条账单后弹出的操作菜单目标；null 表示菜单未打开。 */
    val actionTarget: Bill? = null,
    /** 等待二次确认删除的账单；null 表示确认框未打开。 */
    val deleteTarget: Bill? = null,
    val infoMessage: String? = null,
    val isLoading: Boolean = true,
    val errorMessage: String? = null,
)

sealed interface HomeEvent {
    data object AddClicked : HomeEvent
    data class FilterChanged(val filter: BillFilter) : HomeEvent
    data class SortChanged(val sort: BillSort) : HomeEvent
    data class BillClicked(val bill: Bill) : HomeEvent
    data object ActionDismissed : HomeEvent
    data object EditClicked : HomeEvent
    data object DeleteClicked : HomeEvent
    data object DeleteDismissed : HomeEvent
    data object DeleteConfirmed : HomeEvent
    data object InfoShown : HomeEvent
    data object ErrorShown : HomeEvent
}

sealed interface HomeEffect {
    data object NavigateToAddBill : HomeEffect
    data class NavigateToEditBill(val billId: Long) : HomeEffect
}

/**
 * 首页：今日/本月汇总、分类饼图、近 7 天折线图、本月账单列表。
 *
 * 所有数据都来自 `LedgerRepository` 的 Flow，新增账单后列表与图表自动刷新。
 */
class HomeViewModel(private val repository: LedgerRepository) : ViewModel() {

    private val _uiState = MutableStateFlow(HomeUiState())
    val uiState: StateFlow<HomeUiState> = _uiState.asStateFlow()

    private val _effects = Channel<HomeEffect>(Channel.BUFFERED)
    val effects = _effects.receiveAsFlow()

    private val monthAnchor = System.currentTimeMillis()
    private var monthBills: List<Bill> = emptyList()

    init {
        viewModelScope.launch {
            repository.billsBetween(monthRange(monthAnchor)).collect { bills ->
                monthBills = bills
                refresh(bills)
            }
        }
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

    fun onEvent(event: HomeEvent) {
        when (event) {
            HomeEvent.AddClicked -> _effects.trySend(HomeEffect.NavigateToAddBill)
            HomeEvent.ErrorShown -> _uiState.update { it.copy(errorMessage = null) }
            is HomeEvent.FilterChanged -> _uiState.update { state ->
                state.copy(
                    filter = event.filter,
                    bills = displayed(monthBills, event.filter, state.sort),
                )
            }

            is HomeEvent.SortChanged -> _uiState.update { state ->
                state.copy(
                    sort = event.sort,
                    bills = displayed(monthBills, state.filter, event.sort),
                )
            }

            is HomeEvent.BillClicked -> _uiState.update { it.copy(actionTarget = event.bill) }
            HomeEvent.ActionDismissed -> _uiState.update { it.copy(actionTarget = null) }
            HomeEvent.EditClicked -> {
                val bill = _uiState.value.actionTarget ?: return
                _uiState.update { it.copy(actionTarget = null) }
                _effects.trySend(HomeEffect.NavigateToEditBill(bill.id))
            }

            HomeEvent.DeleteClicked -> _uiState.update {
                it.copy(actionTarget = null, deleteTarget = it.actionTarget)
            }

            HomeEvent.DeleteDismissed -> _uiState.update {
                it.copy(deleteTarget = null, errorMessage = null)
            }

            HomeEvent.DeleteConfirmed -> deleteBill()
            HomeEvent.InfoShown -> _uiState.update { it.copy(infoMessage = null) }
        }
    }

    /**
     * 删除后不需要手动重算统计：账单 Flow 会再发一次，[refresh] 顺带把今日/本月/饼图/折线图一起更新。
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

    private suspend fun refresh(bills: List<Bill>) {
        try {
            coroutineScope {
                val todayDeferred = async { repository.summary(dayRange(System.currentTimeMillis())) }
                val monthDeferred = async { repository.summary(monthRange(monthAnchor)) }
                val categoryDeferred = async { repository.categoryAmount(monthRange(monthAnchor)) }
                val trendDeferred = async {
                    repository.trend(recentDaysRange(7), com.uconomy.data.model.Granularity.DAY)
                }

                val today = todayDeferred.await()
                val month = monthDeferred.await()
                val categoryAmount = categoryDeferred.await()
                val trend = trendDeferred.await()

                _uiState.update { state ->
                    state.copy(
                        today = today,
                        month = month,
                        categoryAmount = categoryAmount,
                        trend = trend,
                        bills = displayed(bills, state.filter, state.sort),
                        isLoading = false,
                        errorMessage = null,
                    )
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            _uiState.update {
                it.copy(
                    isLoading = false,
                    errorMessage = error.message ?: "加载首页数据失败",
                )
            }
        }
    }

    private fun displayed(
        bills: List<Bill>,
        filter: BillFilter,
        sort: BillSort,
    ): List<Bill> {
        val filtered = when (filter) {
            BillFilter.ALL -> bills
            BillFilter.INCOME -> bills.filter { it.isIncome }
            BillFilter.EXPENSE -> bills.filterNot { it.isIncome }
        }
        return when (sort) {
            BillSort.TIME -> filtered
            BillSort.AMOUNT -> filtered.sortedByDescending { it.amount }
        }.take(20)
    }

    companion object {
        fun factory(repository: LedgerRepository): ViewModelProvider.Factory = viewModelFactory {
            initializer { HomeViewModel(repository) }
        }
    }
}
