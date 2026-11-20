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
 * 「已经自动记了一笔」的即时通知。
 *
 * 与 [ReminderNotifier] 分开的原因：
 * - 每日提醒是**汇总**（一天一条、固定 id、会互相覆盖），这里是**逐笔**（每笔一条、互不覆盖）；
 * - 渠道也分开，用户可以在系统里单独关掉「记了就通知」而保留晚间提醒，反之亦然。
 *
 * 通知本身是「事后告知」：账单已经提交到数据库，发通知失败（没权限/ROM 限制）不能影响记账。
 */
class AutoRecordNotifier(private val context: Context) {

    fun ensureChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(NotificationManager::class.java)

        // 渠道重要性一旦创建就不能修改，升级时只能换新 id；
        // 顺手删掉旧渠道，避免系统设置里出现两个同名的「自动记账」。
        manager.deleteNotificationChannel(CHANNEL_ID_LEGACY)

        val channel = NotificationChannel(
            CHANNEL_ID,
            "自动记账",
            // HIGH：部分 ROM（华为/荣耀等）会把后台应用 DEFAULT 渠道的通知
            // 压到应用进入前台才投递，而记账通知的价值就在「支付后立刻看到」。
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = "自动生成待归类账单时通知你"
        }
        manager.createNotificationChannel(channel)
    }

    /**
     * @param billId 新生成的账单 id，同时用来派生通知 id：每笔独立、互不覆盖。
     * @return 是否真的把通知交给了系统；false 时调用方无需做任何补救，账单已经在库里。
     */
    @SuppressLint("MissingPermission")
    fun notify(billId: Long, notice: AutoRecordNotice): Boolean = runCatching {
        ensureChannel()
        if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) {
            return@runCatching false
        }

        val contentIntent = PendingIntent.getActivity(
            context,
            REQUEST_CODE,
            Intent(context, MainActivity::class.java).apply {
                // 与每日提醒一致：点开直接落到待归类页，用户接着分类即可。
                putExtra(MainActivity.EXTRA_START_ROUTE, Routes.PENDING)
                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(notice.title)
            .setContentText(notice.text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(notice.text))
            .setContentIntent(contentIntent)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build()

        NotificationManagerCompat.from(context).notify(notificationId(billId), notification)
        true
    }.getOrDefault(false)

    /**
     * 用户从通知进入应用后，清掉本应用当前展示的通知。
     *
     * `setAutoCancel(true)` 在部分 ROM 上并不可靠；另外通知本身延迟 1 秒由闹钟发出，
     * 用户可能在通知出现前就点进了应用，所以进入时再主动清一次，
     * 避免「已经点进来了，通知还挂在通知栏」。
     *
     * 用 cancelAll 而不是按 id 枚举：本应用只有每日提醒与记账通知两类，
     * 用户既然已经进入应用，两类通知都已经过时。
     */
    fun cancelAll() {
        NotificationManagerCompat.from(context).cancelAll()
    }

    /** 每笔账单一个 id；偏移 [ID_BASE] 是为了不撞上每日提醒的固定 id（1001/1002）。 */
    private fun notificationId(billId: Long): Int =
        ID_BASE + (billId % ID_RANGE).toInt()

    private companion object {
        /**
         * `auto_record` 是初版的 DEFAULT 渠道；重要性不可修改，因此升级为 HIGH 时换新 id。
         * 旧 id 在 [ensureChannel] 里删除。
         */
        const val CHANNEL_ID = "auto_record_v2"
        const val CHANNEL_ID_LEGACY = "auto_record"

        /** 与 `ReminderNotifier` 的 1001/1002 保持距离。 */
        const val ID_BASE = 10_000
        const val ID_RANGE = 100_000L

        /**
         * 所有逐笔通知都跳待归类，Intent 内容完全相同，因此共用一个 requestCode 即可；
         * 用 `FLAG_UPDATE_CURRENT` 保证额外参数始终是最新的一份。
         */
        const val REQUEST_CODE = 3001
    }
}
