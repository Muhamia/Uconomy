package com.uconomy.data.ai

import com.uconomy.data.model.Bill
import com.uconomy.data.model.Granularity
import com.uconomy.data.model.Money
import com.uconomy.data.model.PendingAction
import com.uconomy.data.model.Range
import com.uconomy.data.model.UconomyException
import com.uconomy.data.repository.LedgerRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

/** 工具执行结果。写工具带出待确认卡片，读工具只带文本。 */
sealed interface ToolOutcome {
    /** 回填给模型的 tool 消息内容（JSON 字符串）。 */
    val content: String

    data class Read(override val content: String) : ToolOutcome

    data class Write(override val content: String, val action: PendingAction) : ToolOutcome

    data class Error(override val content: String) : ToolOutcome
}

/**
 * 执行模型发起的工具调用。
 *
 * 两条边界：
 * 1. 读工具直接查 Repository；
 * 2. 写账工具**只产出** [PendingAction]，绝不落库——落库发生在用户点确认之后，
 *    由 `AiRepository.confirmAction` 统一做。
 *
 * `write_memory` 是例外：它只写记忆文件，不碰账目，可以直接生效。
 * `get_settings` 只读；`propose_setting` 与写账工具一样只产出卡片，确认后才真正写设置。
 *
 * 所有可预期错误都转成 `{"error": "..."}` 的 tool 结果回给模型，让它自己纠正或道歉；
 * 只有协程取消会继续向上抛。
 */
