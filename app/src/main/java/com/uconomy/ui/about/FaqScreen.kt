package com.uconomy.ui.about

import androidx.compose.runtime.Composable

/**
 * 「使用说明QA」页：与「应用介绍」同一个长文排版，只是正文换成常见问题。
 *
 * 文本随包发布，离线可读，不联网、不读数据库。
 */
@Composable
fun FaqRoute(onMenuClick: () -> Unit) {
    MarkdownTextScreen(
        title = "使用说明QA",
        markdown = FAQ_MARKDOWN,
        onMenuClick = onMenuClick,
    )
}
