package com.uconomy.ui.common

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.uconomy.data.model.Range
import com.uconomy.data.model.monthOf
import com.uconomy.data.model.weekOf
import com.uconomy.data.model.yearOf

/**
 * 搜索的日期范围：当前自然周 / 自然月 / 自然年（周一为周首，左闭右开）。
 *
 * 只做展示偏好，真正的时间区间仍由 [com.uconomy.data.model] 的
 * `weekOf` / `monthOf` / `yearOf` 计算，保证与统计口径同源。
 */
enum class BillSearchRange(val label: String) {
    WEEK("本周"),
    MONTH("本月"),
    YEAR("本年"),
    ;

    /** 当前自然周期；[nowMillis] 用于测试冻结时间。 */
    fun range(nowMillis: Long = System.currentTimeMillis()): Range = when (this) {
        WEEK -> weekOf(nowMillis)
        MONTH -> monthOf(nowMillis)
        YEAR -> yearOf(nowMillis)
    }
}

/**
 * 账单搜索栏：关键字输入 + 右侧日期范围选择。
 *
 * 输入框只负责上报文字，过滤逻辑在 ViewModel（最终落到 Repository.searchBills），
 * 因此这个组件可以在账单页与后续任何需要搜索的页面复用。
 */
@Composable
fun BillSearchBar(
    keyword: String,
    range: BillSearchRange,
    onKeywordChange: (String) -> Unit,
    onRangeChange: (BillSearchRange) -> Unit,
    modifier: Modifier = Modifier,
    focusRequester: FocusRequester = remember { FocusRequester() },
) {
    val focusManager = LocalFocusManager.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        OutlinedTextField(
            value = keyword,
            onValueChange = onKeywordChange,
            modifier = Modifier
                .weight(1f)
                .focusRequester(focusRequester),
            placeholder = {
                Text(
                    text = "搜索金额、日期、备注、分类",
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
            trailingIcon = {
                if (keyword.isNotEmpty()) {
                    IconButton(onClick = { onKeywordChange("") }) {
                        Icon(Icons.Default.Clear, contentDescription = "清空搜索")
                    }
                }
            },
            singleLine = true,
            // 键盘右下角显示「搜索」，按一下收起键盘，不必再去点空白。
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
            shape = RoundedCornerShape(12.dp),
            textStyle = MaterialTheme.typography.bodyMedium,
        )
        SearchRangeSelector(range = range, onRangeChange = onRangeChange)
    }
}

/** 右侧「本月 ▾」下拉：默认本月，可切本周 / 本年。 */
@Composable
private fun SearchRangeSelector(
    range: BillSearchRange,
    onRangeChange: (BillSearchRange) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { expanded = true }) {
            Text(range.label, maxLines = 1)
            Icon(Icons.Default.ArrowDropDown, contentDescription = "选择搜索日期范围")
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            BillSearchRange.entries.forEach { option ->
                DropdownMenuItem(
                    text = { Text(option.label) },
                    onClick = {
                        expanded = false
                        onRangeChange(option)
                    },
                    trailingIcon = {
                        if (option == range) {
                            Icon(Icons.Default.Check, contentDescription = null)
                        }
                    },
                )
            }
        }
    }
}

/**
 * 首页的搜索入口：外观与搜索栏一致，但不可输入，点击后跳到账单页并自动聚焦搜索框。
 *
 * 首页不重复实现一套搜索，避免两处结果口径不一致。
 * 横向内边距由调用方给（首页外层 Column 已有统一留白）。
 */
@Composable
fun BillSearchEntry(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(12.dp),
        color = scheme.surfaceVariant.copy(alpha = 0.6f),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                Icons.Default.Search,
                contentDescription = null,
                tint = scheme.onSurfaceVariant,
            )
            Text(
                text = "搜索账单",
                style = MaterialTheme.typography.bodyMedium,
                color = scheme.onSurfaceVariant,
            )
        }
    }
}
