package com.uconomy.data.ai

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonArray
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * 暴露给模型的工具清单。
 *
 * 设计约束：
 * - 参数名与 OpenAI function calling 的 JSON Schema 一致，日期统一 `YYYY-MM-DD`，金额单位元；
 * - 只提供「能由 `LedgerRepository` 直接满足」的能力，不允许模型自己写查询；
 * - 写操作的工具名以 `propose_` 开头，语义是「生成待确认卡片」，**不是**落库；
 * - `write_memory` 是唯一直接生效的工具：它不碰账目，最坏情况只是记错一句话。
 *
 * 工具描述会占用 system 上下文，因此每条都写清楚「什么时候用」而不是只写字段含义。
 */
internal object ToolRegistry {

    const val LIST_BILLS = "list_bills"
    const val SUMMARIZE = "summarize"
    const val CATEGORY_BREAKDOWN = "category_breakdown"
    const val TREND = "trend"
    const val SEARCH_BILLS = "search_bills"
    const val LIST_CATEGORIES = "list_categories"
    const val SPENDING_HABITS = "spending_habits"
    const val GET_SETTINGS = "get_settings"
    const val PROPOSE_SETTING = "propose_setting"
    const val PROPOSE_ADD_BILL = "propose_add_bill"
    const val PROPOSE_UPDATE_BILL = "propose_update_bill"
    const val PROPOSE_DELETE_BILL = "propose_delete_bill"
    const val WRITE_MEMORY = "write_memory"

