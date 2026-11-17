package com.uconomy.ui.about

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun AboutRoute(onMenuClick: () -> Unit) {
    MarkdownTextScreen(
        title = "应用介绍",
        markdown = ABOUT_MARKDOWN,
        onMenuClick = onMenuClick,
    )
}

/**
 * 「应用介绍」/「使用说明QA」共用的长文页：把随包发布的说明文本渲染成可上下滑动的长文。
 *
 * 顶栏用抽屉入口（与首页/账单页一致），正文按标题、段落、列表分块排版，
 * 空白与加粗在入栈时就解析好，滚动纯粹是 LazyColumn 的职责。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MarkdownTextScreen(title: String, markdown: String, onMenuClick: () -> Unit) {
    val blocks = remember(markdown) { AboutMarkdown.parse(markdown) }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(title) },
                navigationIcon = {
                    IconButton(onClick = onMenuClick) {
                        Icon(Icons.Default.Menu, contentDescription = "打开导航菜单")
                    }
                },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            itemsIndexed(blocks) { index, block ->
                AboutBlockItem(block = block, first = index == 0)
            }
        }
    }
}

@Composable
private fun AboutBlockItem(block: AboutBlock, first: Boolean) {
    val text = remember(block) { block.text.toAnnotatedText() }
    when (block) {
        is AboutBlock.Heading -> Text(
            text = text,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.primary,
            // 与其他块共用 10dp 间距，标题再单独留出上边距，章节之间才有呼吸感。
            modifier = Modifier.padding(top = if (first) 0.dp else 18.dp),
        )

        is AboutBlock.Bullet -> Row(
            modifier = Modifier.padding(start = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "•",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.primary,
            )
            Text(
                text = text,
                style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 26.sp),
                color = MaterialTheme.colorScheme.onSurface,
            )
        }

        is AboutBlock.Paragraph -> Text(
            text = text,
            style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 26.sp),
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

/** 行内 `**加粗**` → `AnnotatedString`；其余内容原样输出。 */
private fun String.toAnnotatedText(): AnnotatedString = buildAnnotatedString {
    AboutMarkdown.inlineSegments(this@toAnnotatedText).forEach { segment ->
        if (segment.bold) {
            withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(segment.text) }
        } else {
            append(segment.text)
        }
    }
}
