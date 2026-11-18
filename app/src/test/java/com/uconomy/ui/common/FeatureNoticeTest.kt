package com.uconomy.ui.common

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 「功能未开启」弹窗的文案口径：缺哪个提示哪个，顺序固定。 */
class FeatureNoticeTest {

    @Test
    fun `两个功能都没开时按固定顺序拼接`() {
        assertEquals(
            listOf("自动记账", "AI对话功能"),
            missingFeatures(autoRecordEnabled = false, aiEnabled = false),
        )
        assertEquals(
            "您当前没有开启功能：自动记账、AI对话功能",
            featureNoticeText(missingFeatures(autoRecordEnabled = false, aiEnabled = false)),
        )
    }

    @Test
    fun `只缺自动记账时只提示自动记账`() {
        assertEquals(
            listOf("自动记账"),
            missingFeatures(autoRecordEnabled = false, aiEnabled = true),
        )
        assertEquals(
            "您当前没有开启功能：自动记账",
            featureNoticeText(missingFeatures(autoRecordEnabled = false, aiEnabled = true)),
        )
    }

    @Test
    fun `只缺 AI 时只提示 AI 对话`() {
        assertEquals(
            "您当前没有开启功能：AI对话功能",
            featureNoticeText(missingFeatures(autoRecordEnabled = true, aiEnabled = false)),
        )
    }

    @Test
    fun `两个都开时没有可提示的内容`() {
        assertTrue(missingFeatures(autoRecordEnabled = true, aiEnabled = true).isEmpty())
        assertEquals("", featureNoticeText(emptyList()))
    }
}
