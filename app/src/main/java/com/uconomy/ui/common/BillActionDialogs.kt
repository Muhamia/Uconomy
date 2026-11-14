package com.uconomy.ui.common

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import com.uconomy.data.model.Bill

/**
 * 点击某条账单后的操作菜单：修改 / 删除。
 *
 * 账单行本身没有空间再放按钮（金额要占满剩余宽度），所以把入口收在点击里，
 * 而且只给「修改」和「删除」两个动作，避免长按、侧滑、右键三套手势各说各话。
 */
@Composable
fun BillActionDialog(
    bill: Bill?,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onDismiss: () -> Unit,
) {
    if (bill == null) return

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(bill.category.ifBlank { "未归类" }) },
        text = {
            Text(
                text = formatSignedAmount(bill.amount, bill.isIncome) +
                    "　" + formatDateTime(bill.time),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        confirmButton = {
            TextButton(onClick = onEdit) { Text("修改") }
        },
        dismissButton = {
            TextButton(onClick = onDelete) {
                Text("删除", color = MaterialTheme.colorScheme.error)
            }
        },
    )
}

/** 删除账单的二次确认：误删无法撤销，所以不直接执行。 */
@Composable
fun DeleteBillDialog(
    bill: Bill?,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    if (bill == null) return

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("删除这笔账单？") },
        text = {
            Text(
                text = "${bill.category.ifBlank { "未归类" }}　" +
                    formatSignedAmount(bill.amount, bill.isIncome) +
                    "\n删除后无法恢复。",
            )
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text("删除", color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}
