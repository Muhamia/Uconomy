package com.uconomy.data.settings

import android.content.Context
import android.content.SharedPreferences
import com.uconomy.data.repository.NotificationParser
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 「自动记账」的全部设置项。
 *
 * 用 data class 而不是把 6 个 getter 散在 UI 里：监听服务与设置页读的是同一份快照，
 * 避免“界面上开着、服务里其实关了”这类不一致。
 */
data class AutoRecordConfig(
    /** 总开关：关掉后监听服务收到通知也不入库。 */
    val enabled: Boolean = false,
    /** 晚间提醒开关；关掉后不再发提醒通知。 */
    val remindEnabled: Boolean = true,
    /**
     * 记账通知开关：自动生成一笔待归类账单时是否再发一条通知。
     *
     * 它只控制通知，不参与 [watches]：关掉后账单照常生成，只是不再打扰用户。
     */
    val notifyEnabled: Boolean = true,
    /** 提醒时间（本地时区的时/分），默认 20:00。 */
    val remindHour: Int = DEFAULT_REMIND_HOUR,
    val remindMinute: Int = DEFAULT_REMIND_MINUTE,
    val watchWechat: Boolean = true,
    val watchAlipay: Boolean = true,
) {

    val remindMinuteOfDay: Int get() = remindHour * 60 + remindMinute

    /** 该包名是否在“监听对象”范围内。总开关关闭时一律不处理。 */
    fun watches(packageName: String): Boolean {
        if (!enabled) return false
        return when (packageName) {
            NotificationParser.PACKAGE_WECHAT -> watchWechat
            NotificationParser.PACKAGE_ALIPAY -> watchAlipay
            else -> false
        }
    }

    /** 总开关开着，但两个监听对象都关掉——此时界面应提示“不会记录任何通知”。 */
    val hasWatchTarget: Boolean get() = watchWechat || watchAlipay

    companion object {
        const val DEFAULT_REMIND_HOUR = 20
        const val DEFAULT_REMIND_MINUTE = 0
    }
}

/**
 * 自动记账设置的持久化。
 *
 * 为什么用 SharedPreferences 而不是 DataStore：这里只有 6 个标量，且**监听服务是短生命周期进程入口**，
 * 需要同步读到值（DataStore 只能 suspend 读，服务里还得额外起协程等 IO）。
 * 读取通过 [StateFlow] 暴露给设置页，写入后立即刷新，不依赖 SharedPreferences 的异步回调。
 *
 * 注意：SharedPreferences 只持有监听器的**弱引用**，因此 [listener] 必须作为字段强引用，
 * 否则进程内一旦 GC 就会丢回调（这是官方文档明确提到的坑）。
 */
class AutoRecordSettings(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE)

    private val _config = MutableStateFlow(readFromPrefs())
    val config: StateFlow<AutoRecordConfig> = _config.asStateFlow()

    /** 供监听服务同步读取当前值。 */
    val current: AutoRecordConfig get() = _config.value

    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        _config.value = readFromPrefs()
    }

    init {
        prefs.registerOnSharedPreferenceChangeListener(listener)
    }

    fun setEnabled(value: Boolean) = update { putBoolean(KEY_ENABLED, value) }

    fun setRemindEnabled(value: Boolean) = update { putBoolean(KEY_REMIND_ENABLED, value) }

    fun setNotifyEnabled(value: Boolean) = update { putBoolean(KEY_NOTIFY_ENABLED, value) }

    /** 时间由系统 TimePicker 提供，这里只做边界保护，防止越界值写坏闹钟计算。 */
    fun setRemindTime(hour: Int, minute: Int) {
        require(hour in 0..23) { "小时必须在 0–23 之间，实际为 $hour" }
        require(minute in 0..59) { "分钟必须在 0–59 之间，实际为 $minute" }
        update {
            putInt(KEY_REMIND_HOUR, hour)
            putInt(KEY_REMIND_MINUTE, minute)
        }
    }

    fun setWatchWechat(value: Boolean) = update { putBoolean(KEY_WATCH_WECHAT, value) }

    fun setWatchAlipay(value: Boolean) = update { putBoolean(KEY_WATCH_ALIPAY, value) }

    /**
     * 上次成功发送每日提醒的本地日期（`yyyy-MM-dd`），null 表示从未提醒过。
     *
     * 故意不放进 [AutoRecordConfig]：它是运行状态而不是用户配置，
     * 设置页不需要观察它，放进去反而每次提醒都触发一次无意义的界面刷新。
     */
    var lastRemindDate: String?
        get() = prefs.getString(KEY_LAST_REMIND_DATE, null)
        set(value) {
            prefs.edit().putString(KEY_LAST_REMIND_DATE, value).apply()
        }

    private fun update(block: SharedPreferences.Editor.() -> Unit) {
        prefs.edit().apply(block).apply()
        // 立刻同步内存快照：监听服务可能在下一毫秒就读 current。
        _config.value = readFromPrefs()
    }

    private fun readFromPrefs(): AutoRecordConfig = AutoRecordConfig(
        enabled = prefs.getBoolean(KEY_ENABLED, false),
        remindEnabled = prefs.getBoolean(KEY_REMIND_ENABLED, true),
        notifyEnabled = prefs.getBoolean(KEY_NOTIFY_ENABLED, true),
        remindHour = prefs.getInt(KEY_REMIND_HOUR, AutoRecordConfig.DEFAULT_REMIND_HOUR),
        remindMinute = prefs.getInt(KEY_REMIND_MINUTE, AutoRecordConfig.DEFAULT_REMIND_MINUTE),
        watchWechat = prefs.getBoolean(KEY_WATCH_WECHAT, true),
        watchAlipay = prefs.getBoolean(KEY_WATCH_ALIPAY, true),
    )

    private companion object {
        const val FILE_NAME = "auto_record_settings"

        const val KEY_ENABLED = "enabled"
        const val KEY_REMIND_ENABLED = "remind_enabled"
        const val KEY_NOTIFY_ENABLED = "notify_enabled"
        const val KEY_REMIND_HOUR = "remind_hour"
        const val KEY_REMIND_MINUTE = "remind_minute"
        const val KEY_WATCH_WECHAT = "watch_wechat"
        const val KEY_WATCH_ALIPAY = "watch_alipay"
        const val KEY_LAST_REMIND_DATE = "last_remind_date"
    }
}
