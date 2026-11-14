package com.uconomy.ui.common

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.uconomy.data.model.Bill

/** 账单列表的日期分组标题：左侧今天/日期 + 星期，右侧当天收入/支出小计。 */
@Composable
fun DaySectionHeader(
    dayMillis: Long,
    bills: List<Bill>,
    modifier: Modifier = Modifier,
) {
    val income = bills.filter { it.isIncome }.sumOf { it.amount }
    val expense = bills.filterNot { it.isIncome }.sumOf { it.amount }
    val summary = listOfNotNull(
        income.takeIf { it > 0.0 }?.let { "收入 ${formatAmount(it)}" },
        expense.takeIf { it > 0.0 }?.let { "支出 ${formatAmount(it)}" },
    ).joinToString(" · ")
    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface)
            .padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = formatDayHeader(dayMillis),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.weight(1f))
        if (summary.isNotEmpty()) {
            Text(
                text = summary,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
