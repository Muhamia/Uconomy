package com.uconomy.ui.categories

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.uconomy.data.model.Category
import com.uconomy.data.repository.EmojiIcon
import com.uconomy.data.repository.EmojiIconResult
import com.uconomy.data.repository.LedgerRepository
import com.uconomy.ui.common.showTransientMessage
import com.uconomy.ui.common.takeCodePoints

private val EmojiPalette = listOf(
    "🍜", "🍔", "☕", "🍎", "🍰", "🥗",
    "🚌", "🚗", "✈️", "🏠", "🛍️", "👕",
    "🎮", "🎵", "🎬", "⚽", "📚", "💡",
    "💊", "🐱", "🎀", "📦", "🧴", "🧹",
    "💼", "💰", "🎁", "🧧", "📈", "📊",
)

@Composable
fun CategoriesRoute(
    repository: LedgerRepository,
    initialIsIncome: Boolean,
    onBack: () -> Unit,
    onCategoryCreated: (String) -> Unit,
) {
    val viewModel: CategoryManageViewModel = viewModel(factory = CategoryManageViewModel.factory(repository))
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    LaunchedEffect(initialIsIncome) {
        viewModel.onEvent(CategoryManageEvent.TabChanged(initialIsIncome))
    }

    LaunchedEffect(viewModel) {
        viewModel.effects.collect { effect ->
            when (effect) {
                is CategoryManageEffect.CategoryCreated -> onCategoryCreated(effect.name)
            }
        }
    }

    CategoryManageScreen(
        state = state,
        onEvent = viewModel::onEvent,
        onBack = onBack,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CategoryManageScreen(
    state: CategoryManageUiState,
    onEvent: (CategoryManageEvent) -> Unit,
    onBack: () -> Unit,
) {
    val snackbarHostState = remember { SnackbarHostState() }
    LaunchedEffect(state.infoMessage) {
        val message = state.infoMessage ?: return@LaunchedEffect
        // 先消费再显示：中途切走时 Snackbar 的协程会被取消，若把清状态放在后面，
        // 消息会留在 UiState 里，回到页面又播一遍。
        onEvent(CategoryManageEvent.InfoShown)
        snackbarHostState.showTransientMessage(message)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("分类管理") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
            )
        },
        floatingActionButton = {
            FloatingActionButton(onClick = { onEvent(CategoryManageEvent.AddClicked) }) {
                Icon(Icons.Default.Add, contentDescription = "新增分类")
            }
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            TabRow(selectedTabIndex = if (state.isIncomeTab) 1 else 0) {
                Tab(
                    selected = !state.isIncomeTab,
                    onClick = { onEvent(CategoryManageEvent.TabChanged(isIncome = false)) },
                    text = { Text("支出") },
                )
                Tab(
                    selected = state.isIncomeTab,
                    onClick = { onEvent(CategoryManageEvent.TabChanged(isIncome = true)) },
                    text = { Text("收入") },
                )
            }

            if (state.isLoading) {
                CircularProgressIndicator(
                    modifier = Modifier
                        .align(Alignment.CenterHorizontally)
                        .padding(top = 32.dp),
                )
            } else {
                LazyColumn(modifier = Modifier.fillMaxSize()) {
                    items(items = state.currentCategories, key = { it.id }) { category ->
                        CategoryRow(
                            category = category,
                            onRename = { onEvent(CategoryManageEvent.RenameClicked(category)) },
                            onEmoji = { onEvent(CategoryManageEvent.EmojiClicked(category)) },
                            onDelete = { onEvent(CategoryManageEvent.DeleteClicked(category)) },
                        )
                        HorizontalDivider()
                    }
                }
            }
        }
    }

    if (state.addDialogVisible) {
        AddCategoryDialog(
            isIncome = state.isIncomeTab,
            errorMessage = state.errorMessage,
            onDismiss = { onEvent(CategoryManageEvent.AddDismissed) },
            onConfirm = { name, emoji -> onEvent(CategoryManageEvent.AddSubmitted(name, emoji)) },
        )
    }

    val renameTarget = state.renameTarget
    if (renameTarget != null) {
        var name by remember(renameTarget.id) { mutableStateOf(renameTarget.name) }
        AlertDialog(
            onDismissRequest = { onEvent(CategoryManageEvent.RenameDismissed) },
            title = { Text("重命名分类") },
            text = {
                Column {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it.takeCodePoints(Category.NAME_MAX_LENGTH) },
                        label = { Text("分类名称（1–${Category.NAME_MAX_LENGTH} 字）") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    ErrorText(state.errorMessage)
                }
            },
            confirmButton = {
                TextButton(
                    onClick = { onEvent(CategoryManageEvent.RenameSubmitted(name)) },
                    enabled = name.trim().isNotEmpty(),
                ) {
                    Text("保存")
                }
            },
            dismissButton = {
                TextButton(onClick = { onEvent(CategoryManageEvent.RenameDismissed) }) {
                    Text("取消")
                }
            },
        )
    }

    val emojiTarget = state.emojiTarget
    if (emojiTarget != null) {
        var emoji by remember(emojiTarget.id) { mutableStateOf(emojiTarget.emoji) }
        var input by remember(emojiTarget.id) { mutableStateOf("") }
        val inputError = emojiInputError(input)
        AlertDialog(
            onDismissRequest = { onEvent(CategoryManageEvent.EmojiDismissed) },
            title = { Text("选择图标") },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    EmojiPicker(
                        selected = emoji,
                        input = input,
                        inputError = inputError,
                        onInputChange = { text ->
                            input = text
                            parsedEmoji(text)?.let { emoji = it }
                        },
                        onSelect = {
                            emoji = it
                            // 手选了快捷项就把输入框清掉，避免"输入框还留着上一个自定义值"的歧义。
                            input = ""
                        },
                    )
                    ErrorText(state.errorMessage)
                }
            },
            confirmButton = {
                TextButton(
                    onClick = { onEvent(CategoryManageEvent.EmojiSubmitted(emoji)) },
                    enabled = emoji.isNotBlank() && inputError == null,
                ) {
                    Text("保存")
                }
            },
            dismissButton = {
                TextButton(onClick = { onEvent(CategoryManageEvent.EmojiDismissed) }) {
                    Text("取消")
                }
            },
        )
    }

    val deleteTarget = state.deleteTarget
    if (deleteTarget != null) {
        AlertDialog(
            onDismissRequest = { onEvent(CategoryManageEvent.DeleteDismissed) },
            title = { Text("删除分类「${deleteTarget.name}」？") },
            text = {
                Column {
                    Text("该分类下的账单将变为未归类，需要重新归类。是否继续？")
                    ErrorText(state.errorMessage)
                }
            },
            confirmButton = {
                TextButton(onClick = { onEvent(CategoryManageEvent.DeleteConfirmed) }) {
                    Text("删除", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { onEvent(CategoryManageEvent.DeleteDismissed) }) {
                    Text("取消")
                }
            },
        )
    }
}

