package com.uconomy.data.ai

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** 应用启动时首先呈现的页面。 */
enum class AiStartPage {
    HOME,
    CHAT,
    ;

    companion object {
        fun fromName(name: String?): AiStartPage =
            entries.firstOrNull { it.name == name } ?: HOME
    }
}

/**
 * AI 模块的全部用户配置。
 *
 * 与 [com.uconomy.data.settings.AutoRecordConfig] 一样用 data class 持有快照：
 * 设置页、对话页、后台 Worker 读的是同一份值，不会出现「界面开着、后台却关着」。
 *
 * **API Key 不在这里**：它由 [SecretStore] 加密后单独存放，避免随手日志或快照把它带出去。
 */
data class AiConfig(
    val enabled: Boolean = false,
    /**
     * 漏记提醒。默认开启，但仍受三重约束：AI 总开关、已配置 Key、近 14 天满足习惯门槛。
     * 关闭总开关时它一律不生效。
     */
    val missedReminderEnabled: Boolean = true,
    val startPage: AiStartPage = AiStartPage.HOME,
    val baseUrl: String = DEFAULT_BASE_URL,
    val model: String = DEFAULT_MODEL,
    /** 首次开启 AI 时用户必须确认「账单会发送给模型服务商」，未确认为 false。 */
    val privacyAccepted: Boolean = false,
    val totalPromptTokens: Long = 0,
    val totalCompletionTokens: Long = 0,
) {
    val totalTokens: Long get() = totalPromptTokens + totalCompletionTokens

    /** 规范化后的接口地址：去掉尾部斜杠，兼容用户把完整路径也粘进来的情况。 */
    val chatCompletionsUrl: String
        get() {
            val trimmed = baseUrl.trim().trimEnd('/')
            return if (trimmed.endsWith("/chat/completions")) trimmed else "$trimmed/chat/completions"
        }

    companion object {
        const val DEFAULT_BASE_URL = "https://api.deepseek.com/v1"
        const val DEFAULT_MODEL = "deepseek-chat"
    }
}

/** 设置页「快捷预设」用。地址以各厂商控制台为准，用户仍可手改。 */
data class AiPreset(
    val label: String,
    val baseUrl: String,
    val model: String,
)

/**
 * AI 设置的持久化。
 *
 * 与 `AutoRecordSettings` 同一套范式：SharedPreferences + `StateFlow` + `current` 同步快照。
 * 用 SharedPreferences 而不是 DataStore 的原因也一样——后台 Worker 需要同步读。
 */
class AiSettings(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE)

    private val _config = MutableStateFlow(readFromPrefs())
    val config: StateFlow<AiConfig> = _config.asStateFlow()

    /** 供非协程环境（Worker、ChatClient 构造前）同步读取。 */
    val current: AiConfig get() = _config.value

    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        _config.value = readFromPrefs()
    }

    init {
        prefs.registerOnSharedPreferenceChangeListener(listener)
    }

    fun setEnabled(value: Boolean) = update { putBoolean(KEY_ENABLED, value) }

    fun setMissedReminderEnabled(value: Boolean) =
        update { putBoolean(KEY_MISSED_REMINDER, value) }

    fun setStartPage(page: AiStartPage) = update { putString(KEY_START_PAGE, page.name) }

    fun setBaseUrl(url: String) = update { putString(KEY_BASE_URL, url.trim()) }

    fun setModel(model: String) = update { putString(KEY_MODEL, model.trim()) }

    fun setPrivacyAccepted(value: Boolean) = update { putBoolean(KEY_PRIVACY_ACCEPTED, value) }

    /** 每轮对话结束后累加，只做展示，不参与任何业务判断。 */
    fun addTokenUsage(promptTokens: Long, completionTokens: Long) {
        if (promptTokens <= 0 && completionTokens <= 0) return
        update {
            putLong(KEY_PROMPT_TOKENS, current.totalPromptTokens + promptTokens)
            putLong(KEY_COMPLETION_TOKENS, current.totalCompletionTokens + completionTokens)
        }
    }

    /**
     * 上次发送漏记提醒的本地日期（`yyyy-MM-dd`）。
     *
     * 与 `AutoRecordSettings.lastRemindDate` 同理：它是运行状态而不是用户配置，
     * 不放进 [AiConfig]，否则每发一次提醒都会触发一次无意义的界面刷新。
     */
    var lastMissedRemindDate: String?
        get() = prefs.getString(KEY_LAST_MISSED_REMIND, null)
        set(value) {
            prefs.edit().putString(KEY_LAST_MISSED_REMIND, value).apply()
        }

    private fun update(block: SharedPreferences.Editor.() -> Unit) {
        prefs.edit().apply(block).apply()
        _config.value = readFromPrefs()
    }

    private fun readFromPrefs(): AiConfig = AiConfig(
        enabled = prefs.getBoolean(KEY_ENABLED, false),
        missedReminderEnabled = prefs.getBoolean(KEY_MISSED_REMINDER, true),
        startPage = AiStartPage.fromName(prefs.getString(KEY_START_PAGE, null)),
        baseUrl = prefs.getString(KEY_BASE_URL, AiConfig.DEFAULT_BASE_URL)
            .orEmpty().ifBlank { AiConfig.DEFAULT_BASE_URL },
        model = prefs.getString(KEY_MODEL, AiConfig.DEFAULT_MODEL)
            .orEmpty().ifBlank { AiConfig.DEFAULT_MODEL },
        privacyAccepted = prefs.getBoolean(KEY_PRIVACY_ACCEPTED, false),
        totalPromptTokens = prefs.getLong(KEY_PROMPT_TOKENS, 0),
        totalCompletionTokens = prefs.getLong(KEY_COMPLETION_TOKENS, 0),
    )

    companion object {
        /** 备份规则里排除的就是这个文件名。 */
        const val FILE_NAME = "ai_settings"

        val PRESETS = listOf(
            AiPreset("DeepSeek", "https://api.deepseek.com/v1", "deepseek-chat"),
            AiPreset(
                "通义千问",
                "https://dashscope.aliyuncs.com/compatible-mode/v1",
                "qwen-plus",
            ),
            AiPreset("华为云 MaaS", "https://api.modelarts-maas.com/v1", "deepseek-v3"),
            AiPreset("本地 Ollama", "http://127.0.0.1:11434/v1", "llama3.1"),
        )

        private const val KEY_ENABLED = "enabled"
        private const val KEY_MISSED_REMINDER = "missed_reminder_enabled"
        private const val KEY_START_PAGE = "start_page"
        private const val KEY_BASE_URL = "base_url"
        private const val KEY_MODEL = "model"
        private const val KEY_PRIVACY_ACCEPTED = "privacy_accepted"
        private const val KEY_PROMPT_TOKENS = "total_prompt_tokens"
        private const val KEY_COMPLETION_TOKENS = "total_completion_tokens"
        private const val KEY_LAST_MISSED_REMIND = "last_missed_remind_date"
    }
}
