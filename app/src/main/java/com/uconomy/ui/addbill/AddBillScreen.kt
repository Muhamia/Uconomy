package com.uconomy.ui.addbill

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
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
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
import androidx.compose.ui.platform.LocalContext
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
fun AddBillRoute(
    repository: LedgerRepository,
    createdCategoryName: String?,
    onCreatedCategoryConsumed: () -> Unit,
    onBack: () -> Unit,
    onNavigateToCategories: (isIncome: Boolean) -> Unit,
    initialNote: String = "",
    initialTime: Long = 0L,
    linkedEventId: Long = 0L,
    editingBillId: Long = 0L,
) {
    val viewModel: AddBillViewModel = viewModel(
        factory = AddBillViewModel.factory(
            repository = repository,
            initialNote = initialNote,
            initialTime = initialTime,
            linkedEventId = linkedEventId,
            editingBillId = editingBillId,
        ),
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
                AddBillEffect.NavigateBack -> onBack()
                is AddBillEffect.NavigateToCategories -> onNavigateToCategories(effect.isIncome)
            }
        }
    }

    AddBillScreen(
        state = state,
        onEvent = viewModel::onEvent,
        onBack = onBack,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddBillScreen(
    state: AddBillUiState,
    onEvent: (AddBillEvent) -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }
    LaunchedEffect(state.errorMessage) {
        val message = state.errorMessage ?: return@LaunchedEffect
        onEvent(AddBillEvent.ErrorShown)
        snackbarHostState.showTransientMessage(message)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(if (state.isEditing) "编辑记账" else "新增记账") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        // 键盘弹起时由 safeDrawing 统一把 IME 高度算进内容区的底部内边距。
        // 不要在内容里再叠一次 imePadding：那样键盘高度会被计算两遍。
        contentWindowInsets = WindowInsets.safeDrawing,
    ) { padding ->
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
                    onClick = { onEvent(AddBillEvent.DirectionChanged(isIncome = false)) },
                    shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
                ) {
                    Text("支出")
                }
                SegmentedButton(
                    selected = state.isIncome,
                    onClick = { onEvent(AddBillEvent.DirectionChanged(isIncome = true)) },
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
                    onSelect = { onEvent(AddBillEvent.CategorySelected(it)) },
                    onAddCustom = { onEvent(AddBillEvent.AddCustomClicked) },
                    modifier = Modifier.weight(1f),
                )
            }

            MoneyInput(
                value = state.amountText,
                onValueChange = { onEvent(AddBillEvent.AmountChanged(it)) },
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
                        onEvent(AddBillEvent.TimeChanged(picked))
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
                onValueChange = { onEvent(AddBillEvent.NoteChanged(it)) },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("备注（可选）") },
                supportingText = { Text("${state.note.length}/${Bill.NOTE_MAX_LENGTH}") },
                singleLine = true,
            )

            Button(
                onClick = { onEvent(AddBillEvent.SaveClicked) },
                enabled = state.canSave,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp),
            ) {
                Text(if (state.isSaving) "保存中…" else "保存")
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}
