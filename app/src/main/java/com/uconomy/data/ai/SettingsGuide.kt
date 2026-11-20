package com.uconomy.data.ai

/**
 * 应用设置的「知识库 + 可代改清单」。
 *
 * 为什么单独放一份：设置项散落在三个 Composable 里，直接改文案很容易漏；
 * 这里把「有哪些设置、在哪里、能改什么值」收敛成纯 Kotlin 常量，
 * 既注入 system prompt，也被设置工具、确认卡片与跳转按钮共用。
 *
 * 本文件不依赖 Android，可在 JVM 上直接断言目录内容与标记解析。
 */
object SettingsGuide {

    /** 回答末尾的跳转标记前缀，UI 解析后换成按钮并从正文移除。 */
    const val JUMP_PREFIX = "[[设置页:"

    /** 设置页跳转目标。键必须与 [SETTINGS_KB] 中写的一致，UI 负责映射到路由。 */
    object Target {
        const val SETTINGS = "settings"
        const val AUTO_RECORD = "auto_record"
        const val AI = "ai"
        const val AI_CONFIG = "ai_config"
        const val AI_MEMORY = "ai_memory"
        const val CATEGORIES = "categories"
        const val ABOUT = "about"
        const val FAQ = "faq"

        val ALL = setOf(
            SETTINGS,
            AUTO_RECORD,
            AI,
            AI_CONFIG,
            AI_MEMORY,
            CATEGORIES,
            ABOUT,
            FAQ,
        )
    }

    enum class ValueType {
        BOOLEAN,
        ENUM,
        TIME,
    }

    /**
     * 一个可由 AI 代为修改的设置项。
     *
     * [reschedule] 为 true 的项会影响提醒闹钟，写入后必须立刻重排，否则用户要等冷启动才生效。
     */
    data class SettingSpec(
        val key: String,
        val label: String,
        val type: ValueType,
        val values: List<String> = emptyList(),
        val target: String,
        val reschedule: Boolean = false,
        /** 卡片与工具结果里提醒用户的副作用。 */
        val note: String = "",
    )

    const val AI_ENABLED = "ai_enabled"
    const val AI_START_PAGE = "ai_start_page"
    const val AI_MISSED_REMINDER = "ai_missed_reminder"
    const val AI_ASK_DELETE_SCREENSHOT = "ai_ask_delete_screenshot"
    const val AUTO_RECORD_ENABLED = "auto_record_enabled"
    const val AUTO_RECORD_NOTIFY = "auto_record_notify"
    const val AUTO_RECORD_REMIND = "auto_record_remind"
    const val AUTO_RECORD_REMIND_TIME = "auto_record_remind_time"
    const val WATCH_WECHAT = "watch_wechat"
    const val WATCH_ALIPAY = "watch_alipay"

