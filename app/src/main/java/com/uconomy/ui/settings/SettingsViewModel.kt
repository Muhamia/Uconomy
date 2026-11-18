package com.uconomy.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.uconomy.data.ai.AiConfig
import com.uconomy.data.ai.AiSettings
import com.uconomy.data.ai.AiStartPage
import com.uconomy.data.repository.LedgerRepository
import com.uconomy.data.settings.AutoRecordConfig
import com.uconomy.data.settings.AutoRecordSettings
import com.uconomy.notification.ReminderScheduler
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

data class SettingsUiState(
    val autoRecord: AutoRecordConfig = AutoRecordConfig(),
    /** 最近一次捕获到交易通知的时间；null 表示还没捕获过。 */
    val latestCaptureTime: Long? = null,
    /**
     * 今天（按系统时区）捕获到的通知事件条数，包含 ignored 与 needs_manual。
     *
     * 它回答的是「通知到底有没有到达」，而不是「记了几笔账」：
     * 排查时先看这个数字有没有变化，能立刻区分「没收到通知」和「收到但没解析成功」。
     * 天固定为构造时刻，跨零点需重新进入页面。
     */
    val todayCaptureCount: Int = 0,
    /** AI 相关配置（开关、启动页、漏记提醒、模型地址与用量）。 */
    val ai: AiConfig = AiConfig(),
    /** 首次打开 AI 时询问隐私同意；用户确认前不发起任何网络请求。 */
    val askPrivacy: Boolean = false,
)

sealed interface SettingsEvent {
    data class AutoRecordEnabledChanged(val enabled: Boolean) : SettingsEvent
    data class RemindEnabledChanged(val enabled: Boolean) : SettingsEvent
    data class AutoRecordNotifyChanged(val enabled: Boolean) : SettingsEvent
    data class RemindTimeChanged(val hour: Int, val minute: Int) : SettingsEvent
    data class WatchWechatChanged(val enabled: Boolean) : SettingsEvent
    data class WatchAlipayChanged(val enabled: Boolean) : SettingsEvent

    data class AiEnabledChanged(val enabled: Boolean) : SettingsEvent
    data class AiMissedReminderChanged(val enabled: Boolean) : SettingsEvent
    data class AiAskDeleteScreenshotChanged(val enabled: Boolean) : SettingsEvent
    data class AiStartPageChanged(val page: AiStartPage) : SettingsEvent
    data object AiPrivacyAccepted : SettingsEvent
    data object AiPrivacyDismissed : SettingsEvent
}

/**
 * 设置页只做两件事：把配置暴露给 UI、把用户的修改写回。
 *
 * 不在这里判断“通知使用权是否已授权”：那是系统状态，会随用户离开 App 而改变，
 * ViewModel 感知不到返回前台的事件，交给 Screen 在 ON_RESUME 时重查（见 SettingsScreen）。
 */
class SettingsViewModel(
    private val autoRecordSettings: AutoRecordSettings,
    private val reminderScheduler: ReminderScheduler,
    private val aiSettings: AiSettings,
    repository: LedgerRepository,
) : ViewModel() {

    private val askPrivacy = MutableStateFlow(false)

    val uiState: StateFlow<SettingsUiState> = combine(
        autoRecordSettings.config,
        repository.latestCaptureTime(),
        repository.captureCountOfDay(System.currentTimeMillis()),
        aiSettings.config,
        askPrivacy,
    ) { config, latest, todayCount, ai, askingPrivacy ->
        SettingsUiState(
            autoRecord = config,
            latestCaptureTime = latest,
            todayCaptureCount = todayCount,
            ai = ai,
            askPrivacy = askingPrivacy,
        )
    }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = SettingsUiState(
                autoRecord = autoRecordSettings.current,
                ai = aiSettings.current,
            ),
        )

    fun onEvent(event: SettingsEvent) {
        // 每个设置项都可能改变「要不要提醒、几点提醒」，写完立刻重排；
        // 否则用户改了时间还得等系统重启或下次冷启动才生效。
        when (event) {
            is SettingsEvent.AutoRecordEnabledChanged -> {
                autoRecordSettings.setEnabled(event.enabled)
                reminderScheduler.reschedule()
            }

            is SettingsEvent.RemindEnabledChanged -> {
                autoRecordSettings.setRemindEnabled(event.enabled)
                reminderScheduler.reschedule()
            }

            // 记账通知只影响发不发通知，与入库和闹钟都无关。
            is SettingsEvent.AutoRecordNotifyChanged ->
                autoRecordSettings.setNotifyEnabled(event.enabled)

            is SettingsEvent.RemindTimeChanged -> {
                autoRecordSettings.setRemindTime(event.hour, event.minute)
                reminderScheduler.reschedule()
            }

            // 监听对象只影响入库，与提醒时间无关，不需要动闹钟。
            is SettingsEvent.WatchWechatChanged ->
                autoRecordSettings.setWatchWechat(event.enabled)

            is SettingsEvent.WatchAlipayChanged ->
                autoRecordSettings.setWatchAlipay(event.enabled)

            // 打开 AI 才需要确认隐私；关闭时不需要问、也不弹窗。
            is SettingsEvent.AiEnabledChanged -> {
                aiSettings.setEnabled(event.enabled)
                if (event.enabled && !aiSettings.current.privacyAccepted) {
                    askPrivacy.value = true
                }
                // AI 漏记与待归类共用闹钟：开关变化后立刻重排，否则要等下次冷启动。
                reminderScheduler.reschedule()
            }

            is SettingsEvent.AiMissedReminderChanged -> {
                aiSettings.setMissedReminderEnabled(event.enabled)
                reminderScheduler.reschedule()
            }

            // 只影响对话页的询问，与闹钟、网络都无关。
            is SettingsEvent.AiAskDeleteScreenshotChanged ->
                aiSettings.setAskDeleteScreenshot(event.enabled)

            is SettingsEvent.AiStartPageChanged -> aiSettings.setStartPage(event.page)

            SettingsEvent.AiPrivacyAccepted -> {
                aiSettings.setPrivacyAccepted(true)
                askPrivacy.value = false
                reminderScheduler.reschedule()
            }

            // 不同意就退回关闭状态，避免出现「开关开着但没同意」的半可用状态。
            SettingsEvent.AiPrivacyDismissed -> {
                aiSettings.setEnabled(false)
                askPrivacy.value = false
            }
        }
    }

    companion object {
        fun factory(
            autoRecordSettings: AutoRecordSettings,
            reminderScheduler: ReminderScheduler,
            aiSettings: AiSettings,
            repository: LedgerRepository,
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                SettingsViewModel(autoRecordSettings, reminderScheduler, aiSettings, repository)
            }
        }
    }
}
