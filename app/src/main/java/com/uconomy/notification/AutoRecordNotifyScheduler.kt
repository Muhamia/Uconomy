package com.uconomy.notification

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * 把「已生成一笔自动记账」通知推迟 1 秒再发。
 *
 * 两个原因：
 * 1. 微信/支付宝自己的支付通知和我们的通知几乎同时到达，通知栏里两条挤在一起，
 *    看起来像重复或互相覆盖；错开 1 秒后用户能清楚看到「已经记上了」。
 * 2. 由闹钟（而不是监听服务的协程）触发发送：闹钟会把应用短暂唤醒，
 *    部分 ROM（华为/荣耀等）会延迟甚至暂缓后台应用直接调用的通知，
 *    但闹钟唤醒后的投递更容易被放行。
 *
 * 进程若在这 1 秒内被杀，闹钟仍会拉起应用完成发送；极端情况下（用户强停/系统清理闹钟）
 * 可能丢这一条，但账单已经落库，不影响数据。
 */
object AutoRecordNotifyScheduler {

    /** 与微信支付通知错开的时长。 */
    const val DELAY_MILLIS = 1_000L

    fun schedule(context: Context, billId: Long) {
        if (billId <= 0L) return
        val alarmManager = context.getSystemService(AlarmManager::class.java) ?: return
        val triggerAt = System.currentTimeMillis() + DELAY_MILLIS
        val pendingIntent = PendingIntent.getBroadcast(
            context,
            requestCode(billId),
            Intent(context, AutoRecordNotifyReceiver::class.java)
                .putExtra(AutoRecordNotifyReceiver.EXTRA_BILL_ID, billId),
            // 每笔账单的 requestCode 不同，因此不会互相覆盖；同一笔重复调度也只是替换。
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        runCatching {
            // 14+ 精确闹钟默认不授予；拿不到时降级为允许待机的非精确闹钟，只延后不丢失。
            val exact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
                alarmManager.canScheduleExactAlarms()
            if (exact) {
                alarmManager.setExactAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP,
                    triggerAt,
                    pendingIntent,
                )
            } else {
                alarmManager.setAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP,
                    triggerAt,
                    pendingIntent,
                )
            }
        }
    }

    /** 每笔账单一个 requestCode；与每日提醒的 3001 不在同一个 receiver 上，不会冲突。 */
    private fun requestCode(billId: Long): Int = (billId % REQUEST_CODE_RANGE).toInt()

    private const val REQUEST_CODE_RANGE = 100_000L
}

/**
 * 1 秒后真正发送记账通知。
 *
 * 只带 `billId` 而不把文案塞进 Intent：账单就在本地库里，重新读一次最简单，
 * 也能顺带处理「1 秒内用户把这条账单删了」的情况（读不到就不发）。
 */
class AutoRecordNotifyReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val billId = intent.getLongExtra(EXTRA_BILL_ID, 0L)
        if (billId <= 0L) return
        val app = context.applicationContext as? com.uconomy.UconomyApplication ?: return
        val pendingResult = goAsync()

        // 协程作用域不挂在 Receiver 上：goAsync() 的 pendingResult 才是生命周期边界。
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                val container = app.container
                if (!container.autoRecordSettings.current.notifyEnabled) return@launch
                val bill = container.ledgerRepository.billById(billId) ?: return@launch
                container.autoRecordNotifier.notify(
                    billId = bill.id,
                    notice = AutoRecordNotice.of(
                        amount = bill.amount,
                        isIncome = bill.isIncome,
                        appSource = bill.appSource,
                        // note 是解析器清洗过的通知原文（压缩空白、截断 200 字）。
                        rawText = bill.note,
                    ),
                )
            } catch (_: Exception) {
                // 通知是事后告知：任何失败都不能影响已经落库的账单。
            } finally {
                pendingResult.finish()
            }
        }
    }

    companion object {
        const val EXTRA_BILL_ID = "com.uconomy.extra.AUTO_RECORD_BILL_ID"
    }
}
