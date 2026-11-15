package com.uconomy.data.repository

import com.uconomy.data.model.Bill
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

/**
 * 账单关键字匹配（纯函数，不依赖 Room）。
 *
 * 设计要点：
 * - **一处规则**：账单页、首页以及未来的 AI / 导出都走这里，避免 UI 与 SQL 出现两套搜索口径。
 * - **金额与日期在 Kotlin 侧展开**：SQLite 的 `date()` 受时区与版本影响，`CAST(amount AS TEXT)`
 *   又只给出 `12.5` 这种形式；把金额/日期先展开成多种可读文本再做包含匹配，
 *   既符合用户直觉（输入 `1,234`、`11月13日` 都要能搜到），也可用纯 JVM 单测覆盖。
 * - **包含匹配、忽略大小写**：中文分类名、英文备注都适用；空关键字视为“不筛选”。
 */
object BillSearch {

    /** 用户输入里常见的装饰字符：货币符号、千分位逗号。匹配前统一去掉。 */
    private const val NOISE_CHARS = "¥￥,，"

    /**
     * [keyword] 是否命中账单的金额 / 日期 / 备注 / 分类。
     *
     * @param zone 账单时间转日期所用的时区，默认系统时区（与 Repository 保持一致）
     */
    fun matches(bill: Bill, keyword: String, zone: ZoneId = ZoneId.systemDefault()): Boolean {
        val needle = normalize(keyword)
        if (needle.isEmpty()) return true
        val date = Instant.ofEpochMilli(bill.time).atZone(zone).toLocalDate()
        return haystacks(bill, date).any { it.contains(needle, ignoreCase = true) }
    }

    /**
     * 去掉首尾空白与货币符号/千分位逗号，让 `¥1,234` 与 `1234` 等价。
     *
     * 内部空格要保留：备注里常见 `Coffee with Bob` 这种短语，去掉空格会让整句永远搜不到。
     */
    private fun normalize(keyword: String): String =
        keyword.trim().filterNot { it in NOISE_CHARS }

    /** 一条账单所有可被搜索的文本（金额与日期都展开成多种常见写法）。 */
    private fun haystacks(bill: Bill, date: LocalDate): List<String> = buildList {
        add(bill.category)
        add(bill.note)
        addAll(amountTexts(bill.amount))
        addAll(dateTexts(date))
    }

    /**
     * 金额的几种文本形式：`1234.50` / `1234.5` / `1,234.50`。
     *
     * 整数金额会额外得到 `1234`（[BigDecimal.stripTrailingZeros] + `toPlainString`），
     * 因此输入 `1234`、`1234.5`、`1,234` 都能命中同一笔账单。
     */
    private fun amountTexts(amount: Double): List<String> {
        val cents = BigDecimal.valueOf(amount).setScale(2, RoundingMode.HALF_UP)
        return listOf(
            cents.toPlainString(),
            cents.stripTrailingZeros().toPlainString(),
            String.format(Locale.CHINA, "%,.2f", amount),
        )
    }

    /**
     * 日期的几种文本形式：完整日期、年月、月日。
     *
     * 只保留“数字 + 分隔符”的组合，用户输入 `2026年11月`、`11/13`、`11月13日` 都能搜到。
     */
    private fun dateTexts(date: LocalDate): List<String> {
        val year = date.year
        val month = date.monthValue
        val day = date.dayOfMonth
        return listOf(
            "$year/${month.pad2()}/${day.pad2()}",
            "$year-${month.pad2()}-${day.pad2()}",
            "${year}年${month}月${day}日",
            "$year/${month.pad2()}",
            "$year-${month.pad2()}",
            "${year}年${month}月",
            "${month.pad2()}/${day.pad2()}",
            "${month.pad2()}-${day.pad2()}",
            "${month}月${day}日",
        )
    }

    private fun Int.pad2(): String = toString().padStart(2, '0')
}
