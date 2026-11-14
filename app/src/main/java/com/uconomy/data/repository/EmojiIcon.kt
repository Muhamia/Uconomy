package com.uconomy.data.repository

import android.icu.lang.UCharacter
import android.icu.lang.UProperty
import android.icu.text.BreakIterator

/**
 * emoji 图标的解析结果。
 *
 * 为什么不是布尔值：UI 要按失败原因给不同提示（"只能填一个" vs "这不是 emoji"），
 * Repository 也要把同一份判定翻成可直接展示的中文，所以把原因建模出来。
 */
sealed interface EmojiIconResult {

    /** 合法：`icon` 是规范化后的单个 grapheme cluster。 */
    data class Valid(val icon: String) : EmojiIconResult

    /** 空输入（去空白与不可见字符后没有内容）。 */
    data object Blank : EmojiIconResult

    /** 有内容，但不是一个 emoji（字母、汉字、符号、混排的怪序列都落这里）。 */
    data object NotEmoji : EmojiIconResult

    /** 输入了多个 emoji 或 emoji 夹着其它文字。 */
    data class TooMany(val count: Int) : EmojiIconResult

    val isValid: Boolean get() = this is Valid

    /** 可直接展示给用户的中文提示；[Valid] 返回 null。 */
    fun errorMessage(): String? = when (this) {
        is Valid -> null
        Blank -> "请选择一个图标"
        NotEmoji -> "图标必须是一个 emoji"
        is TooMany -> "只能填一个图标，当前为 $count 个"
    }
}

/**
 * 判断"用户输入的这一串能不能当分类图标"。
 *
 * ## 为什么不能像 C 语言那样判断区间
 *
 * `'0' <= c && c <= '9'` 成立的前提是「1 个字符 = 1 个编码单元 + 编码连续」。emoji 两条都不满足：
 * - 一个用户感知的 emoji 可能是 **多个码点**（`👨‍👩‍👧` 5 个、`1️⃣` 3 个、`🏴󠁧󠁢󠁳󠁣󠁴󠁿` 7 个）；
 * - emoji 的码点**不连续**，`☕`(U+2615) 与 `🍜`(U+1F35C) 相隔三万多。
 *
 * 所以分两步：先用 ICU 的 [BreakIterator] 按 **grapheme cluster**（用户感知字符）切分，
 * 再按 Unicode 的 **Emoji 属性**判断这个簇是不是 emoji。
 *
 * ## 两个判定口子
 *
 * 1. 主判据：簇内任一码点 `Emoji=Yes`（Unicode 属性，`©` `™` `☂` `❤` 这类文字型 emoji 也算）。
 * 2. 兜底：[EMOJI_FALLBACK_BLOCKS]。ICU 的属性表随系统版本冻结（Android 8 只认到 Emoji 9），
 *    2020 年之后新增的 emoji 在旧系统上 `Emoji=No`；但它们的码点几乎都落在
 *    `U+1F000–U+1FAFF`（图形/旗帜区），因此对该区间整体放行，避免"看得见却存不进去"。
 *
 * 兜底只取这一个区块是有意为之：`U+2600–U+27BF` 里混着 `★`(U+2605)、`☆` 这类非 emoji 的
 * 装饰符号，收进来会把它们误判成合法图标；而该区块里的 `☕` `☂` `❤` 本来就是 `Emoji=Yes`，
 * 不依赖兜底。
 *
 * ## 簇内其余码点的白名单
 *
 * 合法簇里除了 emoji 码点，只允许出现「组合用的不可见字符」：ZWJ(U+200D)、变体选择符
 * (U+FE0E/U+FE0F/U+E0100–U+E01EF)、keycap 组合符(U+20E3)、tag 字符(U+E0020–U+E007F)。
 * 这样 `A‍🍜`（ASCII 字母硬用 ZWJ 粘到 emoji 上）会被判成 [EmojiIconResult.NotEmoji]。
 */
object EmojiIcon {

    /** 单个图标允许的最大码点数，防御病态 ZWJ 长链（正常序列最多 7–8 个）。 */
    const val MAX_CODE_POINTS = 16

    /** 见类注释「兜底」：图形与旗帜区，含未来新增的 emoji。 */
    private val EMOJI_FALLBACK_BLOCKS = listOf(0x1F000..0x1FAFF)

    /**
     * 解析用户输入。
     *
     * 空白与控制字符先清掉（用户从输入法/记事本复制时常带这些），再分簇判定。
     */
    fun parse(raw: String): EmojiIconResult {
        val cleaned = buildString {
            raw.forEach { char -> if (!char.isISOControl()) append(char) }
        }.trim()
        if (cleaned.isEmpty()) return EmojiIconResult.Blank

        val clusters = clustersOf(cleaned)
        if (clusters.size != 1) return EmojiIconResult.TooMany(clusters.size)

        val icon = clusters.single()
        if (icon.codePointCount(0, icon.length) > MAX_CODE_POINTS) return EmojiIconResult.NotEmoji
        return if (isEmojiCluster(icon)) EmojiIconResult.Valid(icon) else EmojiIconResult.NotEmoji
    }

    /** 按 grapheme cluster 切分；一个用户感知字符算一个。 */
    private fun clustersOf(text: String): List<String> {
        val iterator = BreakIterator.getCharacterInstance()
        iterator.setText(text)
        val result = mutableListOf<String>()
        var start = iterator.first()
        var end = iterator.next()
        while (end != BreakIterator.DONE) {
            result += text.substring(start, end)
            start = end
            end = iterator.next()
        }
        return result
    }

    private fun isEmojiCluster(cluster: String): Boolean {
        var hasEmojiCodePoint = false
        var index = 0
        while (index < cluster.length) {
            val codePoint = cluster.codePointAt(index)
            when {
                isEmojiCodePoint(codePoint) -> hasEmojiCodePoint = true
                isSequenceGlue(codePoint) -> Unit
                else -> return false
            }
            index += Character.charCount(codePoint)
        }
        return hasEmojiCodePoint
    }

    private fun isEmojiCodePoint(codePoint: Int): Boolean =
        UCharacter.hasBinaryProperty(codePoint, UProperty.EMOJI) ||
            EMOJI_FALLBACK_BLOCKS.any { codePoint in it }

    /** 只允许出现在 emoji 序列内部、天然不占位的连接/修饰字符。 */
    private fun isSequenceGlue(codePoint: Int): Boolean = when {
        codePoint == 0x200D -> true                       // ZWJ
        codePoint == 0xFE0E || codePoint == 0xFE0F -> true // VS15 / VS16
        codePoint in 0xE0100..0xE01EF -> true             // VS17–VS256
        codePoint == 0x20E3 -> true                       // combining enclosing keycap
        codePoint in 0xE0020..0xE007F -> true             // tag 字符（旗帜）
        else -> false
    }
}
