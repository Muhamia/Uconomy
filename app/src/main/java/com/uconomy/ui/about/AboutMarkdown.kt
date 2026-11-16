package com.uconomy.ui.about

/** 「应用介绍」页的一个块级元素。 */
sealed interface AboutBlock {
    val text: String

    /** Markdown 的 `#` / `##` 标题。 */
    data class Heading(override val text: String, val level: Int) : AboutBlock

    /** `-` / `*` 无序列表项。 */
    data class Bullet(override val text: String) : AboutBlock

    /** 普通段落。 */
    data class Paragraph(override val text: String) : AboutBlock
}

/** `**加粗**` 拆出来的行内片段。 */
data class InlineSegment(val text: String, val bold: Boolean = false)

/**
 * 「应用介绍」用的极简 Markdown 解析：只认标题、无序列表、段落和行内加粗。
 *
 * 介绍文本是随包发布的静态内容，不需要完整的 CommonMark 实现，也就不为了一个说明页
 * 引入第三方渲染库。解析本身不依赖 Android / Compose，可以直接用纯 JVM 单测覆盖。
 */
object AboutMarkdown {

    /** 把 Markdown 源文本切成块；空行只用于分隔，不产生空块。 */
    fun parse(markdown: String): List<AboutBlock> {
        val blocks = mutableListOf<AboutBlock>()
        // 空行是块的边界：紧跟空行的普通行必须另起一段，不能当成上一块的续行。
        var afterBlank = true
        markdown.lines().forEach { raw ->
            val line = raw.trim()
            if (line.isEmpty()) {
                afterBlank = true
                return@forEach
            }
            val heading = headingOf(line)
            val last = if (afterBlank) null else blocks.lastOrNull()
            when {
                heading != null -> blocks += heading
                isBullet(line) -> blocks += AboutBlock.Bullet(line.drop(2).trim())
                // 源文本里偶尔有硬换行：续行并入上一个块，而不是另起一段。
                last is AboutBlock.Bullet -> blocks[blocks.lastIndex] = last.copy(
                    text = joinLine(last.text, line),
                )
                last is AboutBlock.Paragraph -> blocks[blocks.lastIndex] = last.copy(
                    text = joinLine(last.text, line),
                )
                else -> blocks += AboutBlock.Paragraph(line)
            }
            afterBlank = false
        }
        return blocks
    }

    /** 把 `**加粗**` 拆成普通 / 加粗片段；没有标记时返回整段普通文本。 */
    fun inlineSegments(text: String): List<InlineSegment> {
        if (!text.contains("**")) return listOf(InlineSegment(text))
        val parts = text.split("**")
        val segments = parts.mapIndexedNotNull { index, part ->
            when {
                part.isEmpty() -> null
                index % 2 == 0 -> InlineSegment(part)
                else -> InlineSegment(part, bold = true)
            }
        }
        // 只有一对孤立的 `**` 时全部被吃掉，退化成原文更安全。
        return segments.ifEmpty { listOf(InlineSegment(text)) }
    }

    /** `# 标题` → `Heading`；`#` 后必须是空格 + 正文，否则按普通段落处理。 */
    private fun headingOf(line: String): AboutBlock.Heading? {
        val level = line.takeWhile { it == '#' }.length
        if (level == 0 || level > 6) return null
        val afterMarks = line.drop(level)
        if (!afterMarks.startsWith(" ")) return null
        val rest = afterMarks.trim()
        return if (rest.isEmpty()) null else AboutBlock.Heading(rest, level)
    }

    private fun isBullet(line: String): Boolean =
        line.startsWith("- ") || line.startsWith("* ")

    /** 硬换行拼接：中文直接相连，两侧是英文/数字时补一个空格。 */
    private fun joinLine(first: String, next: String): String {
        val needsSpace = first.lastOrNull()?.isLetterOrDigit() == true &&
            next.firstOrNull()?.isLetterOrDigit() == true &&
            (first.last().code < 0x2E80 || next.first().code < 0x2E80)
        return if (needsSpace) "$first $next" else first + next
    }
}