@Composable
private fun CategoryRow(
    category: Category,
    onRename: () -> Unit,
    onEmoji: () -> Unit,
    onDelete: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(40.dp),
            contentAlignment = Alignment.Center,
        ) {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surfaceVariant,
                modifier = Modifier.size(40.dp),
            ) {}
            Text(category.emoji, fontSize = 20.sp)
        }
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = category.name,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = if (category.isPreset) "预设分类 · 可编辑" else "自定义分类",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        // 预设分类与自定义分类一样可以改名、换图标、删除：预设只表示「首次建库时自动创建」。
        val compact = PaddingValues(horizontal = 8.dp)
        TextButton(onClick = onRename, contentPadding = compact) { Text("改名") }
        TextButton(onClick = onEmoji, contentPadding = compact) { Text("图标") }
        TextButton(onClick = onDelete, contentPadding = compact) {
            Text("删除", color = MaterialTheme.colorScheme.error)
        }
    }
}

@Composable
private fun AddCategoryDialog(
    isIncome: Boolean,
    errorMessage: String?,
    onDismiss: () -> Unit,
    onConfirm: (name: String, emoji: String) -> Unit,
) {
    var name by remember { mutableStateOf("") }
    var emoji by remember { mutableStateOf(EmojiPalette.first()) }
    var input by remember { mutableStateOf("") }
    val inputError = emojiInputError(input)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (isIncome) "新增收入分类" else "新增支出分类") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.takeCodePoints(Category.NAME_MAX_LENGTH) },
                    label = { Text("分类名称（1–${Category.NAME_MAX_LENGTH} 字）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                EmojiPicker(
                    selected = emoji,
                    input = input,
                    inputError = inputError,
                    onInputChange = { text ->
                        input = text
                        parsedEmoji(text)?.let { emoji = it }
                    },
                    onSelect = {
                        emoji = it
                        // 手选了快捷项就把输入框清掉，避免"输入框还留着上一个自定义值"的歧义。
                        input = ""
                    },
                )
                ErrorText(errorMessage)
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(name, emoji) },
                enabled = name.trim().isNotEmpty() && inputError == null,
            ) {
                Text("添加")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消")
            }
        },
    )
}

