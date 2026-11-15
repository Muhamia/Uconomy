package com.uconomy.ui.unrecognized

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.uconomy.data.model.NotificationEvent
import com.uconomy.data.repository.LedgerRepository
import com.uconomy.ui.common.appSourceLabel
import com.uconomy.ui.common.formatDateTime
import com.uconomy.ui.common.showTransientMessage

@Composable
fun UnrecognizedRoute(
    repository: LedgerRepository,
    onBack: () -> Unit,
    onManualEntry: (NotificationEvent) -> Unit,
) {
    val viewModel: UnrecognizedViewModel =
        viewModel(factory = UnrecognizedViewModel.factory(repository))
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    UnrecognizedScreen(
        state = state,
        onEvent = viewModel::onEvent,
        onBack = onBack,
        onManualEntry = onManualEntry,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UnrecognizedScreen(
    state: UnrecognizedUiState,
    onEvent: (UnrecognizedEvent) -> Unit,
    onBack: () -> Unit,
    onManualEntry: (NotificationEvent) -> Unit,
) {
    val snackbarHostState = remember { SnackbarHostState() }
    // 忽略之后事件在列表里就看不到了，所以点按钮先确认一次；
    // 用本地状态而不是 UiState，是因为它只在本次会话里有意义。
    var pendingIgnore by remember { mutableStateOf<NotificationEvent?>(null) }

    LaunchedEffect(state.infoMessage) {
        val message = state.infoMessage ?: return@LaunchedEffect
        // 先消费再显示：中途切走时 Snackbar 的协程会被取消，若把清状态放在后面，
        // 消息会留在 UiState 里，回到页面又播一遍。
        onEvent(UnrecognizedEvent.InfoShown)
        snackbarHostState.showTransientMessage(message)
    }
    LaunchedEffect(state.errorMessage) {
        val message = state.errorMessage ?: return@LaunchedEffect
        onEvent(UnrecognizedEvent.ErrorShown)
        snackbarHostState.showTransientMessage(message)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("无法识别") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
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
                .padding(padding)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            contentPadding = PaddingValues(vertical = 12.dp),
        ) {
            item(key = "hint") {
                Text(
                    text = "以下通知来自微信/支付宝，但里面没有能确定的金额，所以没有自动记账。补录后会出现在账单里；不是真实花销的可以忽略。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            items(items = state.events, key = { it.id }) { event ->
                EventCard(
                    event = event,
                    onManualEntry = { onManualEntry(event) },
                    onIgnore = { pendingIgnore = event },
                )
            }
            if (state.events.isEmpty()) {
                item(key = "empty") {
                    Text(
                        text = "没有无法识别的通知",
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

    val ignoring = pendingIgnore
    if (ignoring != null) {
        AlertDialog(
            onDismissRequest = { pendingIgnore = null },
            title = { Text("忽略这条通知？") },
            text = { Text("忽略后不再提示，也不会生成账单。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingIgnore = null
                        onEvent(UnrecognizedEvent.IgnoreRequested(ignoring.id))
                    },
                ) {
                    Text("忽略")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingIgnore = null }) { Text("取消") }
            },
        )
    }
}

@Composable
private fun EventCard(
    event: NotificationEvent,
    onManualEntry: () -> Unit,
    onIgnore: () -> Unit,
) {
    OutlinedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = appSourceLabel(event.appSource) ?: "通知",
                    style = MaterialTheme.typography.labelLarge,
                )
                Spacer(Modifier.weight(1f))
                Text(
                    text = formatDateTime(event.postedTime),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (event.title.isNotBlank()) {
                Text(
                    text = event.title,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                text = event.text,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 4,
                overflow = TextOverflow.Ellipsis,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                TextButton(onClick = onIgnore) { Text("忽略") }
                TextButton(onClick = onManualEntry) { Text("补录") }
            }
        }
    }
}
