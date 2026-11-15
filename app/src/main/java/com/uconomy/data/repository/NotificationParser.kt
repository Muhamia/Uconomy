package com.uconomy.data.repository

import com.uconomy.data.model.Bill

/** 通知解析结果。纯数据，便于对每条规则单独写单测。 */
sealed interface NotificationParseResult {

    /** 非目标包名，或未命中任何交易关键字：不应落库。 */
    data object NotRelevant : NotificationParseResult

    /** 命中交易关键字，但金额/方向可确定，可以生成待分类账单。 */
    data class Parsed(
        val appSource: String,
        val amount: Double,
        val isIncome: Boolean,
        val note: String,
    ) : NotificationParseResult

    /** 命中交易关键字，但信息不足，进入「无法识别」列表等待用户补录。 */
    data class NeedsManual(
        val appSource: String,
        val reason: String,
    ) : NotificationParseResult

    /** 已知可忽略（退款/收益等），仅保留样本。 */
    data class Ignored(
        val appSource: String,
        val reason: String,
    ) : NotificationParseResult
}

/**
 * 微信/支付宝通知文本解析器（纯函数）。
 *
 * 设计原则：
 * - **只读文本，不依赖 Android API**，因此可以在普通 JVM 单测里穷举各类文案。
 * - **宁可漏记，不可错记**：金额或方向任一无法确定就返回 [NotificationParseResult.NeedsManual]，
 *   由用户在「无法识别」页补录，而不是猜一个数字写进账单。
 * - **关键字只做启发式初筛**，真实客户端文案会变；未命中的样本会保留在事件表里，
 *   后续按真实样本收紧规则，而不是在这里堆无穷无尽的分支。
 */
object NotificationParser {

    const val PACKAGE_WECHAT = "com.tencent.mm"
    const val PACKAGE_ALIPAY = "com.eg.android.AlipayGphone"

    /**
     * 出现在标题或正文任一位置，即视为「可能是一笔交易」。
     *
     * 这张表只决定「要不要继续看」，命中不了会被判 [NotificationParseResult.NotRelevant]
     * 直接丢弃、连「无法识别」列表都进不去，因此宁可宽一点：
     * `已支`/`已付` 是微信的简写文案，`代扣`/`扣费`/`缴费`/`充值` 是银行卡与生活缴费类支出，
     * 它们在账单上都是真实支出，漏一个就少一类支出场景。
     */
    private val TRANSACTION_KEYWORDS = Regex(
        "支付|付款|收款|到账|入账|转账|扣款|扣费|消费|支出|退款|退货|收益|利息|报销|提现" +
            "|已支|已付|代扣|缴费|缴纳|充值|购买|下单|结账|买单|免密|扫码",
    )

    /** 已知可忽略：不是真实的日常收支，记为收入会让结余失真。 */
    private val IGNORED_KEYWORDS = Regex("退款|退货|收益|利息|报销|提现")

    /**
     * 收入方向关键词。
     *
     * 「收款」必须排除「收款方」「收款人」：微信支付凭证的支出通知正文是
     * 「已支付¥12.00 / 收款方：XX超市」，那是**交易对手的标签**，不是方向。
     * 旧实现用 `收款` 裸匹配，于是支出通知里同时命中收支两侧，
     * 再被 [STRONG_INCOME_KEYWORDS] 的「收款」定成收入——用户看到的现象就是「支出记不上」。
     */
    private val INCOME_KEYWORDS = Regex("收款(?!方|人)|到账|入账|收到|转入|退回|返还|收入|红包")

    /**
     * 支出方向关键词。
     *
     * `已支` 是微信支付通知的真实简写（实测文案：「微信支付」/「已支￥0.01」）；
     * `转给`/`转账给`/`付给` 补上「转账」这类本身没有方向、只看介词才能定方向的写法，
     * 否则「转账给张三 12.00 元」会落到「无法识别」。
     */
    private val EXPENSE_KEYWORDS = Regex(
        "付款|支付|消费|扣款|扣费|支出|转出|转给|转账给|转账至|转至|付给|付至|已付|已支|代扣|缴费|充值",
    )

    /**
     * 收支两侧同时命中时，用更强的信号定方向。
     *
     * 同样不能裸写「收款」：这里一旦命中就返回 true（收入），
     * 而支出通知里恰好总有「收款方」，会把整笔支出翻成收入。
     * 只认完整的收入短语，命中不了就回落到 [EXPENSE_KEYWORDS] 的结果。
     */
    private val STRONG_INCOME_KEYWORDS = Regex("收款成功|已收款|收款到账|到账|入账|收到|转入")

    /** 形如「¥12.34」「RMB 12.34」「CNY 12.34」。 */
    private val AMOUNT_WITH_SYMBOL = Regex(
        """(?:[¥￥]|RMB|rmb|CNY|cny)\s*(\d{1,3}(?:,\d{3})*(?:\.\d{1,2})?|\d+(?:\.\d{1,2})?)""",
    )