class ToolExecutor(
    private val repository: LedgerRepository,
    private val memory: AiMemory? = null,
    private val zone: ZoneId = ZoneId.systemDefault(),
    private val now: () -> Long = { System.currentTimeMillis() },
    private val settings: SettingsGateway? = null,
) {

    private val habitAnalyzer = HabitAnalyzer(zone)

    suspend fun execute(name: String, argumentsJson: String): ToolOutcome = try {
        val args = parseArguments(argumentsJson)
        when (name) {
            ToolRegistry.LIST_BILLS -> listBills(args)
            ToolRegistry.SUMMARIZE -> summarize(args)
            ToolRegistry.CATEGORY_BREAKDOWN -> categoryBreakdown(args)
            ToolRegistry.TREND -> trend(args)
            ToolRegistry.SEARCH_BILLS -> searchBills(args)
            ToolRegistry.LIST_CATEGORIES -> listCategories(args)
            ToolRegistry.SPENDING_HABITS -> spendingHabits(args)
            ToolRegistry.GET_SETTINGS -> getSettings()
            ToolRegistry.PROPOSE_SETTING -> proposeSetting(args)
            ToolRegistry.PROPOSE_ADD_BILL -> proposeAddBill(args)
            ToolRegistry.PROPOSE_UPDATE_BILL -> proposeUpdateBill(args)
            ToolRegistry.PROPOSE_DELETE_BILL -> proposeDeleteBill(args)
            ToolRegistry.WRITE_MEMORY -> writeMemory(args)
            else -> ToolOutcome.Error(errorJson("未知工具：$name"))
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: ToolArgumentException) {
        ToolOutcome.Error(errorJson(e.message ?: "参数不合法"))
    } catch (e: UconomyException) {
        ToolOutcome.Error(errorJson(e.message ?: "操作失败"))
    } catch (e: Exception) {
        ToolOutcome.Error(errorJson("工具执行失败：${e.message ?: e.javaClass.simpleName}"))
    }

    // ---- 读：明细 ----

    private suspend fun listBills(args: JsonObject): ToolOutcome {
        val range = args.requireRange()
        val category = args.stringOrNull("category")?.trim()?.takeIf { it.isNotEmpty() }
        val isIncome = args.booleanOrNull("is_income")

        val matched = repository.billsBetween(range).first()
            .filter { category == null || it.category == category }
            .filter { isIncome == null || it.isIncome == isIncome }

        return ToolOutcome.Read(billsJson(matched))
    }

    private fun billsJson(bills: List<Bill>): String {
        val truncated = bills.size > ToolRegistry.MAX_LIST_BILLS
        val shown = bills.take(ToolRegistry.MAX_LIST_BILLS)
        return buildJsonObject {
            put("count", bills.size)
            put("truncated", truncated)
            put("bills", buildJsonArray { shown.forEach { add(billJson(it)) } })
            if (truncated) {
                put(
                    "hint",
                    "结果超过 ${ToolRegistry.MAX_LIST_BILLS} 条，只返回最近的这些；" +
                        "请缩小日期范围，或改用 summarize / category_breakdown。",
                )
            }
        }.toString()
    }

    private fun billJson(bill: Bill): JsonObject {
        val zoned = Instant.ofEpochMilli(bill.time).atZone(zone)
        return buildJsonObject {
            put("id", bill.id)
            put("date", zoned.toLocalDate().toString())
            put("time", zoned.toLocalTime().format(TIME_FORMAT))
            put("amount", bill.amount)
            put("category", bill.category)
            put("is_income", bill.isIncome)
            put("note", bill.note)
            put("source", bill.source)
        }
    }

    // ---- 读：统计 ----

    private suspend fun summarize(args: JsonObject): ToolOutcome {
        val range = args.requireRange()
        val summary = repository.summary(range)
        val payload = buildJsonObject {
            put("from", localDate(range.start).toString())
            put("to", localDate(range.end - 1).toString())
            put("income", summary.income)
            put("expense", summary.expense)
            put("balance", summary.balance)
        }
        return ToolOutcome.Read(payload.toString())
    }

    private suspend fun categoryBreakdown(args: JsonObject): ToolOutcome {
        val range = args.requireRange()
        val isIncome = args.booleanOrNull("is_income") ?: false
        val breakdown = repository.categoryAmount(range, isIncome)
        val total = breakdown.values.sum()

        val payload = buildJsonObject {
            put("is_income", isIncome)
            put("total", total)
            put(
                "categories",
                buildJsonArray {
                    breakdown.forEach { (category, amount) ->
                        add(
                            buildJsonObject {
                                put("category", category)
                                put("amount", amount)
                                put("ratio", if (total > 0) amount / total else 0.0)
                            },
                        )
                    }
                },
            )
        }
        return ToolOutcome.Read(payload.toString())
    }

    private suspend fun trend(args: JsonObject): ToolOutcome {
        val range = args.requireRange()
        val granularity = when (args.stringOrNull("granularity")?.trim()?.lowercase()) {
            "week" -> Granularity.WEEK
            "month" -> Granularity.MONTH
            else -> Granularity.DAY
        }
        val points = repository.trend(range, granularity)

        val payload = buildJsonObject {
            put("granularity", granularity.name.lowercase())
            put(
                "points",
                buildJsonArray {
                    points.forEach { point ->
                        add(
                            buildJsonObject {
                                put("start", localDate(point.periodStart).toString())
                                put("income", point.income)
                                put("expense", point.expense)
                            },
                        )
                    }
                },
            )
        }
        return ToolOutcome.Read(payload.toString())
    }

    private suspend fun searchBills(args: JsonObject): ToolOutcome {
        val range = args.requireRange()
        val keyword = args.requireString("keyword")
        val limit = (args.intOrNull("limit") ?: DEFAULT_SEARCH_LIMIT)
            .coerceIn(1, ToolRegistry.MAX_LIST_BILLS)

        val all = repository.searchBills(range, keyword).first()
        return ToolOutcome.Read(billsJson(all.take(limit)))
    }

    private suspend fun listCategories(args: JsonObject): ToolOutcome {
        val isIncome = args.booleanOrNull("is_income")
        val categories = buildList {
            if (isIncome == null || isIncome == false) addAll(repository.categories(false).first())
            if (isIncome == null || isIncome == true) addAll(repository.categories(true).first())
        }
        val payload = buildJsonObject {
            put(
                "categories",
                buildJsonArray {
                    categories.forEach { category ->
                        add(
                            buildJsonObject {
                                put("name", category.name)
                                put("emoji", category.emoji)
                                put("is_income", category.isIncome)
                            },
                        )
                    }
                },
            )
        }
        return ToolOutcome.Read(payload.toString())
    }

    private suspend fun spendingHabits(args: JsonObject): ToolOutcome {
        val days = (args.intOrNull("days") ?: HabitAnalyzer.DEFAULT_WINDOW_DAYS)
            .coerceIn(HabitAnalyzer.MIN_WINDOW_DAYS, HabitAnalyzer.MAX_WINDOW_DAYS)
        val today = today()
        val start = today.minusDays((days - 1).toLong())
        val range = Range(
            start.atStartOfDay(zone).toInstant().toEpochMilli(),
            today.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli(),
        )
        val profile = habitAnalyzer.analyze(repository.billsBetween(range).first(), today, days)

        val payload = buildJsonObject {
            put("window_days", profile.windowDays)
            put("days_with_records", profile.daysWithRecords)
            put("has_enough_data", profile.hasEnoughData)
            put(
                "habits",
                buildJsonArray {
                    profile.habits.forEach { habit ->
                        add(
                            buildJsonObject {
                                put("category", habit.category)
                                put("days_present", habit.daysPresent)
                                put("total_count", habit.totalCount)
                                put("average_per_day", habit.averagePerDay)
                            },
                        )
                    }
                },
            )
        }
        return ToolOutcome.Read(payload.toString())
    }

    // ---- 设置 ----

    /**
     * 读设置：返回当前值与可修改清单。
     *
     * 让模型先查再答，避免它用「大概是开着的」这种猜测回答设置问题。
     */
    private fun getSettings(): ToolOutcome {
        val gateway = settings
            ?: throw ToolArgumentException("设置功能不可用（未注入 SettingsGateway）")
        val snapshot = gateway.snapshot()

        val payload = buildJsonObject {
            put(
                "current",
                buildJsonObject {
                    SettingsGuide.settings.forEach { spec ->
                        val raw = snapshot[spec.key].orEmpty()
                        put(
                            spec.key,
                            buildJsonObject {
                                put("label", spec.label)
                                put("value", raw)
                                put("display", SettingsGuide.displayValue(spec.key, raw))
                                put("page", spec.target)
                            },
                        )
                    }
                    SettingsGuide.readOnlySettings.forEach { spec ->
                        val raw = snapshot[spec.key].orEmpty()
                        put(
                            spec.key,
                            buildJsonObject {
                                put("label", spec.label)
                                put("value", raw)
                                put("display", SettingsGuide.displayValue(spec.key, raw))
                                put("page", spec.target)
                                put("editable", false)
                            },
                        )
                    }
                },
            )
            put("editable_keys", buildJsonArray { SettingsGuide.settings.forEach { add(it.key) } })
            put(
                "not_editable",
                "API Key、通知使用权、隐私同意、分类管理只能由用户自己在界面上操作",
            )
            put("hint", "要修改设置请调用 propose_setting，用户确认卡片后才生效。")
        }
        return ToolOutcome.Read(payload.toString())
    }

    /**
     * 准备改设置：与写账工具一致，只产出卡片。
     *
     * 值先按 [SettingsGuide.normalize] 收敛，非法值直接作为工具错误回给模型；
     * 目标值等于当前值时不出卡片，避免「确认了一张没有任何变化的卡片」。
     */
    private fun proposeSetting(args: JsonObject): ToolOutcome {
        val gateway = settings
            ?: throw ToolArgumentException("设置功能不可用（未注入 SettingsGateway）")
        val key = args.requireString("key").trim()
        val spec = SettingsGuide.specOf(key)
            ?: throw ToolArgumentException(
                "不支持修改设置项「$key」。可修改：" +
                    SettingsGuide.settings.joinToString("、") { it.key },
            )
        val normalized = SettingsGuide.normalize(spec, args.requireString("value")).getOrElse {
            throw ToolArgumentException(it.message ?: "设置值不合法")
        }
        val current = gateway.snapshot()[spec.key].orEmpty()
        if (current == normalized) {
            val payload = buildJsonObject {
                put("status", "unchanged")
                put(
                    "message",
                    "${spec.label}当前已经是「${SettingsGuide.displayValue(spec.key, normalized)}」，无需修改。",
                )
            }
            return ToolOutcome.Read(payload.toString())
        }

        val reason = args.stringOrNull("reason")?.trim().orEmpty()
        val action = PendingAction(
            type = PendingAction.TYPE_SETTING,
            settingKey = spec.key,
            settingValue = normalized,
            note = reason,
        )
        val payload = buildJsonObject {
            put("status", "pending_confirmation")
            put(
                "message",
                buildString {
                    append("已生成设置变更卡片，用户点确认后才会生效。")
                    if (spec.note.isNotBlank()) append(spec.note)
                },
            )
            put(
                "preview",
                buildJsonObject {
                    put("key", spec.key)
                    put("label", spec.label)
                    put("from", SettingsGuide.displayValue(spec.key, current))
                    put("to", SettingsGuide.displayValue(spec.key, normalized))
                },
            )
        }
        return ToolOutcome.Write(payload.toString(), action)
    }

    // ---- 写：卡片 ----

    private suspend fun proposeAddBill(args: JsonObject): ToolOutcome {
        val rawAmount = args.requireDouble("amount")
        if (!Money.isPositiveAfterRounding(rawAmount)) {
            throw ToolArgumentException("金额必须大于 0，收到 $rawAmount")
        }
        val isIncome = args.requireBoolean("is_income")
        val category = args.requireString("category").trim()
        ensureCategoryExists(category, isIncome)

        val note = args.readNote()
        val date = args.stringOrNull("date")?.trim()?.takeIf { it.isNotEmpty() }
            ?.let { parseDate(it, "date") }
            ?: today()
        val timeText = args.stringOrNull("time")?.trim()?.takeIf { it.isNotEmpty() }

        val action = PendingAction(
            type = PendingAction.TYPE_ADD,
            billId = null,
            amount = Money.roundToCents(rawAmount),
            category = category,
            time = resolveTime(date, timeText),
            isIncome = isIncome,
            note = note,
        )
        return writeOutcome(action, "已生成待用户确认的卡片。只有用户点确认后才会真正记账。")
    }

    private suspend fun proposeUpdateBill(args: JsonObject): ToolOutcome {
        val billId = args.requireLong("bill_id")
        val existing = repository.billById(billId)
            ?: throw ToolArgumentException("账单 #$billId 不存在，请先用 list_bills 确认 id")

        val amount = args.doubleOrNull("amount")?.let { raw ->
            if (!Money.isPositiveAfterRounding(raw)) {
                throw ToolArgumentException("金额必须大于 0，收到 $raw")
            }
            Money.roundToCents(raw)
        }
        val category = args.stringOrNull("category")?.trim()?.takeIf { it.isNotEmpty() }
        category?.let { ensureCategoryExists(it, existing.isIncome) }

        val date = args.stringOrNull("date")?.trim()?.takeIf { it.isNotEmpty() }
            ?.let { parseDate(it, "date") }
        val timeText = args.stringOrNull("time")?.trim()?.takeIf { it.isNotEmpty() }
        val note = args.stringOrNull("note")?.trim()

        if (amount == null && category == null && date == null && note == null) {
            throw ToolArgumentException("没有提供任何要修改的字段（amount / category / date / note）")
        }

        val action = PendingAction(
            type = PendingAction.TYPE_UPDATE,
            billId = billId,
            amount = amount ?: existing.amount,
            category = category ?: existing.category,
            time = date?.let { resolveTime(it, timeText) } ?: existing.time,
            isIncome = existing.isIncome,
            note = note ?: existing.note,
        )
        return writeOutcome(action, "已生成修改卡片。请让用户核对新旧内容后再确认。")
    }

    private suspend fun proposeDeleteBill(args: JsonObject): ToolOutcome {
        val billId = args.requireLong("bill_id")
        val existing = repository.billById(billId)
            ?: throw ToolArgumentException("账单 #$billId 不存在，请先用 list_bills 确认 id")

        val action = PendingAction(
            type = PendingAction.TYPE_DELETE,
            billId = billId,
            amount = existing.amount,
            category = existing.category,
            time = existing.time,
            isIncome = existing.isIncome,
            note = existing.note,
        )
        return writeOutcome(action, "已生成删除卡片。用户必须在卡片上二次确认后才会真正删除。")
    }

    private fun writeOutcome(action: PendingAction, message: String): ToolOutcome.Write {
        val payload = buildJsonObject {
            put("status", "pending_confirmation")
            put("message", message)
            put("preview", actionJson(action))
        }
        return ToolOutcome.Write(payload.toString(), action)
    }

    private fun actionJson(action: PendingAction): JsonObject = buildJsonObject {
        put("type", action.type)
        action.billId?.let { put("bill_id", it) }
        action.amount?.let { put("amount", it) }
        action.category?.let { put("category", it) }
        action.isIncome?.let { put("is_income", it) }
        action.time?.let { millis ->
            val zoned = Instant.ofEpochMilli(millis).atZone(zone)
            put("date", zoned.toLocalDate().toString())
            put("time", zoned.toLocalTime().format(TIME_FORMAT))
        }
        put("note", action.note)
        if (action.isSetting) {
            val key = action.settingKey.orEmpty()
            val value = action.settingValue.orEmpty()
            put("key", key)
            put("label", SettingsGuide.labelOf(key))
            put("value", value)
            put("display", SettingsGuide.displayValue(key, value))
        }
    }

    // ---- 记忆 ----

    private fun writeMemory(args: JsonObject): ToolOutcome {
        val store = memory
            ?: throw ToolArgumentException("记忆功能不可用（未注入 MemoryStore）")
        val content = args.requireString("content")
        val result = store.write(content)
        if (result.isFailure) {
            throw ToolArgumentException(result.exceptionOrNull()?.message ?: "写入记忆失败")
        }
        val payload = buildJsonObject {
            put("status", "saved")
            put("bytes", content.trim().toByteArray(Charsets.UTF_8).size)
            put("message", "已写入长期记忆。请在回答里用一句话告诉用户记住了什么。")
        }
        return ToolOutcome.Read(payload.toString())
    }

    // ---- 参数与日期工具 ----

    private fun parseArguments(json: String): JsonObject =
        runCatching {
            chatJson.parseToJsonElement(json.ifBlank { "{}" }).jsonObject
        }.getOrElse {
            throw ToolArgumentException("参数必须是合法 JSON 对象")
        }

    private fun JsonObject.requireRange(): Range {
        val from = parseDate(requireString("from"), "from")
        val to = parseDate(requireString("to"), "to")
        return dateRange(from, to)
    }

    private fun parseDate(text: String, field: String): LocalDate =
        runCatching { LocalDate.parse(text) }.getOrElse {
            throw ToolArgumentException("$field 必须是 YYYY-MM-DD 格式，收到：$text")
        }

    private fun dateRange(from: LocalDate, to: LocalDate): Range {
        if (to.isBefore(from)) {
            throw ToolArgumentException("结束日期不能早于起始日期（$from → $to）")
        }
        if (ChronoUnit.DAYS.between(from, to) > MAX_RANGE_DAYS) {
            throw ToolArgumentException("一次最多查询 $MAX_RANGE_DAYS 天，请缩小范围")
        }
        val start = from.atStartOfDay(zone).toInstant().toEpochMilli()
        // Range 左闭右开：to 当天也要包含，所以结束点是 to + 1 天的零点。
        val end = to.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        return Range(start, end)
    }

    private fun today(): LocalDate = localDate(now())

    private fun localDate(millis: Long): LocalDate =
        Instant.ofEpochMilli(millis).atZone(zone).toLocalDate()

    /**
     * 交易时刻的默认值：
     * - 给了 `HH:mm` 就用它；
     * - 今天且没给时刻 → 用当前时刻（用户说「刚吃了个饭」时最贴近）；
     * - 历史/未来日期且没给时刻 → 用当天 12:00（避免落在零点边界上）。
     */
    private fun resolveTime(date: LocalDate, timeText: String?): Long {
        if (timeText != null) {
            val localTime = runCatching { LocalTime.parse(timeText) }.getOrElse {
                throw ToolArgumentException("time 必须是 HH:mm 格式，收到：$timeText")
            }
            return date.atTime(localTime).atZone(zone).toInstant().toEpochMilli()
        }
        return if (date == today()) {
            now()
        } else {
            date.atTime(DEFAULT_HOUR, 0).atZone(zone).toInstant().toEpochMilli()
        }
    }

    private suspend fun ensureCategoryExists(category: String, isIncome: Boolean) {
        val available = repository.categories(isIncome).first().map { it.name }
        if (category !in available) {
            throw ToolArgumentException(
                "分类「$category」不存在（${if (isIncome) "收入" else "支出"}）。" +
                    "可用分类：${available.joinToString("、")}。请从中选择。",
            )
        }
    }

    private fun JsonObject.readNote(): String {
        val note = stringOrNull("note")?.trim().orEmpty()
        if (note.length > Bill.NOTE_MAX_LENGTH) {
            throw ToolArgumentException(
                "备注最多 ${Bill.NOTE_MAX_LENGTH} 字，当前 ${note.length} 字，请精简后再提交",
            )
        }
        return note
    }

    private fun errorJson(message: String): String =
        buildJsonObject { put("error", message) }.toString()

    private fun JsonObject.stringOrNull(key: String): String? =
        this[key]?.jsonPrimitive?.contentOrNull

    private fun JsonObject.booleanOrNull(key: String): Boolean? =
        this[key]?.jsonPrimitive?.booleanOrNull

    private fun JsonObject.intOrNull(key: String): Int? =
        this[key]?.jsonPrimitive?.intOrNull

    private fun JsonObject.doubleOrNull(key: String): Double? =
        this[key]?.jsonPrimitive?.doubleOrNull

    private fun JsonObject.longOrNull(key: String): Long? =
        this[key]?.jsonPrimitive?.longOrNull

    private fun JsonObject.requireString(key: String): String =
        stringOrNull(key)?.takeIf { it.isNotBlank() }
            ?: throw ToolArgumentException("缺少参数 $key")

    private fun JsonObject.requireDouble(key: String): Double =
        doubleOrNull(key) ?: throw ToolArgumentException("参数 $key 必须是数字")

    private fun JsonObject.requireLong(key: String): Long =
        longOrNull(key) ?: throw ToolArgumentException("参数 $key 必须是整数")

    private fun JsonObject.requireBoolean(key: String): Boolean =
        booleanOrNull(key) ?: throw ToolArgumentException("参数 $key 必须是布尔值")

    private class ToolArgumentException(message: String) : Exception(message)

    private companion object {
        val TIME_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")
        const val MAX_RANGE_DAYS = 366L
        const val DEFAULT_HOUR = 12
        const val DEFAULT_SEARCH_LIMIT = 20
    }
}