    val settings: List<SettingSpec> = listOf(
        SettingSpec(
            key = AI_ENABLED,
            label = "AI 功能",
            type = ValueType.BOOLEAN,
            values = listOf("true", "false"),
            target = Target.AI,
            reschedule = true,
            note = "关闭后抽屉里的「AI 对话」入口会隐藏，并且不再发起任何网络请求。",
        ),
        SettingSpec(
            key = AI_START_PAGE,
            label = "启动时打开",
            type = ValueType.ENUM,
            values = listOf("home", "chat"),
            target = Target.AI,
        ),
        SettingSpec(
            key = AI_MISSED_REMINDER,
            label = "AI 漏记提醒",
            type = ValueType.BOOLEAN,
            values = listOf("true", "false"),
            target = Target.AI,
            reschedule = true,
            note = "每天最多 1 次模型调用，与每日归类提醒共用提醒时间。",
        ),
        SettingSpec(
            key = AI_ASK_DELETE_SCREENSHOT,
            label = "发送截图后询问删除",
            type = ValueType.BOOLEAN,
            values = listOf("true", "false"),
            target = Target.AI,
        ),
        SettingSpec(
            key = AUTO_RECORD_ENABLED,
            label = "自动记账",
            type = ValueType.BOOLEAN,
            values = listOf("true", "false"),
            target = Target.AUTO_RECORD,
            reschedule = true,
            note = "还需要系统「通知使用权」已授权，否则读不到任何支付通知。",
        ),
        SettingSpec(
            key = AUTO_RECORD_NOTIFY,
            label = "记账通知",
            type = ValueType.BOOLEAN,
            values = listOf("true", "false"),
            target = Target.AUTO_RECORD,
        ),
        SettingSpec(
            key = AUTO_RECORD_REMIND,
            label = "每日归类提醒",
            type = ValueType.BOOLEAN,
            values = listOf("true", "false"),
            target = Target.AUTO_RECORD,
            reschedule = true,
        ),
        SettingSpec(
            key = AUTO_RECORD_REMIND_TIME,
            label = "提醒时间",
            type = ValueType.TIME,
            target = Target.AUTO_RECORD,
            reschedule = true,
            note = "AI 漏记提醒也跟这个时间一起触发。",
        ),
        SettingSpec(
            key = WATCH_WECHAT,
            label = "监听微信",
            type = ValueType.BOOLEAN,
            values = listOf("true", "false"),
            target = Target.AUTO_RECORD,
        ),
        SettingSpec(
            key = WATCH_ALIPAY,
            label = "监听支付宝",
            type = ValueType.BOOLEAN,
            values = listOf("true", "false"),
            target = Target.AUTO_RECORD,
        ),
    )

    /** 只读展示项：AI 无法代改，但用户问「我现在配的什么」时需要能回答。 */
    const val READ_ONLY_PRIVACY = "ai_privacy_accepted"
    const val READ_ONLY_HAS_API_KEY = "ai_has_api_key"
    const val READ_ONLY_BASE_URL = "ai_base_url"
    const val READ_ONLY_MODEL = "ai_model"
    const val READ_ONLY_VISION_MODEL = "ai_vision_model"

    val readOnlySettings: List<SettingSpec> = listOf(
        SettingSpec(READ_ONLY_PRIVACY, "隐私同意", ValueType.BOOLEAN, target = Target.AI),
        SettingSpec(READ_ONLY_HAS_API_KEY, "API Key 是否已配置", ValueType.BOOLEAN, target = Target.AI_CONFIG),
        SettingSpec(READ_ONLY_BASE_URL, "接口地址", ValueType.ENUM, target = Target.AI_CONFIG),
        SettingSpec(READ_ONLY_MODEL, "模型名称", ValueType.ENUM, target = Target.AI_CONFIG),
        SettingSpec(READ_ONLY_VISION_MODEL, "识图模型", ValueType.ENUM, target = Target.AI_CONFIG),
    )

    fun specOf(key: String): SettingSpec? = settings.firstOrNull { it.key == key }

    fun labelOf(key: String?): String =
        settings.firstOrNull { it.key == key }?.label ?: readOnlySettings.firstOrNull { it.key == key }?.label
            ?: key.orEmpty()

    fun targetLabel(target: String): String = when (target) {
        Target.SETTINGS -> "去「设置」页手动修改"
        Target.AUTO_RECORD -> "去「自动记账」页手动修改"
        Target.AI -> "去「AI 设置」页手动修改"
        Target.AI_CONFIG -> "去「API 配置」页手动填写"
        Target.AI_MEMORY -> "去「AI 记忆」页手动修改"
        Target.CATEGORIES -> "去「分类管理」页手动修改"
        Target.ABOUT -> "去「应用介绍」页查看"
        Target.FAQ -> "去「使用说明」页查看"
        else -> "去「设置」页手动修改"
    }

