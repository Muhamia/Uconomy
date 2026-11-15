package com.uconomy.notification

import com.uconomy.data.repository.LedgerRepository
import com.uconomy.data.settings.AutoRecordSettings
import kotlinx.coroutines.flow.first

/**
 * 闹钟到点后的编排：排下一天 → 统计待归类 → 决定是否发提醒。
 *
 * 顺序上**先排下一次**：如果查询数据库或发通知抛异常，提醒链也不会断掉，
 * 最坏只是少一次提醒，而不是从今往后再也不提醒。
 */
class DailyReminderRunner(
    private val repository: LedgerRepository,
    private val settings: AutoRecordSettings,
    private val notifier: ReminderNotifier,
    private val scheduler: ReminderScheduler,
    /**
     * 排「AI 漏记提醒」的后台任务。
     *
     * 与待归类提醒共用同一个触发点，但**互不依赖**：这里用 runCatching 包住，
     * 且放在任何 return 之前，所以关掉待归类提醒、或今日没有待归类，都不会漏掉 AI 那一路。
     */
    private val scheduleAiMissedRecord: () -> Unit = {},
) {

    suspend fun run(now: Long = System.currentTimeMillis()) {
        scheduler.reschedule(now)

        runCatching { scheduleAiMissedRecord() }

        val config = settings.current
        if (!config.enabled || !config.remindEnabled) return

        val pendingCount = repository.pendingBills().first().size
        if (pendingCount <= 0) {
            // 用户已经把账单处理完了，顺手撤掉之前那条还在通知栏里的提醒。
            notifier.cancel()
            return
        }

        val today = ReminderPlan.localDateKey(now)
        if (!ReminderPlan.shouldNotifyToday(settings.lastRemindDate, today)) return

        // 只有真正发出去才记「今天已提醒」；否则用户在 20:00 之后授予通知权限，
        // 会因为没有权限时的失败记录而错过当天提醒。
        if (notifier.notifyPendingCount(pendingCount)) {
            settings.lastRemindDate = today
        }
    }
}
