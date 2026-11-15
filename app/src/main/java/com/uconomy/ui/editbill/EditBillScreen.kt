package com.uconomy.ui.editbill

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.uconomy.data.model.Bill
import com.uconomy.data.repository.LedgerRepository
import com.uconomy.ui.common.showTransientMessage
import com.uconomy.ui.common.CategoryPicker
import com.uconomy.ui.common.MoneyInput
import com.uconomy.ui.common.formatDateTime
import com.uconomy.ui.common.pickDateTime

@Composable
fun EditBillRoute(
    repository: LedgerRepository,
    billId: Long,
    createdCategoryName: String?,
    onCreatedCategoryConsumed: () -> Unit,
    onBack: () -> Unit,
    onNavigateToCategories: (isIncome: Boolean) -> Unit,
) {
    val viewModel: EditBillViewModel = viewModel(
        factory = EditBillViewModel.factory(repository, billId),
    )
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    LaunchedEffect(createdCategoryName) {
        val name = createdCategoryName ?: return@LaunchedEffect
        viewModel.customCategoryCreated(name)
        onCreatedCategoryConsumed()
    }

    LaunchedEffect(viewModel) {
        viewModel.effects.collect { effect ->
            when (effect) {
                EditBillEffect.NavigateBack -> onBack()
                is EditBillEffect.NavigateToCategories -> onNavigateToCategories(effect.isIncome)
            }
        }
    }

    EditBillScreen(
        state = state,
        onEvent = viewModel::onEvent,
        onBack = onBack,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditBillScreen(
    state: EditBillUiState,
    onEvent: (EditBillEvent) -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }
    LaunchedEffect(state.errorMessage) {
        val message = state.errorMessage ?: return@LaunchedEffect
        onEvent(EditBillEvent.ErrorShown)
        snackbarHostState.showTransientMessage(message)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("编辑记账") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        // 键盘弹起时由 safeDrawing 统一把 IME 高度算进内容区的底部内边距，
        // 内容里不要再叠 imePadding，否则键盘高度会被计算两遍。
        contentWindowInsets = WindowInsets.safeDrawing,
    ) { padding ->
        val bill = state.bill

        if (state.isLoading) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator()
            }
            return@Scaffold
        }

        if (bill == null || state.missing) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Text(
                    text = "这条记录已不存在，或尚未归类，无法编辑",
                    style = MaterialTheme.typography.bodyLarge,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(16.dp))
                OutlinedButton(onClick = onBack) { Text("返回") }
            }
            return@Scaffold
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Spacer(Modifier.height(2.dp))

            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                SegmentedButton(
                    selected = !state.isIncome,
                    onClick = { onEvent(EditBillEvent.DirectionChanged(isIncome = false)) },
                    shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
                ) {
                    Text("支出")
                }
                SegmentedButton(
                    selected = state.isIncome,
                    onClick = { onEvent(EditBillEvent.DirectionChanged(isIncome = true)) },
                    shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
                ) {
                    Text("收入")
                }
            }

            Text(
                text = "分类",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            if (state.isLoadingCategories) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator()
                }
            } else {
                CategoryPicker(
                    categories = state.categories,
                    selectedName = state.selectedCategory,
                    onSelect = { onEvent(EditBillEvent.CategorySelected(it)) },
                    onAddCustom = { onEvent(EditBillEvent.AddCustomClicked) },
                    modifier = Modifier.weight(1f),
                )
            }

            MoneyInput(
                value = state.amountText,
                onValueChange = { onEvent(EditBillEvent.AmountChanged(it)) },
                isError = state.amountText.isNotEmpty() && !state.amountValid,
                supportingText = if (state.amountText.isNotEmpty() && !state.amountValid) {
                    "金额必须大于 0"
                } else {
                    null
                },
            )

            OutlinedCard(
                onClick = {
                    pickDateTime(context, state.time) { picked ->
                        onEvent(EditBillEvent.TimeChanged(picked))
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("时间", style = MaterialTheme.typography.bodyLarge)
                    Spacer(Modifier.weight(1f))
                    Text(
                        text = formatDateTime(state.time),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            OutlinedTextField(
                value = state.note,
                onValueChange = { onEvent(EditBillEvent.NoteChanged(it)) },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("备注（可选）") },
                supportingText = { Text("${state.note.length}/${Bill.NOTE_MAX_LENGTH}") },
                singleLine = true,
            )

            // 左下角删除、右下角确定：删除是不可恢复操作，放在最容易误触的角落，
            // 所以用次要按钮样式 + 二次确认对话框，避免和「确定」抢视觉重心。
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                OutlinedButton(
                    onClick = { onEvent(EditBillEvent.DeleteClicked) },
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp),
                    enabled = state.canDelete,
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = MaterialTheme.colorScheme.error,
                    ),
                ) {
                    Text(if (state.isDeleting) "删除中…" else "删除")
                }
                Button(
                    onClick = { onEvent(EditBillEvent.SaveClicked) },
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp),
                    enabled = state.canSave,
                ) {
                    Text(if (state.isSaving) "保存中…" else "确定")
                }
            }
            Spacer(Modifier.height(8.dp))
        }

        if (state.showDeleteDialog) {
            AlertDialog(
                onDismissRequest = { onEvent(EditBillEvent.DeleteDismissed) },
                title = { Text("删除这笔记录？") },
                text = { Text("删除后不可恢复。") },
                confirmButton = {
                    TextButton(onClick = { onEvent(EditBillEvent.DeleteConfirmed) }) {
                        Text("删除", color = MaterialTheme.colorScheme.error)
                    }
                },
                dismissButton = {
                    TextButton(onClick = { onEvent(EditBillEvent.DeleteDismissed) }) {
                        Text("取消")
                    }
                },
            )
        }
    }
}
