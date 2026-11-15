package com.uconomy.notification

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import com.uconomy.data.settings.AutoRecordSettings

/**
 * 每日提醒的闹钟调度。
 *
 * 为什么只排「下一次」而不是 `setRepeating`：提醒要的是本地时间的 hh:mm，
 * 固定 24 小时间隔在夏令时切换、时区变更后会发生漂移；每次只排下一次，
 * 触发后再算下一次，永远对齐本地时间（见 [ReminderPlan]）。
 *
 * 精确闹钟的降级策略：
 * - Android 12+ 的 `SCHEDULE_EXACT_ALARM` 是「特殊权限」，Android 14 起默认不授予；
 * - 记账应用不属于闹钟/日历，不该申请 `USE_EXACT_ALARM`（会被商店拒审）；
 * - 因此拿不到精确闹钟时用 `setAndAllowWhileIdle`，doze 下可能延后，
 *   但绝不会丢掉这次提醒。
 */
class ReminderScheduler(
    private val context: Context,
    private val settings: AutoRecordSettings,
    /**
     * AI 漏记提醒是否也需要这个闹钟。
     *
     * 漏记提醒与待归类提醒共用 20:00 的触发点，但开关是独立的：
     * 如果只看 `AutoRecordConfig`，用户关掉自动记账后 AI 漏记也会被一起取消。
     */
    private val extraReminderNeeded: () -> Boolean = { false },
) {

    fun reschedule(now: Long = System.currentTimeMillis()) {
        val config = settings.current
        val neededByAutoRecord = config.enabled && config.remindEnabled
        val neededByAi = runCatching { extraReminderNeeded() }.getOrDefault(false)
        if (!neededByAutoRecord && !neededByAi) {
            cancel()
            return
        }

        val triggerAt = ReminderPlan.nextTriggerAt(now, config.remindHour, config.remindMinute)
        val alarmManager = context.getSystemService(AlarmManager::class.java) ?: return
        val pendingIntent = alarmPendingIntent()

        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                !alarmManager.canScheduleExactAlarms()
            ) {
                alarmManager.setAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP,
                    triggerAt,
                    pendingIntent,
                )
            } else {
                alarmManager.setExactAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP,
                    triggerAt,
                    pendingIntent,
                )
            }
        }
    }

    fun cancel() {
        context.getSystemService(AlarmManager::class.java)?.cancel(alarmPendingIntent())
    }

    /**
     * 同一个 [REQUEST_CODE] 的广播 PendingIntent 是系统级唯一对象，
     * 重复调用 `reschedule` 只会覆盖触发时间，不会堆积多个闹钟。
     */
    private fun alarmPendingIntent(): PendingIntent = PendingIntent.getBroadcast(
        context,
        REQUEST_CODE,
        Intent(context, DailyReminderReceiver::class.java),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private companion object {
        const val REQUEST_CODE = 3001
    }
}