    /**
     * 规范化并校验模型给的值。
     *
     * 模型经常把布尔写成「开启 / 关闭 / on / off」，这里一律收敛成 `true` / `false`；
     * 时间只接受 `HH:mm`，枚举只接受清单内的值——越界值绝不落盘。
     */
    fun normalize(spec: SettingSpec, raw: String): Result<String> {
        val value = raw.trim()
        if (value.isEmpty()) return Result.failure(IllegalArgumentException("${spec.label}的值不能为空"))
        return when (spec.type) {
            ValueType.BOOLEAN -> when (value.lowercase()) {
                "true", "on", "1", "开启", "打开", "是" -> Result.success("true")
                "false", "off", "0", "关闭", "关掉", "否" -> Result.success("false")
                else -> Result.failure(
                    IllegalArgumentException("${spec.label}只接受 true / false，收到：$raw"),
                )
            }

            ValueType.ENUM -> {
                val normalized = value.lowercase()
                if (normalized in spec.values) {
                    Result.success(normalized)
                } else {
                    Result.failure(
                        IllegalArgumentException(
                            "${spec.label}只能是 ${spec.values.joinToString(" / ")}，收到：$raw",
                        ),
                    )
                }
            }

            ValueType.TIME -> {
                val parts = value.split(":")
                val hour = parts.getOrNull(0)?.toIntOrNull()
                val minute = parts.getOrNull(1)?.toIntOrNull()
                if (parts.size == 2 && hour != null && minute != null &&
                    hour in 0..23 && minute in 0..59
                ) {
                    Result.success("%02d:%02d".format(hour, minute))
                } else {
                    Result.failure(
                        IllegalArgumentException("提醒时间必须是 HH:mm（例如 20:00），收到：$raw"),
                    )
                }
            }
        }
    }

    fun displayValue(key: String, value: String): String {
        val spec = settings.firstOrNull { it.key == key }
            ?: readOnlySettings.firstOrNull { it.key == key }
        return when {
            spec?.type == ValueType.BOOLEAN -> if (value == "true") "开启" else "关闭"
            key == AI_START_PAGE -> if (value == "chat") "AI 对话" else "首页"
            key == AI_VISION_MODEL_KEY && value.isBlank() -> "留空（复用对话模型）"
            value.isBlank() -> "未配置"
            else -> value
        }
    }

    /** 卡片上的一行说明，例如「AI 漏记提醒：关闭」。 */
    fun cardLine(key: String?, value: String?): String {
        if (key == null) return "未知设置项"
        return "${labelOf(key)}：${displayValue(key, value.orEmpty())}"
    }

    /** 回答末尾应输出的跳转标记；提示词与测试共用，避免两边字面量走偏。 */
    fun jumpMarker(target: String): String = "$JUMP_PREFIX$target]]"

    data class JumpParseResult(
        /** 去掉标记后的正文，可直接显示。 */
        val text: String,
        /** 去重后的跳转目标，只包含 [Target.ALL] 中的合法键。 */
        val targets: List<String>,
    )

    // 目标键先宽松匹配、再按白名单过滤：模型写成大写或未知键时，
    // 标记本身也必须从正文移除，绝不能把 `[[设置页:xxx]]` 原样甩给用户。
    private val JUMP_REGEX = Regex("""\[\[设置页:([^]]*)]]""")
    private val BLANK_LINES = Regex("""\n{3,}""")

    /**
     * 解析模型回答里的跳转标记。
     *
     * 非法目标直接丢掉（不显示按钮），标记本身也一定从正文移除，
     * 避免模型写错格式时把 `[[设置页:xxx]]` 原样展示给用户。
     */
    fun parseJumps(content: String): JumpParseResult {
        val targets = JUMP_REGEX.findAll(content)
            .map { it.groupValues[1] }
            .filter { it in Target.ALL }
            .distinct()
            .toList()
        val text = JUMP_REGEX.replace(content, "")
            .replace(BLANK_LINES, "\n\n")
            .trim()
        return JumpParseResult(text = text, targets = targets)
    }

