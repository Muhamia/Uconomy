package com.uconomy.notification

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.uconomy.MainActivity
import com.uconomy.R
import com.uconomy.ui.navigation.Routes

/**
 * 每日提醒的通知渠道与通知内容。
 *
 * 只发**一条汇总**通知，不按账单逐条发：自动记账一天可能产生十几条，
 * 逐条通知会变成骚扰，用户真正需要的是「现在有几笔等着处理」。
 */
class ReminderNotifier(private val context: Context) {

    fun ensureChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "每日归类提醒",
            // DEFAULT 而非 HIGH：提醒不需要打断用户，也不该发出声音抢注意力。
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            description = "提醒还有账单没归类"
        }
        context.getSystemService(NotificationManager::class.java)
            .createNotificationChannel(channel)
    }

    /** Android 13+ 用户可整体关闭通知；没有权限时 notify 会被系统静默丢弃，这里提前判断。 */
    fun canPostNotifications(): Boolean =
        NotificationManagerCompat.from(context).areNotificationsEnabled()

    /**
     * @return 是否真的把通知交给了系统。返回 false 时调用方不应记录「今天已提醒」，
     * 否则用户一整天都收不到任何提醒。
     */
    @SuppressLint("MissingPermission")
    fun notifyPendingCount(count: Int): Boolean {
        ensureChannel()
        if (!canPostNotifications()) return false

        val contentIntent = PendingIntent.getActivity(
            context,
            REQUEST_CODE,
            Intent(context, MainActivity::class.java).apply {
                // 点击直接落到「待归类」，省掉用户再翻一次抽屉。
                putExtra(MainActivity.EXTRA_START_ROUTE, Routes.PENDING)
                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("有 $count 笔账单待归类")
            .setContentText("点一下完成分类，几秒钟就好")
            .setContentIntent(contentIntent)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .build()

        return runCatching {
            NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, notification)
        }.isSuccess
    }

    fun cancel() {
        NotificationManagerCompat.from(context).cancel(NOTIFICATION_ID)
    }

    /**
     * 漏记提醒：独立渠道、独立 id，不与「待归类」互相覆盖。
     *
     * 文案由调用方决定（模型生成或本地模板兜底），这里只负责渲染与点击跳转。
     * 点击直接进入 AI 会话并预填一句提问，用户不用自己组织语言。
     */
    fun ensureMissedRecordChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val channel = NotificationChannel(
            CHANNEL_ID_MISSED,
            "漏记提醒",
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            description = "根据你的记账习惯，提醒可能漏记的消费"
        }
        context.getSystemService(NotificationManager::class.java)
            .createNotificationChannel(channel)
    }

    @SuppressLint("MissingPermission")
    fun notifyMissedRecord(category: String, text: String): Boolean {
        ensureMissedRecordChannel()
        if (!canPostNotifications()) return false

        val contentIntent = PendingIntent.getActivity(
            context,
            REQUEST_CODE_MISSED,
            Intent(context, MainActivity::class.java).apply {
                putExtra(
                    MainActivity.EXTRA_START_ROUTE,
                    Routes.chat("今天是不是有「$category」漏记了？"),
                )
                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val notification = NotificationCompat.Builder(context, CHANNEL_ID_MISSED)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("可能漏记了一笔「$category」")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(contentIntent)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .build()

        return runCatching {
            NotificationManagerCompat.from(context)
                .notify(NOTIFICATION_ID_MISSED, notification)
        }.isSuccess
    }

    private companion object {
        const val CHANNEL_ID = "daily_reminder"
        const val NOTIFICATION_ID = 1001
        const val REQUEST_CODE = 2001

        const val CHANNEL_ID_MISSED = "missed_record"
        const val NOTIFICATION_ID_MISSED = 1002
        const val REQUEST_CODE_MISSED = 2002
    }
}
