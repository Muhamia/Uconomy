package com.uconomy.ui.common

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp

/**
 * 未开启的功能名，顺序固定为「自动记账」「AI对话功能」，两个都开时为空列表。
 *
 * 抽成纯函数是为了能直接单测文案口径：弹窗正文、按钮逻辑都不依赖 Compose 运行时。
 */
fun missingFeatures(autoRecordEnabled: Boolean, aiEnabled: Boolean): List<String> = buildList {
    if (!autoRecordEnabled) add("自动记账")
    if (!aiEnabled) add("AI对话功能")
}

/** 弹窗正文；[names] 为空时返回空串（调用方应避免在此时弹窗）。 */
fun featureNoticeText(names: List<String>): String =
    if (names.isEmpty()) "" else "您当前没有开启功能：" + names.joinToString("、")

/**
 * 冷启动时提示「功能未开启」的弹窗。
 *
 * 三个出口都由调用方决定行为：这里只负责排版，不持有任何状态，
 * 因此「不再显示」写不写偏好文件、点「去设置」跳哪里，全都留给导航层决定。
 */
@Composable
fun FeatureNoticeDialog(
    names: List<String>,
    onClose: () -> Unit,
    onDontShowAgain: () -> Unit,
    onGoSettings: () -> Unit,
) {
    AlertDialog(
        // 点外部、按返回键都等价于「关闭」：与「不再显示」区分开，不替用户做「别再提醒」这个决定。
        onDismissRequest = onClose,
        title = { Text("功能未开启") },
        text = { Text(featureNoticeText(names)) },
        confirmButton = {
            TextButton(onClick = onGoSettings) {
                Text("去设置")
            }
        },
        dismissButton = {
            // 两个次要选项并排放在取消区，主按钮只留「去设置」。
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = onClose) {
                    Text("关闭")
                }
                TextButton(onClick = onDontShowAgain) {
                    Text("不再显示")
                }
            }
        },
    )
}
