package com.uconomy.ui.pending

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.uconomy.data.repository.LedgerRepository
import com.uconomy.ui.common.BillRow

/**
 * @param classifiedBillId / [classifiedCategory] 由导航层负责的状态提升：
 * 分类页完成后出栈，把结果写回这里，由本页负责弹带「撤销」的 Snackbar。
 * 没有走 SavedStateHandle 的原因是结果只需要活到 Snackbar 显示完，出栈即消费。
 */
@Composable
fun PendingRoute(
    repository: LedgerRepository,
    onMenuClick: () -> Unit,
    onNavigateToClassify: (billId: Long) -> Unit,
    onNavigateToUnrecognized: () -> Unit,
    classifiedBillId: Long?,
    classifiedCategory: String?,
    onClassifiedConsumed: () -> Unit,
) {
    val viewModel: PendingViewModel = viewModel(factory = PendingViewModel.factory(repository))
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    LaunchedEffect(classifiedBillId, classifiedCategory) {
        if (classifiedBillId != null && classifiedCategory != null) {
            viewModel.onEvent(PendingEvent.Classified(classifiedBillId, classifiedCategory))
            onClassifiedConsumed()
        }
    }

    PendingScreen(
        state = state,
        onEvent = viewModel::onEvent,
        onMenuClick = onMenuClick,
        onNavigateToClassify = onNavigateToClassify,
        onNavigateToUnrecognized = onNavigateToUnrecognized,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PendingScreen(
    state: PendingUiState,
    onEvent: (PendingEvent) -> Unit,
    onMenuClick: () -> Unit,
    onNavigateToClassify: (billId: Long) -> Unit,
    onNavigateToUnrecognized: () -> Unit,
) {
    val snackbarHostState = remember { SnackbarHostState() }

    // 归类成功后提供撤销：分类是批量操作里最容易被误点的一步，
    // 且重做一次要重新进页面选分类，成本高于一个 Snackbar 按钮。
    LaunchedEffect(state.justClassified) {
        val justClassified = state.justClassified ?: return@LaunchedEffect
        onEvent(PendingEvent.ClassifiedShown)
        val result = snackbarHostState.showSnackbar(
            message = "已归类到「${justClassified.categoryName}」",
            actionLabel = "撤销",
            duration = SnackbarDuration.Long,
        )
        if (result == SnackbarResult.ActionPerformed) {
            onEvent(PendingEvent.UndoRequested(justClassified.billId))
        }
    }
    LaunchedEffect(state.infoMessage) {
        val message = state.infoMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(message)
        onEvent(PendingEvent.InfoShown)
    }
    LaunchedEffect(state.errorMessage) {
        val message = state.errorMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(message)
        onEvent(PendingEvent.ErrorShown)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("待归类") },
                navigationIcon = {
                    IconButton(onClick = onMenuClick) {
                        Icon(Icons.Default.Menu, contentDescription = "打开导航菜单")
                    }
                },
                actions = {
                    // 无法识别的条目不会出现在上面的列表里（它们没有金额，无法成为账单），
                    // 所以入口放在顶栏，保证“有交易但没记上”的情况用户能找到。
                    TextButton(onClick = onNavigateToUnrecognized) { Text("无法识别") }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { padding ->
        if (state.isLoading) {
            CircularProgressIndicator(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .padding(top = 48.dp),
            )
            return@Scaffold
        }

        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            items(items = state.bills, key = { it.id }) { bill ->
                BillRow(
                    bill = bill,
                    emoji = null,
                    onClick = { onNavigateToClassify(bill.id) },
                    trailing = {
                        Spacer(Modifier.width(4.dp))
                        TextButton(onClick = { onNavigateToClassify(bill.id) }) {
                            Text("去分类")
                        }
                    },
                )
            }
            if (state.bills.isEmpty()) {
                item(key = "empty") {
                    Text(
                        text = "暂无待归类账单\n微信/支付宝支付后会自动出现在这里",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 48.dp),
                    )
                }
            }
        }
    }
}
