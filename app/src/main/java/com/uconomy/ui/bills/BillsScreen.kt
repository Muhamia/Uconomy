package com.uconomy.ui.bills

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.uconomy.data.model.Summary
import com.uconomy.data.repository.LedgerRepository
import com.uconomy.ui.common.BillRow
import com.uconomy.ui.common.BillSearchBar
import com.uconomy.ui.common.showTransientMessage
import com.uconomy.ui.common.DaySectionHeader
import com.uconomy.ui.common.formatAmount
import com.uconomy.ui.common.formatMonthTitle
import com.uconomy.ui.common.startOfDay
import com.uconomy.ui.common.toLocalDate
import java.time.LocalDate
import java.time.YearMonth

@Composable
fun BillsRoute(
    repository: LedgerRepository,
    onMenuClick: () -> Unit,
    onNavigateToAddBill: (time: Long) -> Unit,
    onNavigateToEditBill: (billId: Long) -> Unit,
    // 首页搜索入口跳转过来时置为 true：进入页面即聚焦搜索框并弹出键盘。
    focusSearch: Boolean = false,
    // 从首页跳过来时提供返回首页的入口；null 表示本页是当前栈的唯一落点，只显示抽屉按钮。
    onBack: (() -> Unit)? = null,
) {
    val viewModel: BillsViewModel = viewModel(factory = BillsViewModel.factory(repository))
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    LaunchedEffect(viewModel) {
        viewModel.effects.collect { effect ->
            when (effect) {
                is BillsEffect.NavigateToAddBill -> onNavigateToAddBill(effect.initialTime)
                is BillsEffect.NavigateToEditBill -> onNavigateToEditBill(effect.billId)
            }
        }
    }

    BillsScreen(
        state = state,
        onEvent = viewModel::onEvent,
        onMenuClick = onMenuClick,
        focusSearch = focusSearch,
        onBack = onBack,
    )
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun BillsScreen(
    state: BillsUiState,
    onEvent: (BillsEvent) -> Unit,
    onMenuClick: () -> Unit,
    focusSearch: Boolean = false,
    onBack: (() -> Unit)? = null,
) {
    val snackbarHostState = remember { SnackbarHostState() }
    LaunchedEffect(state.errorMessage) {
        val message = state.errorMessage ?: return@LaunchedEffect
        onEvent(BillsEvent.ErrorShown)
        snackbarHostState.showTransientMessage(message)
    }

    val focusManager = LocalFocusManager.current
    val searchFocusRequester = remember { FocusRequester() }
    // 只消费一次：从编辑页返回时页面会重新组合，不能再次抢焦点。
    var searchFocusHandled by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(focusSearch) {
        if (!focusSearch || searchFocusHandled) return@LaunchedEffect
        searchFocusHandled = true
        // 等首帧布局完成后再请求焦点，否则 FocusRequester 还没绑定到输入框。
        withFrameNanos { }
        searchFocusRequester.requestFocus()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("账单") },
                navigationIcon = {
                    // 从首页搜索入口进来时，左侧换成「返回首页」：
                    // 键盘弹出后系统返回键第一次只收键盘，没有这个按钮用户会以为被困在账单页。
                    if (focusSearch && onBack != null) {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回首页")
                        }
                    } else {
                        IconButton(onClick = onMenuClick) {
                            Icon(Icons.Default.Menu, contentDescription = "打开导航菜单")
                        }
                    }
                },
                actions = {
                    // 搜索时列表是平铺结果，日历视图没有意义，切换按钮一并收起。
                    if (!state.isSearching) {
                        TextButton(onClick = { onEvent(BillsEvent.ToggleViewMode) }) {
                            Text(if (state.viewMode == BillsViewMode.LIST) "日历" else "列表")
                        }
                    }
                    // 记账入口固定在顶栏右侧，和左侧抽屉按钮对称：
                    // 悬浮 FAB 会压住列表最后一条账单，长列表下尤其明显。
                    IconButton(onClick = { onEvent(BillsEvent.AddClicked) }) {
                        Icon(Icons.Default.Add, contentDescription = "记一笔")
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                // 点击空白（汇总行、列表间隙、日历之外）收起键盘。
                // 搜索框、账单行、日历格子会先消费点击，因此不会误清焦点。
                .pointerInput(Unit) {
                    detectTapGestures(onTap = { focusManager.clearFocus() })
                },
        ) {
            // 搜索时月份与日历都不参与筛选，标题行收起，避免出现「切换月份却看不到变化」。
            if (!state.isSearching) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { onEvent(BillsEvent.PreviousMonth) }) {
                        Text("‹", style = MaterialTheme.typography.titleLarge)
                    }
                    Text(
                        text = formatMonthTitle(state.monthAnchor),
                        style = MaterialTheme.typography.titleMedium,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = { onEvent(BillsEvent.NextMonth) }) {
                        Text("›", style = MaterialTheme.typography.titleLarge)
                    }
                }
            }

            // 汇总行跟随列表口径：搜索时是结果合计，否则是当月合计。
            MonthSummaryRow(summary = state.summary)

            BillSearchBar(
                keyword = state.searchKeyword,
                range = state.searchRange,
                onKeywordChange = { onEvent(BillsEvent.SearchKeywordChanged(it)) },
                onRangeChange = { onEvent(BillsEvent.SearchRangeChanged(it)) },
                focusRequester = searchFocusRequester,
            )

            if (state.isSearching) {
                Text(
                    text = "${state.searchRange.label} · 找到 ${state.bills.size} 条",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
                )
            } else if (state.viewMode == BillsViewMode.CALENDAR) {
                MonthCalendar(
                    monthAnchor = state.monthAnchor,
                    selectedDay = state.selectedDay,
                    dayHasExpense = state.dayHasExpense,
                    onDayClick = { onEvent(BillsEvent.DaySelected(it)) },
                )
            }

            if (state.isLoading) {
                CircularProgressIndicator(
                    modifier = Modifier
                        .align(Alignment.CenterHorizontally)
                        .padding(16.dp),
                )
            }

            val groups = remember(state.bills, state.isSearching) {
                if (state.isSearching) {
                    emptyMap()
                } else {
                    state.bills.groupBy { startOfDay(it.time) }
                }
            }

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
            ) {
                if (state.isSearching) {
                    // 搜索结果跨天：平铺展示，副标题带上日期。
                    items(items = state.bills, key = { it.id }) { bill ->
                        BillRow(
                            bill = bill,
                            emoji = state.categoryEmoji[bill.category],
                            showDate = true,
                            onClick = { onEvent(BillsEvent.BillClicked(bill.id)) },
                        )
                    }
                } else if (state.viewMode == BillsViewMode.LIST) {
                    groups.forEach { (day, dayBills) ->
                        stickyHeader(key = "header_$day") {
                            DaySectionHeader(dayMillis = day, bills = dayBills)
                        }
                        items(items = dayBills, key = { it.id }) { bill ->
                            BillRow(
                                bill = bill,
                                emoji = state.categoryEmoji[bill.category],
                                onClick = { onEvent(BillsEvent.BillClicked(bill.id)) },
                            )
                        }
                    }
                } else {
                    items(items = state.bills, key = { it.id }) { bill ->
                        BillRow(
                            bill = bill,
                            emoji = state.categoryEmoji[bill.category],
                            onClick = { onEvent(BillsEvent.BillClicked(bill.id)) },
                        )
                    }
                }

                if (state.bills.isEmpty() && !state.isLoading) {
                    item(key = "empty") {
                        val hint = when {
                            state.isSearching -> "没有匹配的账单"
                            state.viewMode == BillsViewMode.LIST -> "本月还没有记账"
                            state.selectedDay == null -> "点击日期查看当日账单"
                            else -> "这一天没有记账"
                        }
                        Text(
                            text = hint,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 32.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MonthSummaryRow(summary: Summary?) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        SummaryItem(
            label = "支出",
            value = formatAmount(summary?.expense ?: 0.0),
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.weight(1f),
        )
        SummaryItem(
            label = "收入",
            value = formatAmount(summary?.income ?: 0.0),
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.weight(1f),
        )
        SummaryItem(
            label = "结余",
            value = formatAmount(summary?.balance ?: 0.0),
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun SummaryItem(
    label: String,
    value: String,
    color: Color,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.titleSmall,
            color = color,
        )
    }
}

/** 月历：周一为每周第一天，支出 > 0 的日期显示小圆点。 */
@Composable
private fun MonthCalendar(
    monthAnchor: Long,
    selectedDay: Long?,
    dayHasExpense: Set<Long>,
    onDayClick: (Long) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val month = YearMonth.from(toLocalDate(monthAnchor))
    val firstDay = month.atDay(1)
    val offset = firstDay.dayOfWeek.value - 1
    val dayCount = month.lengthOfMonth()
    val rowCount = (offset + dayCount + 6) / 7
    val today = LocalDate.now()

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp),
    ) {
        Row(Modifier.fillMaxWidth()) {
            listOf("一", "二", "三", "四", "五", "六", "日").forEach { weekday ->
                Text(
                    text = weekday,
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.weight(1f),
                )
            }
        }
        repeat(rowCount) { row ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(40.dp),
            ) {
                repeat(7) { column ->
                    val index = row * 7 + column
                    val dayOfMonth = index - offset + 1
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .padding(2.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (dayOfMonth in 1..dayCount) {
                            val date = month.atDay(dayOfMonth)
                            val dayMillis = startOfDay(date)
                            val selected = selectedDay == dayMillis
                            val isToday = date == today
                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(
                                        when {
                                            selected -> scheme.primary
                                            isToday -> scheme.primaryContainer.copy(alpha = 0.5f)
                                            else -> Color.Transparent
                                        },
                                    )
                                    .clickable { onDayClick(dayMillis) },
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center,
                            ) {
                                Text(
                                    text = dayOfMonth.toString(),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (selected) scheme.onPrimary else scheme.onSurface,
                                )
                                Box(
                                    modifier = Modifier
                                        .size(3.dp)
                                        .clip(CircleShape)
                                        .background(
                                            if (dayMillis in dayHasExpense) {
                                                if (selected) scheme.onPrimary else scheme.error
                                            } else {
                                                Color.Transparent
                                            },
                                        ),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
