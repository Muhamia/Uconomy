package com.uconomy.data.repository

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * emoji 图标判定规则的测试。
 *
 * 判定依赖 `android.icu`（grapheme 分簇 + Unicode 属性），因此要跑在 Robolectric 上——
 * 普通 JVM 单测里没有 `android.icu` 实现。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class EmojiIconTest {

    private fun icon(raw: String): String? = (EmojiIcon.parse(raw) as? EmojiIconResult.Valid)?.icon

    @Test
    fun `单个 emoji 通过`() {
        assertEquals("🍜", icon("🍜"))
        assertEquals("🛍️", icon("🛍️"))
        // 文字型 emoji：Emoji=Yes 但 Emoji_Presentation=No，也应当合法
        assertEquals("☕", icon("☕"))
        assertEquals("☂", icon("☂"))
        assertEquals("©", icon("©"))
        assertEquals("❤️", icon("❤️"))
        assertEquals("⭐", icon("⭐"))
    }

    @Test
    fun `多码点 emoji 序列算一个图标`() {
        assertEquals("👨‍👩‍👧", icon("👨‍👩‍👧"))
        assertEquals("🇨🇳", icon("🇨🇳"))
        assertEquals("1️⃣", icon("1️⃣"))
        assertEquals("👍🏽", icon("👍🏽"))
        assertEquals("🏴󠁧󠁢󠁳󠁣󠁴󠁿", icon("🏴󠁧󠁢󠁳󠁣󠁴󠁿"))
    }

    @Test
    fun `非 emoji 被拒`() {
        assertEquals(EmojiIconResult.NotEmoji, EmojiIcon.parse("A"))
        assertEquals(EmojiIconResult.NotEmoji, EmojiIcon.parse("汉"))
        assertEquals(EmojiIconResult.NotEmoji, EmojiIcon.parse("§"))
        // ★ U+2605 是不带 Emoji 属性的装饰符号，不能因为"长得像 emoji"就放行
        assertEquals(EmojiIconResult.NotEmoji, EmojiIcon.parse("★"))
        // 多个普通字符先被分簇拦下：提示"只能填一个"比提示"这不是 emoji"更贴近用户实际做错的事
        assertEquals(EmojiIconResult.TooMany(3), EmojiIcon.parse("abc"))
    }

    @Test
    fun `多个图标被拒并给出数量`() {
        assertEquals(EmojiIconResult.TooMany(2), EmojiIcon.parse("🍜🍔"))
        assertEquals(EmojiIconResult.TooMany(2), EmojiIcon.parse("😂😊"))
        assertEquals(EmojiIconResult.TooMany(3), EmojiIcon.parse("🍜午餐"))
    }

    @Test
    fun `空白与控制字符被清掉`() {
        assertEquals("🍜", icon("  🍜  "))
        assertEquals("🍜", icon("🍜\n"))
        assertEquals("🍜", icon("\u0000🍜"))
        assertEquals(EmojiIconResult.Blank, EmojiIcon.parse("   "))
        assertEquals(EmojiIconResult.Blank, EmojiIcon.parse(""))
    }

    @Test
    fun `旧系统认不出的新 emoji 由区块兜底放行`() {
        // U+1FA00 落在 1F000–1FAFF 区块内，但它本身不带 Emoji 属性：
        // 能通过就说明"区块兜底"分支生效——这是旧系统（ICU 属性表随系统冻结）
        // 保存 2020 年后新增 emoji 的唯一通路。
        val futureEmoji = String(Character.toChars(0x1FA00))
        assertTrue(icon(futureEmoji) != null)
    }

    @Test
    fun `超过码点上限的怪序列被拒`() {
        val longChain = buildString {
            repeat(10) { append("👨\u200D") }
            append("👨")
        }
        assertEquals(21, longChain.codePointCount(0, longChain.length))
        assertEquals(EmojiIconResult.NotEmoji, EmojiIcon.parse(longChain))
    }

    @Test
    fun `错误文案可直接展示给用户`() {
        assertEquals("只能填一个图标，当前为 2 个", EmojiIcon.parse("🍜🍔").errorMessage())
        assertEquals("图标必须是一个 emoji", EmojiIcon.parse("A").errorMessage())
        assertEquals("请选择一个图标", EmojiIcon.parse("").errorMessage())
        assertNull(EmojiIcon.parse("🍜").errorMessage())
        assertTrue(EmojiIcon.parse("🍜").isValid)
    }
}