    val specs: List<ToolSpec> = listOf(
        ToolSpec(
            function = FunctionSpec(
                name = LIST_BILLS,
                description = "查询指定日期区间内的账单明细。适合需要逐条查看（如归因、找出某笔消费）时使用。" +
                    "一次最多返回 $MAX_LIST_BILLS 条；结果被截断时请缩小日期范围或改用统计类工具。",
                parameters = objectSchema(
                    properties = mapOf(
                        "from" to stringProperty("起始日期（含），格式 YYYY-MM-DD"),
                        "to" to stringProperty("结束日期（含），格式 YYYY-MM-DD"),
                        "category" to stringProperty("可选：只查该分类，必须与账本中的分类名完全一致"),
                        "is_income" to booleanProperty("可选：true 只查收入，false 只查支出；不传表示全部"),
                    ),
                    required = listOf("from", "to"),
                ),
            ),
        ),
        ToolSpec(
            function = FunctionSpec(
                name = SUMMARIZE,
                description = "汇总某个日期区间的收入、支出与结余。" +
                    "回答「这个月花了多少」「上周结余多少」时优先用它，不要自己累加明细。",
                parameters = rangeSchema(),
            ),
        ),
        ToolSpec(
            function = FunctionSpec(
                name = CATEGORY_BREAKDOWN,
                description = "按分类汇总区间内的金额，返回金额降序的分类列表与占比。" +
                    "回答「钱花在哪了」「哪类支出最多」时使用。",
                parameters = objectSchema(
                    properties = mapOf(
                        "from" to stringProperty("起始日期（含），格式 YYYY-MM-DD"),
                        "to" to stringProperty("结束日期（含），格式 YYYY-MM-DD"),
                        "is_income" to booleanProperty("true 统计收入分类，false（默认）统计支出分类"),
                    ),
                    required = listOf("from", "to"),
                ),
            ),
        ),
        ToolSpec(
            function = FunctionSpec(
                name = TREND,
                description = "按日/周/月分桶返回收支趋势，适合回答「最近花销是不是越来越多」。",
                parameters = objectSchema(
                    properties = mapOf(
                        "from" to stringProperty("起始日期（含），格式 YYYY-MM-DD"),
                        "to" to stringProperty("结束日期（含），格式 YYYY-MM-DD"),
                        "granularity" to enumProperty(
                            "分桶粒度，默认 day",
                            listOf("day", "week", "month"),
                        ),
                    ),
                    required = listOf("from", "to"),
                ),
            ),
        ),
        ToolSpec(
            function = FunctionSpec(
                name = SEARCH_BILLS,
                description = "用关键字搜索备注、分类、金额或日期。用户说「上周那笔咖啡」这类模糊描述时使用。",
                parameters = objectSchema(
                    properties = mapOf(
                        "keyword" to stringProperty("关键字，例如「咖啡」「打车」「128」"),
                        "from" to stringProperty("起始日期（含），格式 YYYY-MM-DD"),
                        "to" to stringProperty("结束日期（含），格式 YYYY-MM-DD"),
                        "limit" to integerProperty("可选：最多返回几条，默认 20，上限 50"),
                    ),
                    required = listOf("keyword", "from", "to"),
                ),
            ),
        ),
        ToolSpec(
            function = FunctionSpec(
                name = LIST_CATEGORIES,
                description = "列出账本里现有的分类（含图标）。新增/修改账目前不确定分类名时先调用它。",
                parameters = objectSchema(
                    properties = mapOf(
                        "is_income" to booleanProperty("true 列收入分类，false 列支出分类；不传表示两者都列"),
                    ),
                    required = emptyList(),
                ),
            ),
        ),
        ToolSpec(
            function = FunctionSpec(
                name = SPENDING_HABITS,
                description = "返回系统算出的消费习惯（哪些分类几乎每天都有、平均每天几笔）。" +
                    "回答「我的消费习惯」「是不是漏记了」时使用；数据不足 7 天会返回 has_enough_data=false。",
                parameters = objectSchema(
                    properties = mapOf(
                        "days" to integerProperty("可选：统计窗口天数，默认 14，范围 7–90"),
                    ),
                    required = emptyList(),
                ),
            ),
        ),
        ToolSpec(
            function = FunctionSpec(
                name = GET_SETTINGS,
                description = "读取应用当前设置（开关、启动页、提醒时间、模型与 Key 是否已配置）" +
                    "以及可修改项清单。用户问「我现在开了什么」「怎么设置」时先调用它，" +
                    "按真实值回答，不要猜测。",
                parameters = objectSchema(
                    properties = emptyMap(),
                    required = emptyList(),
                ),
            ),
        ),
        ToolSpec(
            function = FunctionSpec(
                name = PROPOSE_SETTING,
                description = "准备修改一个设置项，会生成待用户确认的卡片；用户点确认后才真正生效。" +
                    "只支持 get_settings 返回的可修改项。key 与 value 必须严格按清单填写；" +
                    "API Key、通知使用权、隐私同意、分类管理不能代改，只能引导用户。",
                parameters = objectSchema(
                    properties = mapOf(
                        "key" to enumProperty(
                            "要修改的设置项，必须取自 get_settings 的 editable_keys",
                            SettingsGuide.settings.map { it.key },
                        ),
                        "value" to stringProperty(
                            "新值：开关用 true / false；启动页用 home / chat；提醒时间用 HH:mm（如 20:00）",
                        ),
                        "reason" to stringProperty("可选：一句话说明为什么要改，会显示在确认卡片上"),
                    ),
                    required = listOf("key", "value"),
                ),
            ),
        ),
        ToolSpec(
            function = FunctionSpec(
                name = PROPOSE_ADD_BILL,
                description = "准备新增一条账单，但不会直接写入：会生成一张待用户确认的卡片。" +
                    "用户说「记一笔」「昨天吃饭 50」「AA 后我付 134」时调用。" +
                    "AA/分摊必须先自行算好用户实际承担金额再传 amount。",
                parameters = objectSchema(
                    properties = mapOf(
                        "amount" to numberProperty("金额（元，正数）。AA 场景传分摊后的金额"),
                        "category" to stringProperty("分类名，必须从系统提供的分类清单中选择"),
                        "is_income" to booleanProperty("true 表示收入，false 表示支出"),
                        "date" to stringProperty("交易日期，格式 YYYY-MM-DD；不传表示今天"),
                        "time" to stringProperty("可选：交易时刻，格式 HH:mm；不传时今天用当前时刻、历史日期用 12:00"),
                        "note" to stringProperty("可选备注，最多 200 字"),
                    ),
                    required = listOf("amount", "category", "is_income"),
                ),
            ),
        ),
        ToolSpec(
            function = FunctionSpec(
                name = PROPOSE_UPDATE_BILL,
                description = "准备修改一条已有账单，会生成待确认卡片。只能改金额/分类/时间/备注，不能改收支方向。" +
                    "不确定账单 id 时先调用 list_bills 或 search_bills。",
                parameters = objectSchema(
                    properties = mapOf(
                        "bill_id" to integerProperty("要修改的账单 id（来自 list_bills / search_bills）"),
                        "amount" to numberProperty("可选：新金额（元）"),
                        "category" to stringProperty("可选：新分类名，必须存在于账本中"),
                        "date" to stringProperty("可选：新日期 YYYY-MM-DD"),
                        "time" to stringProperty("可选：新时刻 HH:mm，需与 date 一起使用"),
                        "note" to stringProperty("可选：新备注，最多 200 字"),
                    ),
                    required = listOf("bill_id"),
                ),
            ),
        ),
        ToolSpec(
            function = FunctionSpec(
                name = PROPOSE_DELETE_BILL,
                description = "准备删除一条账单，会生成红色卡片并需要用户二次确认。" +
                    "不确定 id 时先调用 list_bills 或 search_bills，绝不猜测。",
                parameters = objectSchema(
                    properties = mapOf(
                        "bill_id" to integerProperty("要删除的账单 id"),
                    ),
                    required = listOf("bill_id"),
                ),
            ),
        ),
        ToolSpec(
            function = FunctionSpec(
                name = WRITE_MEMORY,
                description = "把「长期有效、且无法从账单推算」的信息写进记忆，例如预算目标、房租、" +
                    "「别推荐拼多多」、「我在减肥」。整文件覆盖，请保留已有条目并合并新信息。" +
                    "消费习惯不要写进来（系统会实时计算）。",
                parameters = objectSchema(
                    properties = mapOf(
                        "content" to stringProperty("完整的记忆内容（markdown），最多 4KB"),
                    ),
                    required = listOf("content"),
                ),
            ),
        ),
    )

