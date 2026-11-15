package com.uconomy.ui.bills

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.uconomy.data.model.Bill
import com.uconomy.data.model.Granularity
import com.uconomy.data.model.Money
import com.uconomy.data.model.Point
import com.uconomy.data.model.Range
import com.uconomy.data.model.Summary
import com.uconomy.data.repository.LedgerRepository
import com.uconomy.ui.common.BillSearchRange
import com.uconomy.ui.common.TransientMessage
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
    val isLoading: Boolean = true,
    val errorMessage: TransientMessage? = null,
    val searchKeyword: String = "",
    val searchRange: BillSearchRange = BillSearchRange.MONTH,
    val searchResults: List<Bill> = emptyList(),
    val searchSummary: Summary? = null,
) {
    /** 关键字非空即进入搜索态：列表只显示搜索结果，月份与日历不再参与筛选。 */
    val isSearching: Boolean get() = searchKeyword.isNotBlank()

    /** 汇总行与列表保持同一口径：搜索时展示结果合计，否则展示当月合计。 */
    val summary: Summary? get() = if (isSearching) searchSummary else monthSummary
}

sealed interface BillsEvent {
    data object ToggleViewMode : BillsEvent
    data object PreviousMonth : BillsEvent
    data object NextMonth : BillsEvent
    data class DaySelected(val dayStartMillis: Long) : BillsEvent
    data object AddClicked : BillsEvent
    /** 点击账单条目：直接进入该条目的编辑页，不再弹「修改 / 删除」菜单。 */
    data class BillClicked(val billId: Long) : BillsEvent
    data class SearchKeywordChanged(val keyword: String) : BillsEvent
    data class SearchRangeChanged(val range: BillSearchRange) : BillsEvent
    data object ErrorShown : BillsEvent
}

sealed interface BillsEffect {
    /**
     * 进入新增记账页。
     *
     * [initialTime] 是新增页的默认时间：日历视图选中某天时为该天 00:00，
     * 其余情况为 0（由新增页回落到当前时间）。
     */
    data class NavigateToAddBill(val initialTime: Long = 0L) : BillsEffect
    data class NavigateToEditBill(val billId: Long) : BillsEffect
}

/**
 * 账单页：按月浏览，列表视图按天分组，日历视图按日期筛选。
 *
 * 搜索是同一页面的另一种列表来源：
 * - 关键字非空时列表只显示 [LedgerRepository.searchBills] 的结果（平铺、跨天），
 *   月份切换与日历选日不再生效；
 * - 关键字清空后立即回到原来的按月浏览状态（[monthBills] 一直由月份 Flow 维护）。
 */
class BillsViewModel(private val repository: LedgerRepository) : ViewModel() {

    private val _uiState = MutableStateFlow(BillsUiState())
    val uiState: StateFlow<BillsUiState> = _uiState.asStateFlow()

    private val _effects = Channel<BillsEffect>(Channel.BUFFERED)
    val effects = _effects.receiveAsFlow()

    private var monthJob: Job? = null
    private var searchJob: Job? = null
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

            BillsEvent.PreviousMonth -> {
                if (_uiState.value.isSearching) return
                bindMonth(shiftMonth(_uiState.value.monthAnchor, -1))
            }

            BillsEvent.NextMonth -> {
                if (_uiState.value.isSearching) return
                bindMonth(shiftMonth(_uiState.value.monthAnchor, 1))
            }

            is BillsEvent.DaySelected -> {
                if (_uiState.value.isSearching) return
                _uiState.update {
                    it.copy(selectedDay = if (it.selectedDay == event.dayStartMillis) null else event.dayStartMillis)
                }
                rebuild()
            }

            BillsEvent.AddClicked -> {
                val state = _uiState.value
                // 日历视图选中某天时，默认时间取该天的 00:00——用户是在「看这一天」，补记的也就是这一天。
                // 列表视图与搜索态没有可用的选中日期，传 0 让新增页回落到当前时间。
                val initialTime = if (state.isSearching) 0L else state.selectedDay ?: 0L
                _effects.trySend(BillsEffect.NavigateToAddBill(initialTime))
            }
            is BillsEvent.BillClicked ->
                _effects.trySend(BillsEffect.NavigateToEditBill(event.billId))

            is BillsEvent.SearchKeywordChanged -> {
                _uiState.update { it.copy(searchKeyword = event.keyword) }
                bindSearch(event.keyword, _uiState.value.searchRange)
            }

            is BillsEvent.SearchRangeChanged -> {
                _uiState.update { it.copy(searchRange = event.range) }
                bindSearch(_uiState.value.searchKeyword, event.range)
            }

            BillsEvent.ErrorShown -> _uiState.update { it.copy(errorMessage = null) }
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
                    errorMessage = TransientMessage(error.message ?: "加载账单失败"),
                )
            }
        }
    }

    /**
     * 订阅搜索结果；[keyword] 空白时取消订阅并回到按月列表。
     *
     * 关键字每变一次都重建 Flow（Room 会重新查询该区间），区间由 [BillSearchRange] 决定：
     * 本周 / 本月 / 本年，都是当前自然周期。
     */
    private fun bindSearch(keyword: String, range: BillSearchRange) {
        searchJob?.cancel()
        if (keyword.isBlank()) {
            _uiState.update {
                it.copy(
                    searchResults = emptyList(),
                    searchSummary = null,
                    isLoading = false,
                )
            }
            rebuild()
            return
        }

        _uiState.update { it.copy(isLoading = true) }
        searchJob = viewModelScope.launch {
            try {
                repository.searchBills(range.range(), keyword).collect { results ->
                    _uiState.update {
                        it.copy(
                            searchResults = results,
                            searchSummary = summarize(results),
                            isLoading = false,
                            errorMessage = null,
                        )
                    }
                    rebuild()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        errorMessage = TransientMessage(error.message ?: "搜索账单失败"),
                    )
                }
            }
        }
    }

    /** 搜索结果的收/支合计，口径与 `LedgerRepository.summary` 一致（四舍五入到分）。 */
    private fun summarize(bills: List<Bill>): Summary {
        var income = 0.0
        var expense = 0.0
        bills.forEach { bill ->
            if (bill.isIncome) income += bill.amount else expense += bill.amount
        }
        return Summary(Money.roundToCents(income), Money.roundToCents(expense))
    }

    private fun rebuild() {
        val state = _uiState.value
        val bills = when {
            // 搜索优先：结果本身已按范围过滤，不再叠加月份与日历筛选。
            state.isSearching -> state.searchResults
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
