package com.uconomy.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.uconomy.data.model.Point
import com.uconomy.data.model.Summary
import com.uconomy.data.repository.LedgerRepository
import com.uconomy.ui.common.showTransientMessage
import com.uconomy.ui.common.BillRow
import com.uconomy.ui.common.BillSearchEntry
import com.uconomy.ui.common.CategoryPieChart
import com.uconomy.ui.common.TrendLineChart
import com.uconomy.ui.common.formatAmount

@Composable
fun HomeRoute(
    repository: LedgerRepository,
    onMenuClick: () -> Unit,
    onNavigateToAddBill: () -> Unit,
    onNavigateToEditBill: (billId: Long) -> Unit,
    onNavigateToBillsSearch: () -> Unit,
) {
    val viewModel: HomeViewModel = viewModel(factory = HomeViewModel.factory(repository))
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    LaunchedEffect(viewModel) {
        viewModel.effects.collect { effect ->
            when (effect) {
                HomeEffect.NavigateToAddBill -> onNavigateToAddBill()
                HomeEffect.OpenSearch -> onNavigateToBillsSearch()
                is HomeEffect.NavigateToEditBill -> onNavigateToEditBill(effect.billId)
            }
        }
    }

    HomeScreen(
        state = state,
        onEvent = viewModel::onEvent,
        onMenuClick = onMenuClick,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    state: HomeUiState,
    onEvent: (HomeEvent) -> Unit,
    onMenuClick: () -> Unit,
) {
    val snackbarHostState = remember { SnackbarHostState() }
    // 图表弹窗只是短暂的展示状态，留在 Compose 本地即可，不必进 ViewModel。
    var expandedChart by remember { mutableStateOf<ExpandedChart?>(null) }
    LaunchedEffect(state.errorMessage) {
        val message = state.errorMessage ?: return@LaunchedEffect
        onEvent(HomeEvent.ErrorShown)
        snackbarHostState.showTransientMessage(message)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("首页") },
                navigationIcon = {
                    IconButton(onClick = onMenuClick) {
                        Icon(Icons.Default.Menu, contentDescription = "打开导航菜单")
                    }
                },
                actions = {
                    // 记账入口放顶栏右侧，与左侧菜单对称；悬浮 FAB 会压住列表最后一条账单。
                    IconButton(onClick = { onEvent(HomeEvent.AddClicked) }) {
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
                .padding(horizontal = 12.dp),
        ) {
            if (state.isLoading) {
                CircularProgressIndicator(
                    modifier = Modifier
                        .align(Alignment.CenterHorizontally)
                        .padding(top = 48.dp),
                )
                return@Column
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(0.6f),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SummaryCard(
                    today = state.today,
                    month = state.month,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                )
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    CategoryPieChart(
                        data = state.categoryAmount,
                        trailingText = "本月结余 ${formatAmount(state.month?.balance ?: 0.0)}",
                        onClick = { expandedChart = ExpandedChart.PIE },
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                    )
                    TrendLineChart(
                        points = state.trend,
                        isIncome = false,
                        onClick = { expandedChart = ExpandedChart.TREND },
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                    )
                }
            }

            // 搜索入口只负责跳转：真正的搜索与结果展示都放在账单页，避免两套口径。
            BillSearchEntry(onClick = { onEvent(HomeEvent.SearchClicked) })

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FilterChip(
                    selected = state.filter == BillFilter.ALL,
                    onClick = { onEvent(HomeEvent.FilterChanged(BillFilter.ALL)) },
                    label = { Text("全部") },
                )
                Spacer(Modifier.width(6.dp))
                FilterChip(
                    selected = state.filter == BillFilter.INCOME,
                    onClick = { onEvent(HomeEvent.FilterChanged(BillFilter.INCOME)) },
                    label = { Text("收入") },
                )
                Spacer(Modifier.width(6.dp))
                FilterChip(
                    selected = state.filter == BillFilter.EXPENSE,
                    onClick = { onEvent(HomeEvent.FilterChanged(BillFilter.EXPENSE)) },
                    label = { Text("支出") },
                )
                Spacer(Modifier.weight(1f))
                TextButton(
                    onClick = {
                        onEvent(
                            HomeEvent.SortChanged(
                                if (state.sort == BillSort.TIME) BillSort.AMOUNT else BillSort.TIME,
                            ),
                        )
                    },
                ) {
                    Text(if (state.sort == BillSort.TIME) "按时间" else "按金额")
                }
            }

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(0.4f),
            ) {
                items(items = state.bills, key = { it.id }) { bill ->
                    BillRow(
                        bill = bill,
                        emoji = state.categoryEmoji[bill.category],
                        onClick = { onEvent(HomeEvent.BillClicked(bill.id)) },
                    )
                }
                if (state.bills.isEmpty()) {
                    item(key = "empty") {
                        Text(
                            text = "暂无记录",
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

    when (expandedChart) {
        ExpandedChart.PIE -> PieChartDialog(
            data = state.categoryAmount,
            trailingText = "本月结余 ${formatAmount(state.month?.balance ?: 0.0)}",
            onDismiss = { expandedChart = null },
        )

        ExpandedChart.TREND -> TrendChartDialog(
            points = state.trend,
            onDismiss = { expandedChart = null },
        )

        null -> Unit
    }
}

/** 首页可放大的图表类型。 */
private enum class ExpandedChart { PIE, TREND }

/** 饼图放大弹窗：整卡原样放大，右上角悬浮关闭按钮。 */
@Composable
private fun PieChartDialog(
    data: Map<String, Double>,
    trailingText: String?,
    onDismiss: () -> Unit,
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(16.dp),
            contentAlignment = Alignment.Center,
        ) {
            // 保持“小窗口”观感：宽 90%，高度不超过可用屏高的 70%。
            val chartHeight = minOf(300.dp, maxHeight * 0.7f)
            Box(modifier = Modifier.fillMaxWidth(0.9f)) {
                CategoryPieChart(
                    data = data,
                    trailingText = trailingText,
                    reserveCloseSpace = true,
                    containerColor = MaterialTheme.colorScheme.surface,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(chartHeight),
                )
                ChartCloseButton(
                    onClick = onDismiss,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(4.dp),
                )
            }
        }
    }
}

/** 折线图放大弹窗：空间足够，点位金额用更大字号，并允许切换收入/支出。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TrendChartDialog(
    points: List<Point>,
    onDismiss: () -> Unit,
) {
    var isIncome by rememberSaveable { mutableStateOf(false) }
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(16.dp),
            contentAlignment = Alignment.Center,
        ) {
            // 饼图/折线图都保持“小窗口”观感，整体高度不超过可用屏高的 70%。
            val chartHeight = minOf(240.dp, maxHeight * 0.55f)
            Column(modifier = Modifier.fillMaxWidth(0.9f)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 8.dp),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    FilterChip(
                        selected = !isIncome,
                        onClick = { isIncome = false },
                        label = { Text("支出") },
                    )
                    Spacer(Modifier.width(8.dp))
                    FilterChip(
                        selected = isIncome,
                        onClick = { isIncome = true },
                        label = { Text("收入") },
                    )
                }
                Box(modifier = Modifier.fillMaxWidth()) {
                    TrendLineChart(
                        points = points,
                        isIncome = isIncome,
                        reserveCloseSpace = true,
                        pointLabelFontSize = 11.sp,
                        containerColor = MaterialTheme.colorScheme.surface,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(chartHeight),
                    )
                    ChartCloseButton(
                        onClick = onDismiss,
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(4.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun ChartCloseButton(onClick: () -> Unit, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    IconButton(
        onClick = onClick,
        modifier = modifier
            .size(32.dp)
            .background(scheme.surface.copy(alpha = 0.9f), CircleShape),
    ) {
        Icon(
            imageVector = Icons.Default.Close,
            contentDescription = "关闭",
            tint = scheme.onSurface,
            modifier = Modifier.size(18.dp),
        )
    }
}

/**
 * 左上角汇总卡片：上半部分是今日，下半部分是本月（本月 1 日到月末）。
 *
 * 每个区间都按「支出 / 收入 / 结余」三行展示，每行都是文字在上、数字在下，
 * 不再让标签和数字挤在同一行里占用一整行宽度。
 */
@Composable
private fun SummaryCard(
    today: Summary?,
    month: Summary?,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    Card(
        modifier = modifier,
        colors = CardDefaults.cardColors(containerColor = scheme.primaryContainer),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 12.dp, vertical = 8.dp),
        ) {
            PeriodSummary(
                title = "今日",
                summary = today,
                modifier = Modifier.weight(1f),
            )
            HorizontalDivider(
                modifier = Modifier.padding(vertical = 4.dp),
                color = scheme.onPrimaryContainer.copy(alpha = 0.2f),
            )
            PeriodSummary(
                title = "本月",
                summary = month,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

/** 一个时间区间的汇总：标题 + 支出 / 收入 / 结余 三行。 */
@Composable
private fun PeriodSummary(
    title: String,
    summary: Summary?,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.SpaceEvenly,
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelLarge,
            color = scheme.onPrimaryContainer,
        )
        SummaryValue(label = "支出", value = formatAmount(summary?.expense ?: 0.0))
        SummaryValue(label = "收入", value = formatAmount(summary?.income ?: 0.0))
        SummaryValue(label = "结余", value = formatAmount(summary?.balance ?: 0.0))
    }
}

/** 单行指标：文字在上、数字在下，数字过长时省略而不撑破卡片。 */
@Composable
private fun SummaryValue(label: String, value: String) {
    val scheme = MaterialTheme.colorScheme
    Column {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = scheme.onPrimaryContainer.copy(alpha = 0.8f),
        )
        Text(
            text = value,
            style = MaterialTheme.typography.titleMedium,
            color = scheme.onPrimaryContainer,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