    /** 形如「12.34元」。 */
    private val AMOUNT_WITH_YUAN = Regex(
        """(\d{1,3}(?:,\d{3})*(?:\.\d{1,2})?|\d+(?:\.\d{1,2})?)\s*元""",
    )

    /**
     * 金额候选前的上下文命中这些词时跳过：避免把「余额 1000 元」「尾号 1234」当成交易金额。
     */
    private val AMOUNT_CONTEXT_EXCLUSIONS = Regex("余额|剩余|可用|额度|限额|尾号|卡号")

    /**
     * 交易对手标签：`收款方`/`付款方`/`商户` 这类词含方向字却不表方向。
     *
     * 微信/支付宝的支付凭证正文固定带「收款方：XX超市」，
     * 若把它当成方向信号，一笔支出就会被判成收入。判定方向前统一摘掉。
     */
    private val PARTY_LABELS = Regex("收款方|收款人|付款方|付款人|商户名称|商户|商家|交易对方|对方账户")

    /** 包名 → 来源标识；非目标包名返回 null。 */
    fun appSourceOf(packageName: String): String? = when (packageName) {
        PACKAGE_WECHAT -> Bill.APP_SOURCE_WECHAT
        PACKAGE_ALIPAY -> Bill.APP_SOURCE_ALIPAY
        else -> null
    }

    fun parse(packageName: String, title: String, text: String): NotificationParseResult {
        val appSource = appSourceOf(packageName) ?: return NotificationParseResult.NotRelevant

        // 相关性用原始文本判断：「微信支付」这个应用名本身就含“支付”，
        // 若先删掉应用名会漏掉“微信支付凭证”这类只有标题没有金额的通知。
        if (!TRANSACTION_KEYWORDS.containsMatchIn("$title $text")) {
            return NotificationParseResult.NotRelevant
        }
        if (IGNORED_KEYWORDS.containsMatchIn("$title $text")) {
            return NotificationParseResult.Ignored(appSource, "退款/收益等已知可忽略类型")
        }

        // 金额可能只在标题里（部分版本支付宝为“支付成功 ¥12.34”），因此标题与正文一起找。
        val amount = extractAmount("$title $text")
            ?: return NotificationParseResult.NeedsManual(appSource, "未找到可确定的金额")

        // 方向只在「去掉应用名与交易对手标签」后的文本里判断：
        // 「微信支付」的“支付”是应用名，「收款方：XX」的“收款”是对手标签，都不是业务方向。
        val directionText = "$title $text"
            .replace("微信支付", " ")
            .replace("支付宝", " ")
            .replace(PARTY_LABELS, " ")
        val isIncome = detectDirection(directionText)
            ?: return NotificationParseResult.NeedsManual(appSource, "无法判断收支方向")

        return NotificationParseResult.Parsed(
            appSource = appSource,
            amount = amount,
            isIncome = isIncome,
            note = buildNote(text, title),
        )
    }

    /**
     * 从正文提取第一个可信金额。
     *
     * 按出现位置排序后逐个检查前缀上下文，跳过「余额/额度/尾号」等干扰项；
     * 不使用「取最后一个」之类的猜测，避免把“余额”当成本次交易金额。
     *
     * 可见性为 internal：解析规则的单测与未来的其它文本来源都复用同一套金额规则。
     */
    internal fun extractAmount(text: String): Double? {
        val candidates = buildList {
            AMOUNT_WITH_SYMBOL.findAll(text).forEach { add(it) }
            AMOUNT_WITH_YUAN.findAll(text).forEach { add(it) }
        }.sortedBy { it.range.first }

        for (candidate in candidates) {
            val prefixStart = (candidate.range.first - 6).coerceAtLeast(0)
            val prefix = text.substring(prefixStart, candidate.range.first)
            if (AMOUNT_CONTEXT_EXCLUSIONS.containsMatchIn(prefix)) continue

            val raw = candidate.groupValues[1].replace(",", "")
            val value = raw.toDoubleOrNull() ?: continue
            if (value > 0.0) return value
        }
        return null
    }

    private fun detectDirection(text: String): Boolean? {
        val income = INCOME_KEYWORDS.containsMatchIn(text)
        val expense = EXPENSE_KEYWORDS.containsMatchIn(text)
        return when {
            income && !expense -> true
            expense && !income -> false
            income && expense -> STRONG_INCOME_KEYWORDS.containsMatchIn(text)
            else -> null
        }
    }

    /** 备注用正文；正文为空时退化为标题。压缩空白并截断到账单允许的长度。 */
    private fun buildNote(text: String, title: String): String {
        val source = text.ifBlank { title }
        return source.replace(Regex("\\s+"), " ").trim().take(Bill.NOTE_MAX_LENGTH)
    }
}
