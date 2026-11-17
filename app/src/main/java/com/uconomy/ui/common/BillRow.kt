package com.uconomy.ui.common

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.uconomy.data.model.Bill
import com.uconomy.data.model.Category

/**
 * 账单列表的通用行：分类图标 + 分类名 + 备注/时间 + 金额，可选右侧操作区。
 *
 * 待归类条目的 [Bill.category] 为空串，这里统一显示为「未归类」。
 * [showDate] 为 true 时副标题时间带日期（搜索结果跨天平铺展示，不按天分组）。
 */
@Composable
fun BillRow(
    bill: Bill,
    emoji: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    showDate: Boolean = false,
    trailing: (@Composable () -> Unit)? = null,
) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(scheme.surfaceVariant),
            contentAlignment = Alignment.Center,
        ) {
            // 待归类条目只是还没选分类（🕓），和「无法识别」不是一回事，
            // 用同一个 ❓ 会让用户以为通知没被解析出来。
            Text(
                text = emoji ?: if (bill.category.isBlank()) "🕓" else "❓",
                fontSize = 18.sp,
            )
        }
        Spacer(Modifier.width(10.dp))
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = bill.category.ifBlank { Category.RESERVED_NAME },
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                // 自动录入的条目（通知来源，以及历史数据里的 accessibility）要能一眼看出钱是从哪个 App 出来的；
                // 老数据没有 appSource 时退回原来的「通知导入」。
                if (bill.source == Bill.SOURCE_NOTIFICATION ||
                    bill.source == Bill.SOURCE_ACCESSIBILITY
                ) {
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = appSourceLabel(bill.appSource) ?: "通知导入",
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.onSurfaceVariant,
                    )
                }
            }
            val subtitle = listOfNotNull(
                bill.note.takeIf { it.isNotBlank() },
                if (showDate) formatShortDateTime(bill.time) else formatTime(bill.time),
            ).joinToString(" · ")
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(8.dp))
        Text(
            text = formatSignedAmount(bill.amount, bill.isIncome),
            style = MaterialTheme.typography.titleSmall,
            color = if (bill.isIncome) scheme.primary else scheme.onSurface,
        )
        trailing?.invoke()
    }
}
