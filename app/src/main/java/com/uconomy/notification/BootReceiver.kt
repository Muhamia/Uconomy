package com.uconomy.notification

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.uconomy.UconomyApplication

/**
 * 系统事件后重排闹钟。
 *
 * 为什么必须处理这些事件：
 * - 重启/应用更新会清掉所有 AlarmManager 闹钟；
 * - 用户改了系统时间或时区后，之前按旧时区算好的触发时刻就不再是本地 20:00。
 *
 * 这些广播没有耗时操作（只写一次 PendingIntent），因此不需要 `goAsync()`。
 */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
            -> (context.applicationContext as UconomyApplication)
                .container
                .reminderScheduler
                .reschedule()

            else -> Unit
        }
    }
}
