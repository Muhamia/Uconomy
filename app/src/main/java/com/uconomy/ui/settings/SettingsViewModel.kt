package com.uconomy.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.uconomy.data.repository.LedgerRepository
import com.uconomy.data.settings.AutoRecordConfig
import com.uconomy.data.settings.AutoRecordSettings
import com.uconomy.notification.ReminderScheduler
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

data class SettingsUiState(
    val autoRecord: AutoRecordConfig = AutoRecordConfig(),
    /** 最近一次捕获到交易通知的时间；null 表示还没捕获过。 */
    val latestCaptureTime: Long? = null,
)

sealed interface SettingsEvent {
    data class AutoRecordEnabledChanged(val enabled: Boolean) : SettingsEvent
    data class RemindEnabledChanged(val enabled: Boolean) : SettingsEvent
    data class RemindTimeChanged(val hour: Int, val minute: Int) : SettingsEvent
    data class WatchWechatChanged(val enabled: Boolean) : SettingsEvent
    data class WatchAlipayChanged(val enabled: Boolean) : SettingsEvent
}

/**
 * 设置页只做两件事：把自动记账配置暴露给 UI、把用户的修改写回。
 *
 * 不在这里判断“通知使用权是否已授权”：那是系统状态，会随用户离开 App 而改变，
 * ViewModel 感知不到返回前台的事件，交给 Screen 在 ON_RESUME 时重查（见 SettingsScreen）。
 */
class SettingsViewModel(
    private val autoRecordSettings: AutoRecordSettings,
    private val reminderScheduler: ReminderScheduler,
    repository: LedgerRepository,
) : ViewModel() {

    val uiState: StateFlow<SettingsUiState> = combine(
        autoRecordSettings.config,
        repository.latestCaptureTime(),
    ) { config, latest -> SettingsUiState(autoRecord = config, latestCaptureTime = latest) }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = SettingsUiState(autoRecord = autoRecordSettings.current),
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

            is SettingsEvent.RemindTimeChanged -> {
                autoRecordSettings.setRemindTime(event.hour, event.minute)
                reminderScheduler.reschedule()
            }

            // 监听对象只影响入库，与提醒时间无关，不需要动闹钟。
            is SettingsEvent.WatchWechatChanged -> autoRecordSettings.setWatchWechat(event.enabled)
            is SettingsEvent.WatchAlipayChanged -> autoRecordSettings.setWatchAlipay(event.enabled)
        }
    }

    companion object {
        fun factory(
            autoRecordSettings: AutoRecordSettings,
            reminderScheduler: ReminderScheduler,
            repository: LedgerRepository,
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer { SettingsViewModel(autoRecordSettings, reminderScheduler, repository) }
        }
    }
}
