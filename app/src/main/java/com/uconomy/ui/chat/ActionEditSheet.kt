package com.uconomy.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.uconomy.data.model.Bill
import com.uconomy.data.model.Category
import com.uconomy.data.model.Money
import com.uconomy.data.model.PendingAction
import com.uconomy.ui.common.CategoryCreateDialog
import com.uconomy.ui.common.CategoryPicker
import com.uconomy.ui.common.MoneyInput
import com.uconomy.ui.common.pickDateTime
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * 卡片编辑表单。
 *
 * 为什么用 BottomSheet 而不是 Dialog：四个字段在手机上需要一屏放下，
 * 键盘弹起后 Dialog 会因为高度限制把分类网格挤没；BottomSheet 能随键盘上推并整体滚动。
 *
 * 这里只编辑「值」，不编辑「语义」：`type`、`billId`、`isIncome`、`status` 都原样保留，
 * 想改收支方向或删除账单，应该让用户忽略卡片后重新描述。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ActionEditSheet(
    action: PendingAction,
    categories: List<Category>,
    onDismiss: () -> Unit,
    onSave: (PendingAction) -> Unit,
    /** 新建分类：成功返回规范化名称（用于直接选中），失败原因显示在对话框里。 */
    onCreateCategory: suspend (name: String, emoji: String) -> Result<String>,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val gridState = rememberLazyGridState()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var amountText by remember {
        mutableStateOf(action.amount?.let { String.format(Locale.US, "%.2f", it) }.orEmpty())
    }
    // 保留原值，是否「已不存在」改为下面派生判断：打开表单时分类列表可能还没加载完，
    // 此时不能误报并把选中项清空。
    var category by remember { mutableStateOf(action.category) }
    // 刚创建的分类：Flow 刷新前它还不在 categories 里，先豁免「已不存在」判断，避免闪一下错误。
    var createdCategory by remember { mutableStateOf<String?>(null) }
    var time by remember { mutableStateOf(action.time ?: System.currentTimeMillis()) }
    var note by remember { mutableStateOf(action.note) }

    var showCreateDialog by remember { mutableStateOf(false) }
    var createError by remember { mutableStateOf<String?>(null) }
    var creating by remember { mutableStateOf(false) }

    val amount = amountText.toDoubleOrNull()
    val categoryMissing = category != null && category != createdCategory &&
        categories.isNotEmpty() && categories.none { it.name == category }
    val valid = amount != null && amount > 0.0 && category != null &&
        !categoryMissing && note.length <= Bill.NOTE_MAX_LENGTH

    // 新分类追加在网格末尾，默认视口看不到；Flow 刷新出该项后滚过去，
    // 用户才能看到「已经选中」而不以为新建没生效。
    LaunchedEffect(categories, createdCategory) {
        val created = createdCategory ?: return@LaunchedEffect
        val index = categories.indexOfFirst { it.name == created }
        if (index >= 0) {
            gridState.animateScrollToItem(index)
            // 列表已包含新分类，之后按常规规则判断是否「已不存在」。
            createdCategory = null
        }
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .imePadding()
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = if (action.type == PendingAction.TYPE_ADD) "编辑待记的账" else "编辑待修改的账单",
                style = MaterialTheme.typography.titleMedium,
            )

            MoneyInput(
                value = amountText,
                onValueChange = { amountText = it },
                isError = amountText.isNotEmpty() && (amount == null || amount <= 0.0),
                supportingText = if (amountText.isNotEmpty() && (amount == null || amount <= 0.0)) {
                    "金额必须大于 0"
                } else {
                    null
                },
            )

            Text("分类", style = MaterialTheme.typography.titleSmall)
            if (categoryMissing) {
                Text(
                    text = "原分类「${action.category}」已不存在，请重新选择",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            CategoryPicker(
                categories = categories,
                selectedName = category,
                onSelect = { category = it },
                onAddCustom = {
                    createError = null
                    showCreateDialog = true
                },
                modifier = Modifier.height(CATEGORY_GRID_HEIGHT),
                gridState = gridState,
            )

            Text("时间", style = MaterialTheme.typography.titleSmall)
            OutlinedButton(
                onClick = {
                    pickDateTime(context, time) { picked -> time = picked }
                },
            ) {
                Text(formatTime(time))
            }

            OutlinedTextField(
                value = note,
                onValueChange = { input ->
                    if (input.length <= Bill.NOTE_MAX_LENGTH) note = input
                },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("备注") },
                singleLine = true,
                supportingText = { Text("${note.length}/${Bill.NOTE_MAX_LENGTH}") },
            )

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f),
                ) { Text("取消") }

                Button(
                    onClick = {
                        val newAmount = amount ?: return@Button
                        val newCategory = category ?: return@Button
                        onSave(
                            action.copy(
                                amount = Money.roundToCents(newAmount),
                                category = newCategory,
                                time = time,
                                note = note.trim(),
                            ),
                        )
                    },
                    enabled = valid,
                    modifier = Modifier.weight(1f),
                ) { Text("保存") }
            }
        }
    }

    // 与分类管理页共用同一个表单：名称/emoji 的校验口径只有一处。
    // 创建成功后网格会因 Room Flow 自动刷新，这里只需把选中项切到新分类。
    if (showCreateDialog) {
        CategoryCreateDialog(
            isIncome = action.isIncome == true,
            errorMessage = createError,
            onDismiss = { if (!creating) showCreateDialog = false },
            onConfirm = { name, emoji ->
                if (!creating) {
                    creating = true
                    createError = null
                    scope.launch {
                        onCreateCategory(name, emoji)
                            .onSuccess { createdName ->
                                createdCategory = createdName
                                category = createdName
                                showCreateDialog = false
                            }
                            .onFailure { createError = it.message ?: "创建分类失败" }
                        creating = false
                    }
                }
            },
        )
    }
}

private val CATEGORY_GRID_HEIGHT = 220.dp
