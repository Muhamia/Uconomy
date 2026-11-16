package com.uconomy.ui.common

import com.uconomy.data.model.Bill
import com.uconomy.data.model.Range
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val zone: ZoneId
    get() = ZoneId.systemDefault()

private val timeFormatter = DateTimeFormatter.ofPattern("HH:mm")
private val shortDateTimeFormatter = DateTimeFormatter.ofPattern("MM/dd HH:mm")
private val dateTimeFormatter = DateTimeFormatter.ofPattern("yyyy/MM/dd HH:mm")
private val monthDayFormatter = DateTimeFormatter.ofPattern("M月d日")
private val monthTitleFormatter = DateTimeFormatter.ofPattern("yyyy年M月")

/** 金额展示：千分位 + 两位小数，例如 `1,234.50`（不含货币符号）。 */
fun formatMoney(value: Double): String = String.format(Locale.CHINA, "%,.2f", value)

/**
 * 金额输入框的预填文本：去掉多余的尾随 0，`12.30` → `12.3`、`100.00` → `100`。
 *
 * 直接 `toString()` 会出现 `100.0`，用户还得手动删掉小数点，输入体验很差。
 */
fun formatMoneyForInput(value: Double): String =
    String.format(Locale.CHINA, "%.2f", value).trimEnd('0').trimEnd('.')

/** 自动记账来源的中文名；非通知来源返回 null。 */
fun appSourceLabel(appSource: String?): String? = when (appSource) {
    Bill.APP_SOURCE_WECHAT -> "微信"
    Bill.APP_SOURCE_ALIPAY -> "支付宝"
    else -> null
}

/** 金额展示：`¥1,234.50`，负数显示为 `-¥1,234.50`。 */
fun formatAmount(value: Double): String =
    if (value < 0.0) "-¥" + formatMoney(-value) else "¥" + formatMoney(value)

/** 带方向的金额：支出 `-¥12.00`，收入 `+¥12.00`。 */
fun formatSignedAmount(value: Double, isIncome: Boolean): String =
    (if (isIncome) "+" else "-") + "¥" + formatMoney(value)

/** 时间展示：`HH:mm`。 */
fun formatTime(millis: Long): String =
    timeFormatter.format(Instant.ofEpochMilli(millis).atZone(zone))

/** 跨天列表用：`11/13 12:30`，搜索结果为平铺列表、不带日期分组时用。 */
fun formatShortDateTime(millis: Long): String =
    shortDateTimeFormatter.format(Instant.ofEpochMilli(millis).atZone(zone))

/** 完整时间展示：`2026/11/13 12:30`，用于新增记账的时间选择。 */
fun formatDateTime(millis: Long): String =
    dateTimeFormatter.format(Instant.ofEpochMilli(millis).atZone(zone))

/** 某天 00:00 的毫秒时间戳。 */
fun startOfDay(date: LocalDate): Long = date.atStartOfDay(zone).toInstant().toEpochMilli()

fun startOfDay(millis: Long): Long = startOfDay(toLocalDate(millis))

fun toLocalDate(millis: Long): LocalDate = Instant.ofEpochMilli(millis).atZone(zone).toLocalDate()

/** 包含 [millis] 当天的闭开区间 `[当天 00:00, 次日 00:00)`。 */
fun dayRange(millis: Long): Range {
    val date = toLocalDate(millis)
    return Range(startOfDay(date), startOfDay(date.plusDays(1)))
}

/** 包含 [millis] 的自然月区间。 */
fun monthRange(millis: Long): Range {
    val month = YearMonth.from(toLocalDate(millis))
    return Range(startOfDay(month.atDay(1)), startOfDay(month.plusMonths(1).atDay(1)))
}

/** 最近 [days] 天（含今天）的区间，用于首页近 7 天折线图。 */
fun recentDaysRange(days: Int, nowMillis: Long = System.currentTimeMillis()): Range {
    val end = toLocalDate(nowMillis).plusDays(1)
    return Range(startOfDay(end.minusDays(days.toLong())), startOfDay(end))
}

/** 月份锚点平移，返回目标月 1 日 00:00。 */
fun shiftMonth(anchorMillis: Long, months: Long): Long {
    val month = YearMonth.from(toLocalDate(anchorMillis)).plusMonths(months)
    return startOfDay(month.atDay(1))
}

/** 月份标题：`2026年11月`。 */
fun formatMonthTitle(anchorMillis: Long): String =
    monthTitleFormatter.format(toLocalDate(anchorMillis))

/** 列表分组标题：今天/昨天 + 日期 + 星期。 */
fun formatDayHeader(millis: Long): String {
    val date = toLocalDate(millis)
    val today = LocalDate.now(zone)
    val label = when (date) {
        today -> "今天"
        today.minusDays(1) -> "昨天"
        else -> monthDayFormatter.format(date)
    }
    return "$label ${weekdayLabel(date)}"
}

fun weekdayLabel(date: LocalDate): String = when (date.dayOfWeek.value) {
    1 -> "周一"
    2 -> "周二"
    3 -> "周三"
    4 -> "周四"
    5 -> "周五"
    6 -> "周六"
    else -> "周日"
}

/** 折线图顶点的紧凑金额标签。 */
fun formatChartValue(value: Double): String =
    if (value >= 10_000) {
        String.format(Locale.CHINA, "%.1f万", value / 10_000)
    } else {
        String.format(Locale.CHINA, "%.0f", value)
    }

/**
 * 折线图单个数据点的金额标签：万元级用「万」缩写，其余保留必要的小数。
 *
 * 与 [formatChartValue] 的区别是不会把 `12.5` 四舍五入成 `13`，避免点位金额看起来失真。
 */
fun formatPointValue(value: Double): String =
    if (value >= 10_000) {
        String.format(Locale.CHINA, "%.1f万", value / 10_000)
    } else {
        formatMoneyForInput(value)
    }
