package com.uconomy.ui.about

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AboutMarkdownTest {

    @Test
    fun `parse 识别标题 段落 列表并忽略空行`() {
        val blocks = AboutMarkdown.parse(
            """
            # 标题
            第一段

            - 条目一
            - 条目二
            """.trimIndent(),
        )

        assertEquals(4, blocks.size)
        assertEquals(AboutBlock.Heading("标题", 1), blocks[0])
        assertEquals(AboutBlock.Paragraph("第一段"), blocks[1])
        assertEquals(AboutBlock.Bullet("条目一"), blocks[2])
        assertEquals(AboutBlock.Bullet("条目二"), blocks[3])
    }

    @Test
    fun `硬换行的续行并入上一个块`() {
        val blocks = AboutMarkdown.parse(
            """
            - 模型不能直接读数据库，必须走工具
            用户问「这个月花了多少」

            普通段落第一行
            普通段落第二行
            """.trimIndent(),
        )

        assertEquals(2, blocks.size)
        assertEquals(
            AboutBlock.Bullet("模型不能直接读数据库，必须走工具用户问「这个月花了多少」"),
            blocks[0],
        )
        assertEquals(AboutBlock.Paragraph("普通段落第一行普通段落第二行"), blocks[1])
    }

    @Test
    fun `星号列表与不带空格的井号`() {
        val blocks = AboutMarkdown.parse(
            """
            * 星号条目

            #没有空格的井号按段落处理
            """.trimIndent(),
        )

        assertEquals(AboutBlock.Bullet("星号条目"), blocks[0])
        assertEquals(AboutBlock.Paragraph("#没有空格的井号按段落处理"), blocks[1])
    }

    @Test
    fun `inlineSegments 拆分加粗片段`() {
        assertEquals(
            listOf(
                InlineSegment("前"),
                InlineSegment("加粗", bold = true),
                InlineSegment("后"),
            ),
            AboutMarkdown.inlineSegments("前**加粗**后"),
        )
        assertEquals(
            listOf(InlineSegment("没有标记")),
            AboutMarkdown.inlineSegments("没有标记"),
        )
    }

    @Test
    fun `内置说明能完整解析成三个章节`() {
        val blocks = AboutMarkdown.parse(ABOUT_MARKDOWN)

        val headings = blocks.filterIsInstance<AboutBlock.Heading>()
        assertEquals(listOf("1.基础功能", "2.拓展功能", "3.特色"), headings.map { it.text })
        assertEquals(14, blocks.filterIsInstance<AboutBlock.Bullet>().size)
        // 渲染后的文本不应再残留 Markdown 标记。
        blocks.forEach { block ->
            assertFalse(block.text.startsWith("# "))
            assertFalse(block.text.startsWith("- "))
            assertFalse(block.text.contains("**"))
        }
        assertTrue(blocks.last() is AboutBlock.Bullet)
    }

    @Test
    fun `内置QA说明能完整解析成两个章节`() {
        val blocks = AboutMarkdown.parse(FAQ_MARKDOWN)

        val headings = blocks.filterIsInstance<AboutBlock.Heading>()
        assertEquals(listOf("1.自动记账相关", "2.AI Agent相关"), headings.map { it.text })
        // 两问两答各成一段，加上第二节的两组问答，共 10 段正文。
        assertEquals(10, blocks.filterIsInstance<AboutBlock.Paragraph>().size)
        // 渲染后的文本不应再残留 Markdown 标记。
        blocks.forEach { block ->
            assertFalse(block.text.startsWith("# "))
            assertFalse(block.text.contains("**"))
        }
    }
}
