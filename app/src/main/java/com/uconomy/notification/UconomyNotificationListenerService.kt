package com.uconomy.notification

import android.app.Notification
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import androidx.core.app.NotificationManagerCompat
import com.uconomy.UconomyApplication
import com.uconomy.data.model.IncomingNotification
import com.uconomy.data.model.IngestResult
import com.uconomy.data.repository.NotificationParser
import com.uconomy.di.AppContainer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * 监听微信/支付宝的支付通知，交给数据层生成待分类账单。
 *
 * 设计要点：
 * - **只做提取与转发**：文本解析、去重、落库全部在 `LedgerRepository.ingestNotification`，
 *   这里不写任何金额/分类判断，避免两处规则不一致。
 * - **必须在主线程快速返回**：`onNotificationPosted` 由系统在主线程回调，任何 IO 都丢到 [scope]。
 * - **不注册也不注销组件**：总开关关闭时只跳过处理。组件始终留在系统里，
 *   否则用户重新打开开关后还得再手动授权一次，体验很差。
 * - 系统会把通知栏里现存的旧通知回放一次，数据层用 10 分钟窗口挡掉，这里不做判断。
 */
class UconomyNotificationListenerService : NotificationListenerService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val incoming = sbn?.toIncoming() ?: return
        val container = (application as? UconomyApplication)?.container ?: return

        // 未开启监听时也留一条自检：否则用户看到的是「设置里明明开了总开关，
        // 但支出一条都没记」，而自检里连这条通知的存在都看不到。
        if (!container.autoRecordSettings.current.watches(incoming.packageName)) {
            NotificationScanLog.record(this, incoming, null, note = "该应用未开启监听")
            return
        }

        scope.launch {
            val result = runCatching { container.ledgerRepository.ingestNotification(incoming) }
                .onFailure { Log.w(TAG, "处理通知失败：${incoming.notificationKey}", it) }
                .getOrNull()
            // 自检记录：回答「这条支付通知到底有没有到达、被判成了什么」。
            // 只在可调试包输出原文到 Logcat；自检记录本身只留最近 10 条并截断。
            NotificationScanLog.record(this@UconomyNotificationListenerService, incoming, result)
            // 只有真的新建了账单才通知：Duplicate/NeedsManual 等分支不该打扰用户。
            if (result is IngestResult.Parsed) {
                // 通知是「事后告知」：读账单或发通知任何一步失败，都不能让协程异常逃逸
                // （未捕获的协程异常会直接杀掉进程），更不能影响已经提交的账单。
                runCatching { notifyAutoRecord(container, incoming, result.billId) }
                    .onFailure { Log.w(TAG, "发送记账通知失败：bill#${result.billId}", it) }
            }
            if (isDebuggable) {
                Log.d(TAG, "${incoming.packageName} | ${incoming.title} | ${incoming.text} -> $result")
            }
        }
    }

    /**
     * 账单已在事务里提交，这里只负责「告知」，顺序不能反：
     * 通知失败与没有通知权限都不该影响记账结果。
     */
    private suspend fun notifyAutoRecord(
        container: AppContainer,
        incoming: IncomingNotification,
        billId: Long,
    ) {
        if (!container.autoRecordSettings.current.notifyEnabled) return
        val bill = container.ledgerRepository.billById(billId) ?: return
        container.autoRecordNotifier.notify(
            billId = bill.id,
            notice = AutoRecordNotice.of(
                amount = bill.amount,
                isIncome = bill.isIncome,
                appSource = bill.appSource,
                // note 是解析器清洗过的通知正文（压缩空白、截断 200 字），优先用它；
                // 兜底才回到原始正文，避免正文过长把通知撑爆。
                rawText = bill.note.ifBlank { incoming.text },
            ),
        )
    }

    /** 用 `debuggable` 标记判断而不是 BuildConfig：本模块没开 `buildFeatures.buildConfig`。 */
    private val isDebuggable: Boolean
        get() = (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private companion object {
        const val TAG = "UconomyNotification"
    }
}

/**
 * 把系统通知压平成 [IncomingNotification]；不是微信/支付宝的通知返回 null。
 *
 * 金额可能出现在标题里（部分版本的支付宝文案是“支付成功 ¥12.34”），
 * 因此标题与正文都要保留，解析器会把两者拼接后再找金额。
 */
private fun StatusBarNotification.toIncoming(): IncomingNotification? {
    val packageName = packageName ?: return null
    if (NotificationParser.appSourceOf(packageName) == null) return null

    val extras = notification?.extras ?: return null
    val title = buildTitle(extras)
    val text = buildText(extras)
    if (title.isEmpty() && text.isEmpty()) return null

    return IncomingNotification(
        notificationKey = key,
        packageName = packageName,
        title = title,
        text = text,
        postedTime = postTime,
    )
}

/**
 * 标题可能放在 `EXTRA_TITLE` 或 `EXTRA_TITLE_BIG`（展开态）。
 *
 * 微信部分版本的折叠态通知只有 `EXTRA_TITLE_BIG` 带完整标题，
 * 只读 `EXTRA_TITLE` 会拿到空串或应用名，金额/方向随之丢失。
 * 两者相同时去重，避免解析器看到「微信支付 微信支付」这类重复文本。
 */
private fun buildTitle(extras: Bundle): String = buildList {
    extras.getCharSequence(Notification.EXTRA_TITLE)?.let { add(it.toString()) }
    extras.getCharSequence(Notification.EXTRA_TITLE_BIG)?.let { add(it.toString()) }
}.map { it.trim() }
    .filter { it.isNotEmpty() }
    .distinct()
    .joinToString(" ")

/**
 * 正文可能有 `EXTRA_TEXT`、`EXTRA_BIG_TEXT`、多行 `EXTRA_TEXT_LINES` 三种来源；
 * 另外微信/支付宝还会把补充说明放在 `EXTRA_SUMMARY_TEXT`、`EXTRA_SUB_TEXT`、
 * `EXTRA_INFO_TEXT`、`EXTRA_CONVERSATION_TITLE` 里（如「收款方：XX超市」只出现在其中之一）。
 *
 * 这些键都读一遍再去重拼接：金额与方向可能落在任意一个字段上，
 * 少读一个就多一类「通知到了但解析不出来」的漏记。
 */
private fun buildText(extras: Bundle): String {
    val parts = buildList {
        extras.getCharSequence(Notification.EXTRA_TEXT)?.let { add(it.toString()) }
        extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.let { add(it.toString()) }
        extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)?.forEach { add(it.toString()) }
        extras.getCharSequence(Notification.EXTRA_SUMMARY_TEXT)?.let { add(it.toString()) }
        extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.let { add(it.toString()) }
        extras.getCharSequence(Notification.EXTRA_INFO_TEXT)?.let { add(it.toString()) }
        extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.let { add(it.toString()) }
    }
    return parts
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .distinct()
        .joinToString(" ")
}

/**
 * 通知使用权（“通知读取”权限）的检测与跳转。
 *
 * 这个权限没有 runtime 申请 API，只能在系统设置里手动勾选，因此只能检测 + 引导。
 * 注意：`Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS` 只能打开总列表，
 * 无法直接定位到我方条目，文案里要说明“找到 Uconomy 并打开”。
 */
object NotificationAccess {

    fun isGranted(context: Context): Boolean =
        NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)

    fun settingsIntent(): Intent = Intent(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
}
