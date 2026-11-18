package com.uconomy.ui.common

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.uconomy.data.model.Category
import com.uconomy.data.repository.EmojiIcon
import com.uconomy.data.repository.EmojiIconResult

/**
 * 「新建分类」对话框：分类管理页与 AI 卡片编辑共用。
 *
 * 抽到 common 是为了让两处的规则完全一致：名称按码点截断到 [Category.NAME_MAX_LENGTH]、
 * 图标走同一套 [EmojiIcon] 校验。否则卡片里能建出一个分类管理页拒绝的名字（或反之）。
 */
@Composable
internal fun CategoryCreateDialog(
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
                InlineErrorText(errorMessage)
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
internal fun EmojiPicker(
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
internal fun emojiInputError(input: String): String? =
    if (input.isBlank()) null else EmojiIcon.parse(input).errorMessage()

/** 输入合法时的规范化图标；非法或为空返回 null（此时保持上一个合法选中项）。 */
internal fun parsedEmoji(input: String): String? =
    (EmojiIcon.parse(input) as? EmojiIconResult.Valid)?.icon

/** 表单内的红字错误提示：对话框与设置类页面共用。 */
@Composable
internal fun InlineErrorText(message: String?) {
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

/** 常用图标；第一项同时作为新建分类的默认图标。 */
internal val EmojiPalette = listOf(
    "🍜", "🍔", "☕", "🍎", "🍰", "🥗",
    "🚌", "🚗", "✈️", "🏠", "🛍️", "👕",
    "🎮", "🎵", "🎬", "⚽", "📚", "💡",
    "💊", "🐱", "🎀", "📦", "🧴", "🧹",
    "💼", "💰", "🎁", "🧧", "📈", "📊",
)
