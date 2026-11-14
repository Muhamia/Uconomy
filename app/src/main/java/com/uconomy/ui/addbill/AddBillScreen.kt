package com.uconomy.ui.addbill

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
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
import com.uconomy.ui.common.CategoryPicker
import com.uconomy.ui.common.MoneyInput
import com.uconomy.ui.common.formatDateTime
import java.util.Calendar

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
) {
    val viewModel: AddBillViewModel = viewModel(
        factory = AddBillViewModel.factory(
            repository = repository,
            initialNote = initialNote,
            initialTime = initialTime,
            linkedEventId = linkedEventId,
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
        snackbarHostState.showSnackbar(message)
        onEvent(AddBillEvent.ErrorShown)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("新增记账") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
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
                .padding(horizontal = 16.dp)
                .imePadding(),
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

/** 系统日期 + 时间选择器；确认后合并为一个毫秒时间戳。 */
private fun pickDateTime(
    context: Context,
    currentMillis: Long,
    onPicked: (Long) -> Unit,
) {
    val calendar = Calendar.getInstance().apply { timeInMillis = currentMillis }
    DatePickerDialog(
        context,
        { _, year, month, dayOfMonth ->
            val picked = Calendar.getInstance().apply {
                timeInMillis = currentMillis
                set(Calendar.YEAR, year)
                set(Calendar.MONTH, month)
                set(Calendar.DAY_OF_MONTH, dayOfMonth)
            }
            TimePickerDialog(
                context,
                { _, hourOfDay, minute ->
                    picked.set(Calendar.HOUR_OF_DAY, hourOfDay)
                    picked.set(Calendar.MINUTE, minute)
                    picked.set(Calendar.SECOND, 0)
                    picked.set(Calendar.MILLISECOND, 0)
                    onPicked(picked.timeInMillis)
                },
                calendar.get(Calendar.HOUR_OF_DAY),
                calendar.get(Calendar.MINUTE),
                true,
            ).show()
        },
        calendar.get(Calendar.YEAR),
        calendar.get(Calendar.MONTH),
        calendar.get(Calendar.DAY_OF_MONTH),
    ).show()
}
