package com.uconomy.ui.common

import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType

/**
 * 金额输入框：只允许数字和一个小数点，小数最多两位，整数最多 9 位。
 *
 * 过滤放在输入处而不是提交时，用户不会看到非法字符「闪一下」再被清掉。
 */
@Composable
fun MoneyInput(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    isError: Boolean = false,
    supportingText: String? = null,
) {
    OutlinedTextField(
        value = value,
        onValueChange = { onValueChange(sanitizeMoneyInput(it)) },
        modifier = modifier.fillMaxWidth(),
        label = { Text("金额") },
        leadingIcon = { Text("¥", style = MaterialTheme.typography.titleMedium) },
        singleLine = true,
        isError = isError,
        supportingText = supportingText?.let { text -> { Text(text) } },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
    )
}

/** 过滤金额输入：保留数字与第一个小数点，小数截断到两位。 */
fun sanitizeMoneyInput(raw: String): String {
    val filtered = raw.filter { it.isDigit() || it == '.' }
    val dotIndex = filtered.indexOf('.')
    if (dotIndex < 0) return filtered.take(9)

    val integerPart = filtered.substring(0, dotIndex).take(9)
    val decimalPart = filtered.substring(dotIndex + 1)
        .filter { it.isDigit() }
        .take(2)
    return "$integerPart.$decimalPart"
}
