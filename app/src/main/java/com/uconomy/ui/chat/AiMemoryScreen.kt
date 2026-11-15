package com.uconomy.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.uconomy.data.ai.MemoryStore
import com.uconomy.ui.common.showTransientMessage

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AiMemoryRoute(
    memory: MemoryStore,
    onBack: () -> Unit,
) {
    val viewModel: AiMemoryViewModel = viewModel(factory = AiMemoryViewModel.factory(memory))
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    var showClearConfirm by remember { mutableStateOf(false) }

    LaunchedEffect(state.message) {
        val message = state.message ?: return@LaunchedEffect
        viewModel.onEvent(AiMemoryEvent.ErrorShown)
        snackbarHostState.showTransientMessage(message)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("AI 记忆") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        contentWindowInsets = WindowInsets.safeDrawing,
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "这里保存 AI 记下的长期信息：预算目标、房租、偏好、家庭情况。" +
                    "消费习惯不写在这里——它由系统从账单实时计算，避免两份数据打架。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            OutlinedTextField(
                value = state.text,
                onValueChange = { viewModel.onEvent(AiMemoryEvent.TextChanged(it)) },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("记忆内容（markdown）") },
                minLines = 10,
                isError = !state.withinLimit,
            )

            Text(
                text = "${state.byteCount} / ${MemoryStore.MAX_BYTES} 字节" +
                    if (state.withinLimit) "" else "（超出上限，请精简后再保存）",
                style = MaterialTheme.typography.bodySmall,
                color = if (state.withinLimit) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    MaterialTheme.colorScheme.error
                },
            )

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { viewModel.onEvent(AiMemoryEvent.Save) },
                    enabled = state.canSave,
                    modifier = Modifier.weight(1f),
                ) { Text("保存") }

                OutlinedButton(
                    onClick = { viewModel.onEvent(AiMemoryEvent.Undo) },
                    enabled = state.canUndo,
                    modifier = Modifier.weight(1f),
                ) { Text("撤销上次保存") }
            }

            OutlinedButton(
                onClick = { showClearConfirm = true },
                modifier = Modifier.fillMaxWidth(),
            ) { Text("清空记忆") }

            Text(
                text = "提示：AI 在对话中调用 write_memory 会直接改这份内容，每次覆盖都可在上面撤销一次。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }

    if (showClearConfirm) {
        AlertDialog(
            onDismissRequest = { showClearConfirm = false },
            title = { Text("清空 AI 记忆？") },
            text = { Text("清空后 AI 将不再知道你的预算、房租等信息，历史对话不受影响。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.onEvent(AiMemoryEvent.Clear)
                        showClearConfirm = false
                    },
                ) { Text("清空") }
            },
            dismissButton = {
                TextButton(onClick = { showClearConfirm = false }) { Text("取消") }
            },
        )
    }
}
