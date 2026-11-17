package com.uconomy.ui.classify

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
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.uconomy.data.model.Bill
import com.uconomy.data.repository.LedgerRepository
import com.uconomy.ui.common.showTransientMessage
import com.uconomy.ui.common.CategoryPicker
import com.uconomy.ui.common.MoneyInput
import com.uconomy.ui.common.appSourceLabel
import com.uconomy.ui.common.formatDateTime
import com.uconomy.ui.common.formatSignedAmount

@Composable
fun ClassifyRoute(
    repository: LedgerRepository,
    billId: Long,
    onBack: () -> Unit,
    onClassified: (billId: Long, categoryName: String) -> Unit,
    onNavigateToCategories: (isIncome: Boolean) -> Unit,
) {
    val viewModel: ClassifyViewModel =
        viewModel(factory = ClassifyViewModel.factory(repository, billId))
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    LaunchedEffect(viewModel) {
        viewModel.effects.collect { effect ->
            when (effect) {
                is ClassifyEffect.Classified -> onClassified(effect.billId, effect.categoryName)
            }
        }
    }

    ClassifyScreen(
        state = state,
        onEvent = viewModel::onEvent,
        onBack = onBack,
        onNavigateToCategories = onNavigateToCategories,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ClassifyScreen(
    state: ClassifyUiState,
    onEvent: (ClassifyEvent) -> Unit,
    onBack: () -> Unit,
    onNavigateToCategories: (isIncome: Boolean) -> Unit,
) {
    val snackbarHostState = remember { SnackbarHostState() }
    LaunchedEffect(state.errorMessage) {
        val message = state.errorMessage ?: return@LaunchedEffect
        onEvent(ClassifyEvent.ErrorShown)
        snackbarHostState.showTransientMessage(message)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("归类") },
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
                    text = "这条记录已被处理，无法再归类",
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

            // 只读区块：来源、时间、原文都来自通知，不允许改。
            OutlinedCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    InfoRow("来源", appSourceLabel(bill.appSource) ?: "通知导入")
                    InfoRow("时间", formatDateTime(bill.time))
                    InfoRow("方向", if (bill.isIncome) "收入" else "支出")
                    InfoRow("原始金额", formatSignedAmount(bill.amount, bill.isIncome))
                    if (bill.note.isNotBlank()) {
                        Text(
                            text = "通知原文",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = bill.note,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            Text(
                text = "分类",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            CategoryPicker(
                categories = state.categories,
                selectedName = state.selectedCategory,
                onSelect = { onEvent(ClassifyEvent.CategorySelected(it)) },
                onAddCustom = { onNavigateToCategories(bill.isIncome) },
                modifier = Modifier.weight(1f),
            )

            MoneyInput(
                value = state.amountText,
                onValueChange = { onEvent(ClassifyEvent.AmountChanged(it)) },
                isError = state.amountText.isNotEmpty() && !state.amountValid,
                supportingText = if (state.amountText.isNotEmpty() && !state.amountValid) {
                    "金额必须大于 0"
                } else {
                    "可修改为实际成交金额"
                },
            )

            // 备注预填通知原文，用户可以整段改成自己的备注；确认时原样写回 bills.note。
            OutlinedTextField(
                value = state.note,
                onValueChange = { onEvent(ClassifyEvent.NoteChanged(it)) },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("备注（可选）") },
                supportingText = { Text("${state.note.length}/${Bill.NOTE_MAX_LENGTH}") },
                singleLine = true,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                OutlinedButton(
                    onClick = onBack,
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp),
                    enabled = !state.isSaving,
                ) {
                    Text("取消")
                }
                Button(
                    onClick = { onEvent(ClassifyEvent.ConfirmClicked) },
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp),
                    enabled = state.canConfirm,
                ) {
                    Text(if (state.isSaving) "保存中…" else "确定")
                }
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.weight(1f))
        Spacer(Modifier.width(12.dp))
        Text(text = value, style = MaterialTheme.typography.bodyMedium)
    }
}