    /** 单次 list_bills / search_bills 的返回上限，避免把几百条明细塞进上下文。 */
    const val MAX_LIST_BILLS = 50

    private fun rangeSchema(): JsonObject = objectSchema(
        properties = mapOf(
            "from" to stringProperty("起始日期（含），格式 YYYY-MM-DD"),
            "to" to stringProperty("结束日期（含），格式 YYYY-MM-DD"),
        ),
        required = listOf("from", "to"),
    )

    private fun objectSchema(
        properties: Map<String, JsonObject>,
        required: List<String>,
    ): JsonObject = buildJsonObject {
        put("type", "object")
        put("properties", buildJsonObject { properties.forEach { (key, value) -> put(key, value) } })
        put("required", buildJsonArray { required.forEach { add(it) } })
        // 关掉 additionalProperties，部分厂商会据此拒绝模型编造字段。
        put("additionalProperties", false)
    }

    private fun stringProperty(description: String): JsonObject = buildJsonObject {
        put("type", "string")
        put("description", description)
    }

    private fun numberProperty(description: String): JsonObject = buildJsonObject {
        put("type", "number")
        put("description", description)
    }

    private fun integerProperty(description: String): JsonObject = buildJsonObject {
        put("type", "integer")
        put("description", description)
    }

    private fun booleanProperty(description: String): JsonObject = buildJsonObject {
        put("type", "boolean")
        put("description", description)
    }

    private fun enumProperty(description: String, values: List<String>): JsonObject = buildJsonObject {
        put("type", "string")
        put("description", description)
        put("enum", buildJsonArray { values.forEach { add(it) } })
    }
}