/**
 * 图标选择区：自定义输入框 + 当前图标预览 + 常用图标网格。
 *
 * 输入框文本与错误状态由调用方持有：确认按钮要按"当前输入是否合法"决定可用性，
 * 状态留在调用方就不必再想办法把有效性往上传。
 *
 * 输入框不拦截任何字符（包括字母、汉字）——判定统一交给 [EmojiIcon]，
 * 这样用户能看到自己的输入，也能从错误提示里知道错在哪，而不是"打字没反应"。
 */
@Composable
private fun EmojiPicker(
    selected: String,
    input: String,
    inputError: String?,
    onInputChange: (String) -> Unit,
    onSelect: (String) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = input,
            onValueChange = onInputChange,
            modifier = Modifier.fillMaxWidth(),
            label = { Text("自定义图标") },
            placeholder = { Text("输入或粘贴任意 emoji") },
            singleLine = true,
            isError = inputError != null,
            supportingText = if (inputError != null) {
                { Text(inputError) }
            } else {
                null
            },
            trailingIcon = {
                Text(selected, fontSize = 22.sp)
            },
        )
        Text(
            text = "常用图标",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        EmojiGrid(selected = selected, onSelect = onSelect)
    }
}

/** 输入框为空时不报错（用户还没开始输入），只有真正非法才给出原因。 */
private fun emojiInputError(input: String): String? =
    if (input.isBlank()) null else EmojiIcon.parse(input).errorMessage()

/** 输入合法时的规范化图标；非法或为空返回 null（此时保持上一个合法选中项）。 */
private fun parsedEmoji(input: String): String? =
    (EmojiIcon.parse(input) as? EmojiIconResult.Valid)?.icon

@Composable
private fun ErrorText(message: String?) {
    if (message != null) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.padding(top = 8.dp),
        )
    }
}

@Composable
private fun EmojiGrid(
    selected: String,
    onSelect: (String) -> Unit,
) {
    LazyVerticalGrid(
        columns = GridCells.Fixed(6),
        modifier = Modifier
            .fillMaxWidth()
            .height(180.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        items(items = EmojiPalette, key = { it }) { emoji ->
            Surface(
                onClick = { onSelect(emoji) },
                modifier = Modifier.height(40.dp),
                shape = RoundedCornerShape(8.dp),
                color = if (emoji == selected) {
                    MaterialTheme.colorScheme.primaryContainer
                } else {
                    Color.Transparent
                },
                border = if (emoji == selected) {
                    BorderStroke(1.dp, MaterialTheme.colorScheme.primary)
                } else {
                    null
                },
            ) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(emoji, fontSize = 20.sp)
                }
            }
        }
    }
}