    /**
     * 注入 system prompt 的设置目录。
     *
     * 长度直接等于每轮多花的 token，因此写成「路径 + 一句作用」，
     * 不抄界面上的完整说明文案；细节由跳转后的页面承载。
     */
    val SETTINGS_KB: String = """
        设置目录（回答设置问题时只依据这里，不要编造不存在的选项）：
        1. 设置 → 自动记账
           · 自动记账：总开关，读取微信/支付宝支付通知生成待归类账单
           · 通知使用权：系统授权，必须由用户手动开启；重装或更新后可能需要关掉再开一次
           · 通知自检：显示最近捕获的通知，用来判断通知到底有没有到达
           · 记账通知：每生成一笔待归类账单发一条通知（Android 13+ 需要通知权限）
           · 每日提醒：到点若还有待归类账单，发一条汇总通知
           · 提醒时间：默认 20:00，AI 漏记提醒与它共用
           · 监听微信 / 监听支付宝：只识别支付、收款类通知
           · 支付后收不到通知：可跳到本应用的系统详情页，放开自启动、后台活动与电池优化
        2. 设置 → AI
           · AI 功能：总开关；关闭后隐藏「AI 对话」入口，且不发起任何网络请求
           · 启动时打开：首页 / AI 对话
           · 漏记提醒：每天最多 1 次模型调用；至少 7 天记录且有规律才会提醒
           · 发送截图后询问删除：截图记账后询问是否删除相册原图（删除要过系统确认，Android 11+）
           · API 配置：接口地址 baseUrl（只填到 /v1）、模型名称、识图模型（留空复用对话模型）、API Key、四个厂商预设、测试连接、清除 Key
           · AI 记忆：查看 / 编辑 / 清空 / 撤销长期记忆（4KB 上限）
           · 累计用量：本机统计输入 / 输出 token
           · 隐私同意：首次开启时弹一次；未同意不会联网
        3. 设置 → 分类管理：支出 / 收入两个页签；预设与自定义分类都可以改名、换图标、删除；删除后相关账单变为未归类
        4. 抽屉 → 应用介绍 / 使用说明QA：随包发布的离线说明，不联网

        设置问答规则：
        1. 用户问「怎么设置」「在哪里」「这个开关是什么」时，按上面的路径回答（例如「设置 → AI → API 配置」），不要声称有目录之外的设置项。
        2. 需要替用户修改设置时：先调用 get_settings 确认当前值，再调用 propose_setting 生成待确认卡片；在用户点确认之前，绝不能说「已经改好」。
        3. 只能代改 get_settings 返回的可修改项。API Key、通知使用权、隐私同意、分类的新增/改名/图标只能指导用户自己操作，不能代改。
        4. 回答设置问题时，在正文最后单独一行输出一个跳转标记，格式 ${JUMP_PREFIX}键]]；键只能是 ${Target.ALL.joinToString("/")}。没有明确对应的页面就不要输出标记，也不要在正文里解释这个格式。
        5. 设置变更卡片的「副作用」要说清楚：例如开启自动记账后仍需通知使用权；关闭 AI 后本轮对话结束后入口会隐藏。
    """.trimIndent()

    /** 没有 Key 时的本地教程（以 DeepSeek 为例，其他厂商同理）。 */
    val API_KEY_GUIDE: String = """
        如何获取 API Key（以 DeepSeek 为例，其他厂商同理）

        第一步：打开 DeepSeek 官网 https://platform.deepseek.com/usage

        第二步：注册账号，用手机号即可。创建 API Key 前还需要完成实名认证。

        第三步：在左侧「API Keys」里点「创建 API Key」，输入一个名称（名称随意）。创建成功后可以复制这个 Key，并且只有这一次机会。

        第四步：把得到的 API Key 粘贴到软件中，点「测试连接」确认无误后保存，即可使用 AI。

        注意：API Key 相当于消费凭证，拿到它的人可以用你的账户消费，请妥善保管。
    """.trimIndent()

    private const val AI_VISION_MODEL_KEY = "ai_vision_model"
}
