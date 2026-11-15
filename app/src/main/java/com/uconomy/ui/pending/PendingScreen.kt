package com.uconomy.ui.pending

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material3.AlertDialog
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.uconomy.data.model.Bill
import com.uconomy.data.repository.LedgerRepository
import com.uconomy.ui.common.BillRow
import com.uconomy.ui.common.showTransientMessage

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
    // 待删除的条目：误读取的通知只能整条丢弃且不可恢复，所以和编辑页一样先弹二次确认。
    // 用本地状态而不是 UiState，是因为它只在本次会话里有效（参照「无法识别」页的忽略确认）。
    var pendingDelete by remember { mutableStateOf<Bill?>(null) }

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
        // 先消费再显示：Snackbar 的计时挂在协程上，中途切走会连同"清状态"那一步一起被取消，
        // 于是消息留在 UiState 里，回到页面又播一遍。先清状态就切断了这条路。
        onEvent(PendingEvent.InfoShown)
        snackbarHostState.showTransientMessage(message)
    }
    LaunchedEffect(state.errorMessage) {
        val message = state.errorMessage ?: return@LaunchedEffect
        onEvent(PendingEvent.ErrorShown)
        snackbarHostState.showTransientMessage(message)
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
                        // 两个按钮并排会挤占文字列，所以收窄横向内边距；「删除」用错误色，
                        // 与「去分类」形成明确的主次关系（误读取时才用）。
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Spacer(Modifier.width(4.dp))
                            TextButton(
                                onClick = { pendingDelete = bill },
                                contentPadding = compactButtonPadding,
                            ) {
                                Text("删除", color = MaterialTheme.colorScheme.error)
                            }
                            TextButton(
                                onClick = { onNavigateToClassify(bill.id) },
                                contentPadding = compactButtonPadding,
                            ) {
                                Text("去分类")
                            }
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

    val deleting = pendingDelete
    if (deleting != null) {
        // 复用编辑页的删除确认样式：错误色确认按钮 + 「不可恢复」说明。
        // 待归类条目还没进统计，所以只需说明它不会出现在账单里。
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("删除这条待归类记录？") },
            text = { Text("删除后不可恢复，这笔记录不会再出现在待归类与账单里。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingDelete = null
                        onEvent(PendingEvent.DeleteRequested(deleting.id))
                    },
                ) {
                    Text("删除", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) { Text("取消") }
            },
        )
    }
}

/** 列表行内两个文字按钮的紧凑内边距：默认 24dp 会让右侧操作区挤掉备注与分类名。 */
private val compactButtonPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
