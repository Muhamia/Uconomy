package com.uconomy.accessibility

import android.content.Context
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 读屏链路的**自检记录**（最近几条，存在 SharedPreferences）。
 *
 * 为什么需要它而不是只看 Logcat：用户不一定有电脑/数据线，
 * 但「支付了却没记上」必须能自己看出来是哪一步断的。设置页会展示这里的最近一条：
 *
 * - 完全没有记录 → 无障碍服务没生效（重装 APK 后系统会停用，必须重新开启）；
 * - 记录了「未识别」→ 文本读到了，是判定规则不匹配，把文本发出来就能改；
 * - 记录了「已识别 0.01」但账单没有 → 写库环节，问题在 Repository。
 *
 * 只记录**含支付类关键词**的窗口，避免聊天记录把缓冲区刷满，也减少留存的个人信息。
 */
object PayScanLog {

    private const val FILE_NAME = "pay_scan_log"
    private const val KEY_ENTRIES = "entries"
    private const val KEY_EVENTS = "events"
    private const val KEY_LIFECYCLE = "lifecycle"
    private const val MAX_ENTRIES = 8
    private const val MAX_EVENTS = 6
    private const val MAX_LIFECYCLE = 6

    /** 单条文本摘要上限：够看清页面结构，又不至于撑爆 SharedPreferences。 */
    private const val TEXT_LIMIT = 120

    /** 事件记录节流：微信会把滚动、点击都变成事件，全记会把有价值的几条挤掉。 */
    private const val EVENT_INTERVAL_MILLIS = 500L

    /** 事件样本长度：只留前几个节点，够判断"读到的是哪个页面"即可。 */
    private const val EVENT_SAMPLE_LIMIT = 80

    @Volatile
    private var lastEventAt = 0L

    fun record(context: Context, appSource: String, result: String, texts: List<String>) {
        val summary = texts.joinToString(",").take(TEXT_LIMIT)
        val line = "${timestamp()} $appSource $result | $summary"
        val entries = (recent(context) + line).takeLast(MAX_ENTRIES)
        prefs(context).edit().putString(KEY_ENTRIES, entries.joinToString("\n")).apply()
    }

    /** 最近一条记录（最新在前），没有记录时返回 null。 */
    fun latest(context: Context): String? = recent(context).lastOrNull()

    fun recent(context: Context): List<String> = read(context, KEY_ENTRIES)

    /**
     * 记录一次「确实收到了无障碍事件」。
     *
     * 这条记录的价值在于把「服务根本没连接」和「连接了但没收到事件」区分开；
     * 只记包名、事件类型、读到多少文本、是否像支付页，不记文本内容。
     */
    fun recordEvent(
        context: Context,
        packageName: String,
        eventType: Int,
        textCount: Int,
        looksLikePayPage: Boolean,
        sample: String,
    ) {
        val now = System.currentTimeMillis()
        if (now - lastEventAt < EVENT_INTERVAL_MILLIS) return
        lastEventAt = now

        val trimmed = sample.take(EVENT_SAMPLE_LIMIT)
        val line = "${timestamp()} $packageName type=$eventType texts=$textCount pay=$looksLikePayPage | $trimmed"
        val entries = (read(context, KEY_EVENTS) + line).takeLast(MAX_EVENTS)
        prefs(context).edit().putString(KEY_EVENTS, entries.joinToString("\n")).apply()
    }

    fun latestEvent(context: Context): String? = read(context, KEY_EVENTS).lastOrNull()

    fun events(context: Context): List<String> = read(context, KEY_EVENTS)

    /** 最近 n 条事件（新的在后），设置页展示用。 */
    fun recentEvents(context: Context, n: Int): List<String> =
        read(context, KEY_EVENTS).takeLast(n)

    /**
     * 本机是否真的读到过页面文字（`texts` 大于 0）。
     *
     * 用于在设置页如实告知用户：如果开了权限却一次都没读到，说明这台设备的微信
     * 不向无障碍暴露页面，继续开着也没有意义。
     */
    fun hasReadableText(context: Context): Boolean {
        val textCount = Regex("""texts=(\d+)""")
        return read(context, KEY_EVENTS).any { line ->
            (textCount.find(line)?.groupValues?.get(1)?.toIntOrNull() ?: 0) > 0
        }
    }

    /** 服务连接/解绑/异常。这三个状态决定「读屏到底有没有启动」。 */
    fun recordLifecycle(context: Context, line: String) {
        val entries = (read(context, KEY_LIFECYCLE) + "${timestamp()} $line")
            .takeLast(MAX_LIFECYCLE)
        prefs(context).edit().putString(KEY_LIFECYCLE, entries.joinToString("\n")).apply()
    }

    fun latestLifecycle(context: Context): String? = read(context, KEY_LIFECYCLE).lastOrNull()

    fun lifecycle(context: Context): List<String> = read(context, KEY_LIFECYCLE)

    fun clear(context: Context) {
        // 同时重置事件节流时间：否则清空后立刻记录会被上一次的节流挡掉。
        lastEventAt = 0L
        prefs(context).edit()
            .remove(KEY_ENTRIES)
            .remove(KEY_EVENTS)
            .remove(KEY_LIFECYCLE)
            .apply()
    }

    private fun read(context: Context, key: String): List<String> =
        prefs(context).getString(key, null)
            ?.lineSequence()
            ?.filter { it.isNotBlank() }
            ?.toList()
            .orEmpty()

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE)

    private fun timestamp(): String =
        SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
}
