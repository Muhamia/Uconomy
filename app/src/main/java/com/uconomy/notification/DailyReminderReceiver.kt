package com.uconomy.notification

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.uconomy.UconomyApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * 每日提醒闹钟的落点。
 *
 * `onReceive` 只有约 10 秒的执行时间，而这里要查一次数据库，所以用 `goAsync()` +
 * 后台协程，处理完必须 `finish()`，否则系统会认为广播泄漏。
 */
class DailyReminderReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val container = (context.applicationContext as UconomyApplication).container
        val pendingResult = goAsync()

        CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
            try {
                container.dailyReminderRunner.run()
            } finally {
                pendingResult.finish()
            }
        }
    }
}
