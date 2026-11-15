package com.uconomy.notification

import android.content.Context
import com.uconomy.data.model.IncomingNotification
import com.uconomy.data.model.IngestResult
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 通知链路自检：最近收到的微信/支付宝通知，以及它们被判成了什么。
 *
 * 为什么需要：用户「付了钱却没记账」时，第一个要回答的问题是
 * **那条支付通知到底有没有到达**。以前没有任何可观测手段，只能靠猜；
 * 现在设置页「通知自检」直接显示最近几条，配合「今日捕获 N 条」即可判断。
 *
 * 只记录微信/支付宝的通知（由调用方保证），正文截断保存，最多 [MAX_ENTRIES] 条。
 *
 * 保留 30 条而不是 10 条：排查「支出没记上」时往往要连看好几笔交易，
 * 10 条很容易被「判定无关」的聊天通知挤满，真正出事的那笔反而看不到。
 */
object NotificationScanLog {

    private const val FILE_NAME = "notification_scan_log"
    private const val KEY_ENTRIES = "entries"
    private const val MAX_ENTRIES = 30
    private const val TEXT_LIMIT = 120

    /**
     * @param note 非空时用它替代结果文案：用于「总开关关闭 / 该应用未勾选」这类
     *   连解析都没发生、`result` 为 null 的情况，否则界面上只会显示含糊的「处理失败」。
     */
    fun record(
        context: Context,
        incoming: IncomingNotification,
        result: IngestResult?,
        note: String? = null,
    ) {
        val title = incoming.title.take(TEXT_LIMIT)
        val text = incoming.text.take(TEXT_LIMIT)
        val outcome = note ?: when (result) {
            null -> "处理失败"
            is IngestResult.NotRelevant -> "判定无关"
            is IngestResult.Stale -> "超过10分钟"
            is IngestResult.Duplicate -> "已存在"
            is IngestResult.Parsed -> "已记账 bill#${result.billId}"
            is IngestResult.NeedsManual -> "无法识别"
            is IngestResult.Ignored -> "已忽略"
        }
        val line = "${timestamp()} ${incoming.packageName} | $title | $text -> $outcome"
        val entries = (recent(context) + line).takeLast(MAX_ENTRIES)
        prefs(context).edit().putString(KEY_ENTRIES, entries.joinToString("\n")).apply()
    }

    fun recent(context: Context): List<String> =
        prefs(context).getString(KEY_ENTRIES, null)
            ?.lineSequence()
            ?.filter { it.isNotBlank() }
            ?.toList()
            .orEmpty()

    /** 最近 n 条（新的在后），设置页展示用。 */
    fun recentEntries(context: Context, n: Int): List<String> = recent(context).takeLast(n)

    fun clear(context: Context) {
        prefs(context).edit().remove(KEY_ENTRIES).apply()
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE)

    private fun timestamp(): String =
        SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
}
