package com.uconomy.notification

import com.uconomy.data.model.Bill
import java.util.Locale

/**
 * 「已生成一笔自动记账」通知的文案。
 *
 * 抽成纯函数而不是直接写在 [AutoRecordNotifier] 里：通知内容只由账单字段决定，
 * 不依赖 Android API，可以在 JVM 上直接单测，也保证标题/正文的口径只有一处。
 */
data class AutoRecordNotice(
    /** 通知标题：`已生成一笔自动记账：支出 ¥23.50（微信）`。 */
    val title: String,
    /** 通知正文：通知原文；原文为空时退化为待归类提示。 */
    val text: String,
) {

    companion object {

        /** 原文缺失时的兜底文案：不猜金额、也不留空标题。 */
        const val FALLBACK_TEXT = "已记入待归类，点一下完成分类"

        /**
         * @param amount 解析出的金额（元，已在校验时四舍五入到分）
         * @param isIncome 收/支方向
         * @param appSource 来源应用（wechat / alipay），手动账单传 null
         * @param rawText 通知原文；解析器清洗后的备注优先
         */
        fun of(
            amount: Double,
            isIncome: Boolean,
            appSource: String?,
            rawText: String,
        ): AutoRecordNotice {
            val direction = if (isIncome) "收入" else "支出"
            val source = appSourceLabel(appSource)?.let { "（$it）" }.orEmpty()
            val text = rawText.trim().ifEmpty { FALLBACK_TEXT }
            return AutoRecordNotice(
                title = "已生成一笔自动记账：$direction ${money(amount)}$source",
                text = text,
            )
        }

        /** 与 UI 的金额格式保持一致：千分位 + 两位小数，例如 `1,234.50`。 */
        private fun money(value: Double): String = "¥" + String.format(Locale.CHINA, "%,.2f", value)

        private fun appSourceLabel(appSource: String?): String? = when (appSource) {
            Bill.APP_SOURCE_WECHAT -> "微信"
            Bill.APP_SOURCE_ALIPAY -> "支付宝"
            else -> null
        }
    }
}
