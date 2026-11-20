package com.uconomy.data.ai

import com.uconomy.data.model.UconomyException
import com.uconomy.data.settings.AutoRecordSettings

/**
 * AI 修改设置的唯一出口。
 *
 * 与 `LedgerRepository` 之于账单同理：工具层只拿到「读当前值 / 写一个键」两件事，
 * 具体写到哪个 SharedPreferences、哪些键要重排闹钟，都由实现类决定，
 * 工具层与测试都不需要知道 Android 细节。
 */
interface SettingsGateway {

    /** 当前全部设置项（含只读项），值为已规范化的字符串。 */
    fun snapshot(): Map<String, String>

    /** 写入一个设置项。key 必须先出现在 [SettingsGuide.settings] 中。 */
    fun apply(key: String, value: String): Result<Unit>
}

/**
 * 正式实现：直接写 [AiSettings] 与 [AutoRecordSettings]。
 *
 * 与 `SettingsViewModel` 保持同一套副作用：
 * - 影响提醒的键写完后立刻调用 [reschedule]（由 `AppContainer` 传入），否则要等冷启动才生效；
 * - AI 总开关在未同意隐私时拒绝开启，避免出现「开关开着但没同意隐私」的半可用状态；
 * - API Key 不在这里：它由 `SecretStore` 加密保存，AI 不能代填，只能引导用户去配置页。
 */
class AndroidSettingsGateway(
    private val aiSettings: AiSettings,
    private val autoSettings: AutoRecordSettings,
    private val hasApiKey: () -> Boolean = { false },
    private val reschedule: () -> Unit = {},
) : SettingsGateway {

    override fun snapshot(): Map<String, String> {
        val ai = aiSettings.current
        val auto = autoSettings.current
        return linkedMapOf(
            SettingsGuide.AI_ENABLED to ai.enabled.toString(),
            SettingsGuide.AI_START_PAGE to ai.startPage.name.lowercase(),
            SettingsGuide.AI_MISSED_REMINDER to ai.missedReminderEnabled.toString(),
            SettingsGuide.AI_ASK_DELETE_SCREENSHOT to ai.askDeleteScreenshot.toString(),
            SettingsGuide.AUTO_RECORD_ENABLED to auto.enabled.toString(),
            SettingsGuide.AUTO_RECORD_NOTIFY to auto.notifyEnabled.toString(),
            SettingsGuide.AUTO_RECORD_REMIND to auto.remindEnabled.toString(),
            SettingsGuide.AUTO_RECORD_REMIND_TIME to
                "%02d:%02d".format(auto.remindHour, auto.remindMinute),
            SettingsGuide.WATCH_WECHAT to auto.watchWechat.toString(),
            SettingsGuide.WATCH_ALIPAY to auto.watchAlipay.toString(),
            // 只读：用来回答「我现在配的是什么」，但 AI 不能改。
            READ_ONLY_PRIVACY to ai.privacyAccepted.toString(),
            READ_ONLY_HAS_API_KEY to hasApiKey().toString(),
            READ_ONLY_BASE_URL to ai.baseUrl,
            READ_ONLY_MODEL to ai.model,
            READ_ONLY_VISION_MODEL to ai.visionModel,
        )
    }

    override fun apply(key: String, value: String): Result<Unit> = runCatching {
        val spec = SettingsGuide.specOf(key)
            ?: throw UconomyException.InvalidArgument("不支持修改设置项「$key」")
        val normalized = SettingsGuide.normalize(spec, value).getOrElse {
            throw UconomyException.InvalidArgument(it.message ?: "设置值不合法")
        }

        when (key) {
            SettingsGuide.AI_ENABLED -> {
                val enabled = normalized == "true"
                if (enabled && !aiSettings.current.privacyAccepted) {
                    throw UconomyException.InvalidArgument(
                        "请先在「设置 → AI」手动打开 AI 功能并同意隐私说明",
                    )
                }
                aiSettings.setEnabled(enabled)
            }

            SettingsGuide.AI_START_PAGE ->
                aiSettings.setStartPage(
                    if (normalized == "chat") AiStartPage.CHAT else AiStartPage.HOME,
                )

            SettingsGuide.AI_MISSED_REMINDER ->
                aiSettings.setMissedReminderEnabled(normalized == "true")

            SettingsGuide.AI_ASK_DELETE_SCREENSHOT ->
                aiSettings.setAskDeleteScreenshot(normalized == "true")

            SettingsGuide.AUTO_RECORD_ENABLED ->
                autoSettings.setEnabled(normalized == "true")

            SettingsGuide.AUTO_RECORD_NOTIFY ->
                autoSettings.setNotifyEnabled(normalized == "true")

            SettingsGuide.AUTO_RECORD_REMIND ->
                autoSettings.setRemindEnabled(normalized == "true")

            SettingsGuide.AUTO_RECORD_REMIND_TIME -> {
                val (hour, minute) = normalized.split(":")
                autoSettings.setRemindTime(hour.toInt(), minute.toInt())
            }

            SettingsGuide.WATCH_WECHAT ->
                autoSettings.setWatchWechat(normalized == "true")

            SettingsGuide.WATCH_ALIPAY ->
                autoSettings.setWatchAlipay(normalized == "true")

            else -> throw UconomyException.InvalidArgument("不支持修改设置项「$key」")
        }

        if (spec.reschedule) reschedule()
    }

    companion object {
        const val READ_ONLY_PRIVACY = SettingsGuide.READ_ONLY_PRIVACY
        const val READ_ONLY_HAS_API_KEY = SettingsGuide.READ_ONLY_HAS_API_KEY
        const val READ_ONLY_BASE_URL = SettingsGuide.READ_ONLY_BASE_URL
        const val READ_ONLY_MODEL = SettingsGuide.READ_ONLY_MODEL
        const val READ_ONLY_VISION_MODEL = SettingsGuide.READ_ONLY_VISION_MODEL
    }
}
