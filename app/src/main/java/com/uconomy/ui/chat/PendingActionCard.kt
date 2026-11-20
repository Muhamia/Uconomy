package com.uconomy.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.uconomy.data.ai.SettingsGuide
import com.uconomy.data.model.PendingAction
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val cardTimeFormat: DateTimeFormatter =
    DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.CHINA)

/**
 * 待确认卡片。
 *
 * 为什么金额可以改、分类不能改：金额是模型幻觉最高发的地方（AA、折扣、多笔合计），
 * 分类错了用户可以直接忽略卡片重说一句；把分类选择器搬进聊天气泡会让交互过重。
 *
 * 设置卡片（`type = setting`）是另一种语义：只改一个开关/时间，没有可编辑字段，
 * 所以只给「忽略 / 确认修改」，避免打开账单编辑表单。
 */
@Composable
fun PendingActionCard(
    action: PendingAction,
    onEdit: () -> Unit,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    onRequestDelete: () -> Unit,
) {
    val isDelete = action.type == PendingAction.TYPE_DELETE
    val isSetting = action.isSetting
    val container = when {
        !action.isPending -> MaterialTheme.colorScheme.surfaceVariant
        isDelete -> MaterialTheme.colorScheme.errorContainer
        isSetting -> MaterialTheme.colorScheme.tertiaryContainer
        else -> MaterialTheme.colorScheme.secondaryContainer
    }
    val headerColor = when {
        !action.isPending -> MaterialTheme.colorScheme.onSurfaceVariant
        isDelete -> MaterialTheme.colorScheme.onErrorContainer
        isSetting -> MaterialTheme.colorScheme.onTertiaryContainer
        else -> MaterialTheme.colorScheme.onSecondaryContainer
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 8.dp),
        colors = CardDefaults.cardColors(containerColor = container),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = titleOf(action),
                style = MaterialTheme.typography.labelLarge,
                color = headerColor,
            )

            action.amount?.let { amount ->
                Text(
                    text = "¥${String.format(Locale.US, "%.2f", amount)}",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.SemiBold,
                )
            }

            val details = buildList {
                if (isSetting) {
                    add(SettingsGuide.cardLine(action.settingKey, action.settingValue))
                    if (action.note.isNotBlank()) add(action.note)
                } else {
                    action.category?.takeIf { it.isNotBlank() }?.let { add(it) }
                    action.time?.let { add(formatTime(it)) }
                    if (action.note.isNotBlank()) add(action.note)
                    if (action.type == PendingAction.TYPE_DELETE) add("账单 #${action.billId}")
                }
            }
            if (details.isNotEmpty()) {
                Text(
                    text = details.joinToString(" · "),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            when {
                !action.isPending -> Text(
                    text = when {
                        action.status != PendingAction.STATUS_CONFIRMED -> "已忽略"
                        isSetting -> "已应用"
                        else -> "已记账"
                    },
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                isDelete -> Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = onDismiss) { Text("保留") }
                    OutlinedButton(onClick = onRequestDelete) { Text("删除") }
                }

                isSetting -> Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = onDismiss) { Text("忽略") }
                    OutlinedButton(onClick = onConfirm, modifier = Modifier.weight(1f)) {
                        Text("确认修改")
                    }
                }

                else -> Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = onEdit) { Text("编辑") }
                    TextButton(onClick = onDismiss) { Text("忽略") }
                    OutlinedButton(onClick = onConfirm, modifier = Modifier.weight(1f)) {
                        Text("确认记账")
                    }
                }
            }
        }
    }
}

private fun titleOf(action: PendingAction): String = when (action.type) {
    PendingAction.TYPE_ADD -> if (action.isIncome == true) "准备记一笔收入" else "准备记一笔支出"
    PendingAction.TYPE_UPDATE -> "准备修改这条账单"
    PendingAction.TYPE_DELETE -> "准备删除这条账单"
    PendingAction.TYPE_SETTING -> "准备修改设置"
    else -> "待确认操作"
}

fun formatTime(millis: Long): String =
    Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()).format(cardTimeFormat)
