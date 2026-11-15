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
import com.uconomy.ui.common.TransientMessage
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
    val isLoading: Boolean = true,
    val errorMessage: TransientMessage? = null,
)

sealed interface HomeEvent {
    data object AddClicked : HomeEvent
    /** 点击搜索入口：跳到账单页并直接聚焦搜索框，搜索逻辑只在账单页维护一份。 */
    data object SearchClicked : HomeEvent
    data class FilterChanged(val filter: BillFilter) : HomeEvent
    data class SortChanged(val sort: BillSort) : HomeEvent
    /** 点击账单条目：直接进入该条目的编辑页，不再弹「修改 / 删除」菜单。 */
    data class BillClicked(val billId: Long) : HomeEvent
    data object ErrorShown : HomeEvent
}

sealed interface HomeEffect {
    data object NavigateToAddBill : HomeEffect
    data object OpenSearch : HomeEffect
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
            HomeEvent.SearchClicked -> _effects.trySend(HomeEffect.OpenSearch)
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

            is HomeEvent.BillClicked -> _effects.trySend(HomeEffect.NavigateToEditBill(event.billId))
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
                    errorMessage = TransientMessage(error.message ?: "加载首页数据失败"),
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
