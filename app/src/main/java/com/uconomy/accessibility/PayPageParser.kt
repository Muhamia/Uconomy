package com.uconomy.accessibility

import com.uconomy.data.repository.NotificationParser

/** 读屏解析结果。纯数据，便于对「支付成功页」的各种文案单独写单测。 */
sealed interface PayPageResult {

    /** 当前窗口不是支付结果页（聊天窗口、朋友圈、首页…）：不应产生任何账单。 */
    data object NotPayPage : PayPageResult

    /** 识别到一笔已完成的支付/收款。 */
    data class Payment(
        val appSource: String,
        val amount: Double,
        val isIncome: Boolean,
        /** 商户名或对方昵称，作为账单备注；取不到时为空串。 */
        val note: String,
        /** 页面指纹，服务层用它做短时去重（同一页面会被反复回调）。 */
        val signature: String,
    ) : PayPageResult
}

/**
 * 微信/支付宝「支付结果页」的文本解析器（纯函数）。
 *
 * 与 [NotificationParser] 的分工：
 * - 通知链路拿到的是通知标题+正文，规则偏「关键词 + 金额」；
 * - 读屏链路拿到的是**整个窗口的文本节点列表**，范围大得多（聊天记录也在里面），
 *   因此判定必须更严：只认「独立成节点的成功标题 + 独立金额节点 + 支付上下文」这一组合，
 *   而不是「文本里出现支付成功四个字」。
 *
 * 宁可漏记不可错记：判定不成立时返回 [PayPageResult.NotPayPage]，什么都不写。
 */
object PayPageParser {

    /** 必须是**独立节点**的完整文本，避免“聊天里有人发了一句支付成功 ¥50”被误判。 */
    private val SUCCESS_TITLES = setOf(
        "支付成功",
        "付款成功",
        "支付已完成",
        "付款已完成",
        "交易成功",
        "转账成功",
        "已支付",
    )

    /** 收入方向的标题（收款/到账）。 */
    private val INCOME_TITLES = setOf(
        "收款成功",
        "已收款",
        "收款到账",
        "到账成功",
    )

    /** 支付结果页一定会出现的上下文；缺它说明只是一个普通页面。 */
    private val PAY_CONTEXT = Regex("零钱|余额|银行卡|信用卡|支付方式|付款方式|收款方|商户|转账")

    /** 结果页底部按钮：有些版本不显示支付方式，只留一个「完成」。 */
    private val RESULT_BUTTONS = setOf("完成", "返回", "确定")

    /** 订单类文案：结果页常见，聊天页不会有。 */
    private val ORDER_MARKERS = Regex("订单|交易单号")

    /** 自检用：窗口里是否出现了与钱有关的词（判定失败时也要能记录，否则无从排查）。 */
    private val PAYMENT_HINTS = Regex("支付|付款|收款|转账|到账|扣款|余额")

    /**
     * 历史账单详情页：页面标题是「已支付」时也能命中 [SUCCESS_TITLES]，
     * 但那是用户回看旧交易，再记一笔就重复了，所以整页直接跳过。
     * 只放支付成功页不会出现的词，避免误挡真实交易。
     */
    private val DETAIL_PAGE_MARKERS = Regex("账单详情|交易详情|查看账单")

    /**
     * 读屏页面上的金额常常是**独立节点且没有货币符号**（支付宝尤其常见，如 `50.00`）。
     *
     * 这里只在「结果页特征已成立」之后才用，并且限制整数位数 ≤ 6：
     * 订单号、交易单号动辄十几位，不会被误当成金额。
     */
    private val PLAIN_AMOUNT = Regex("""^\d{1,6}(?:\.\d{1,2})?$""")

    /** 页面上与金额无关的按钮/标签，不能拿来当商户名。 */
    private val UI_NOISE = setOf(
        "完成",
        "返回",
        "确定",
        "取消",
        "关闭",
        "查看详情",
        "账单详情",
        "支付成功",
        "付款成功",
        "微信支付",
        "支付宝",
    )

    /**
     * @param appSource 由包名映射而来（wechat / alipay）。
     * @param texts 当前窗口所有可见节点的文本，顺序为遍历顺序。
     */
    fun parse(appSource: String, texts: List<String>): PayPageResult {
        val cleaned = texts.map { it.trim() }.filter { it.isNotEmpty() }
        if (cleaned.isEmpty()) return PayPageResult.NotPayPage

        val successTitle = cleaned.firstOrNull { it in SUCCESS_TITLES }
        val incomeTitle = cleaned.firstOrNull { it in INCOME_TITLES }
        if (successTitle == null && incomeTitle == null) return PayPageResult.NotPayPage

        val joined = cleaned.joinToString(" ")
        // 历史账单详情页也会显示「已支付」，那是回看旧交易，不能再记一笔。
        if (DETAIL_PAGE_MARKERS.containsMatchIn(joined)) return PayPageResult.NotPayPage
        // 除成功标题与金额外，还必须有「结果页特征」之一，否则可能只是聊天里引用了支付成功文案。
        // 三个特征任取其一：支付方式/商户等上下文、结果页按钮、订单号类文案。
        val looksLikeResultPage = PAY_CONTEXT.containsMatchIn(joined) ||
            cleaned.any { it in RESULT_BUTTONS } ||
            ORDER_MARKERS.containsMatchIn(joined)
        if (!looksLikeResultPage) return PayPageResult.NotPayPage

        val amount = amountOf(cleaned, joined) ?: return PayPageResult.NotPayPage

        // 收入页（收款成功）里通常不会同时出现“支付成功”；
        // 同时出现时按支出处理，因为用户自己的付款页更常见。
        val isIncome = incomeTitle != null && successTitle == null
        val note = merchantOf(cleaned)

        return PayPageResult.Payment(
            appSource = appSource,
            amount = amount,
            isIncome = isIncome,
            note = note,
            signature = "$appSource|$amount|$note",
        )
    }

    /**
     * 窗口是否「像支付相关的页面」。
     *
     * 只用于自检记录（[PayScanLog]）：判定失败时也要留下证据，
     * 否则用户无法区分「服务没跑」和「跑了但没认出来」。
     */
    fun hasPaymentKeyword(texts: List<String>): Boolean =
        texts.any { PAYMENT_HINTS.containsMatchIn(it) }

    /**
     * 先按通知链路的规则找带符号/单位的金额；找不到再在**整节点**里找裸数字。
     *
     * 顺序很重要：带 `¥` 的写法更明确，优先采用，避免页面上先出现的数量（如"2 件"）被当成金额。
     */
    private fun amountOf(texts: List<String>, joined: String): Double? =
        NotificationParser.extractAmount(joined) ?: texts.firstNotNullOfOrNull { text ->
            text.takeIf { PLAIN_AMOUNT.matches(it) }
                ?.replace(",", "")
                ?.toDoubleOrNull()
                ?.takeIf { it > 0.0 }
        }

    /**
     * 猜商户名/对方昵称：取第一个长度合理、不含数字与金额符号、也不是按钮文案的短文本。
     *
     * 只需要“大致可读”，猜错也只是备注不准，不影响金额与统计，所以不引入更复杂的规则。
     */
    private fun merchantOf(texts: List<String>): String = texts.firstOrNull { text ->
        text.length in 2..20 &&
            !text.any { it.isDigit() } &&
            '¥' !in text &&
            '￥' !in text &&
            text !in UI_NOISE &&
            text !in SUCCESS_TITLES &&
            text !in INCOME_TITLES &&
            !PAY_CONTEXT.containsMatchIn(text)
    }.orEmpty()
}
