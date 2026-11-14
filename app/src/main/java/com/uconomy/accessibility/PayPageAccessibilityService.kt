package com.uconomy.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import com.uconomy.UconomyApplication
import com.uconomy.data.model.Bill
import com.uconomy.data.repository.NotificationParser
import com.uconomy.di.AppContainer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * 前台支付识别：读微信/支付宝的支付结果页，补上通知链路抓不到的场景。
 *
 * 为什么需要它：微信/支付宝在前台展示「支付成功」页时通常不再发系统通知，
 * 通知监听拿不到这类交易；只有退到后台时才会走通知。
 *
 * 边界（改代码前先看）：
 * - **只读文本，不点击、不注入事件**：`accessibility_service_config.xml` 把监听范围限制为这两个包名；
 * - 判定交给纯函数 [PayPageParser]，这里有且只有「取文本 → 解析 → 落库」三步；
 * - 写入的是 `pending` 账单（`source = accessibility`），用户归类时相当于人工确认一次，
 *   所以即使判定偏宽也不会污染统计；
 * - 同一页面会被系统反复回调，用 [DEDUPE_WINDOW_MILLIS] + 页面指纹挡住重复写入。
 */
class PayPageAccessibilityService : AccessibilityService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** 页面指纹 → 最近处理时间。只在主线程（本回调）读写，不需要加锁。 */
    private val handledPages = mutableMapOf<String, Long>()

    /** 上次读取窗口的时间，用于限制扫描频率（见 [MIN_SCAN_INTERVAL_MILLIS]）。 */
    private var lastScanAt = 0L

    /** 延迟补扫用：记下最近一次事件的包名与来源。 */
    private var lastPackageName: String? = null
    private var lastAppSource: String? = null

    private val mainHandler = Handler(Looper.getMainLooper())

    /** 补扫次数：每次微信事件后最多再扫这么多次（约 5 秒）。 */
    private var followUpAttempts = 0

    /**
     * 事件之后重复补扫若干次。
     *
     * 实测有两个问题必须靠补扫解决：
     * 1. `WINDOW_STATE_CHANGED` 到达时树还没渲染完（只有 3 个节点）；
     * 2. 微信的事件常常晚于页面实际切换，等我们读窗口时用户可能已经切走。
     *
     * 补扫与正常回调走同一个 [scanWindow]，判定与去重规则一致，不会产生第二条账单；
     * 失败（读不到窗口）的补扫不写自检，避免把有用的记录挤掉。
     */
    private val followUpScan = object : Runnable {
        override fun run() {
            val packageName = lastPackageName
            val appSource = lastAppSource
            val container = (application as? UconomyApplication)?.container
            if (packageName != null && appSource != null && container != null) {
                runCatching {
                    scanWindow(
                        packageName = packageName,
                        appSource = appSource,
                        eventType = FOLLOW_UP_EVENT_TYPE,
                        container = container,
                        recordFailure = false,
                    )
                }.onFailure { Log.w(TAG, "补扫失败", it) }
            }

            followUpAttempts++
            if (followUpAttempts < FOLLOW_UP_MAX_ATTEMPTS) {
                mainHandler.postDelayed(this, FOLLOW_UP_INTERVAL_MILLIS)
            }
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // 这里任何未捕获异常都会让系统认为服务不可用，进而把无障碍开关关掉——
        // 用户看到的现象就是「杀一次后台，读屏就自己关了」。所以整条链路兜住。
        runCatching { handleEvent(event) }
            .onFailure {
                Log.w(TAG, "读屏处理异常", it)
                PayScanLog.recordLifecycle(this, "处理异常：${it.javaClass.simpleName}")
            }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        // 把系统实际生效的配置记下来：如果 flags 没包含 includeNotImportantViews，
        // 微信大量「对无障碍不重要」的节点会被过滤，表现为 texts=0。
        val info = runCatching { serviceInfo }.getOrNull()
        PayScanLog.recordLifecycle(
            this,
            buildString {
                append("服务已连接")
                if (info != null) {
                    append(" flags=").append(info.flags)
                    append(" canRetrieve=").append(info.canRetrieveWindowContent)
                }
            },
        )
    }

    override fun onUnbind(intent: Intent?): Boolean {
        PayScanLog.recordLifecycle(this, "服务被系统解绑")
        return super.onUnbind(intent)
    }

    private fun handleEvent(event: AccessibilityEvent?) {
        if (event == null) return

        val container = (application as? UconomyApplication)?.container ?: return
        val config = container.autoRecordSettings.current
        // 跟通知链路共用同一个总开关：用户关掉自动记账，两条链路一起停。
        if (!config.enabled) return

        val packageName = event.packageName?.toString() ?: return
        val appSource = NotificationParser.appSourceOf(packageName) ?: return
        if (!config.watches(packageName)) return

        // 滚动、点击、焦点变化不读窗口：内容变化只由 WINDOW_STATE/CONTENT_CHANGED 触发即可。
        when (event.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED,
            -> Unit

            else -> return
        }

        // 聊天页输入时 content changed 会密集回调，遍历无障碍树有成本；
        // 系统侧还有 notificationTimeout=300ms 节流，这里再兜一层，避免连续打字时反复扫窗口。
        val now = System.currentTimeMillis()
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED &&
            now - lastScanAt < MIN_SCAN_INTERVAL_MILLIS
        ) {
            return
        }
        lastScanAt = now

        lastPackageName = packageName
        lastAppSource = appSource
        // 事件源节点在回调期间有效，直接读它的子树最准确（补扫时传 null，改用窗口列表）。
        val source = runCatching { event.source }.getOrNull()
        scanWindow(packageName, appSource, event.eventType, container, source)

        // 事件后再补扫几次（含首次 400ms 后的补扫），覆盖「树没渲染完」与「事件晚到」。
        followUpAttempts = 0
        mainHandler.removeCallbacks(followUpScan)
        mainHandler.postDelayed(followUpScan, FOLLOW_UP_SCAN_DELAY_MILLIS)
    }

    /** 读取当前窗口并尝试落库。事件回调与延迟补扫共用，保证两条路径的判定完全一致。 */
    private fun scanWindow(
        packageName: String,
        appSource: String,
        eventType: Int,
        container: AppContainer,
        source: AccessibilityNodeInfo? = null,
        recordFailure: Boolean = true,
    ) {
        val snapshot = readWindowTexts(packageName, source)
        val texts = snapshot?.texts
        val result = texts?.let { PayPageParser.parse(appSource, it) }
        val now = System.currentTimeMillis()

        // 「事件到了但读不到文本」和「朗读到文本但判定失败」是两种完全不同的故障，
        // 自检记录必须能区分：texts=-1 表示拿不到目标应用的窗口，此时把屏幕上的窗口包名列出来，
        // 就能看出当时究竟被什么窗口挡住了（输入法、系统弹窗、还是已经切回本应用）。
        val hasContent = result is PayPageResult.Payment || texts?.let(PayPageParser::hasPaymentKeyword) == true
        if (recordFailure || hasContent) {
            PayScanLog.recordEvent(
                context = this,
                packageName = packageName,
                eventType = eventType,
                textCount = texts?.size ?: -1,
                looksLikePayPage = hasContent,
                sample = snapshot?.let { s ->
                    s.texts.take(EVENT_SAMPLE_NODES).joinToString(",").ifEmpty {
                        "roots=${s.rootCount},children=${s.childCount}"
                    }
                } ?: "windows=${windowPackages().joinToString(",")}",
            )
        }

        if (texts == null || result == null) return

        if (isDebuggable) {
            Log.d(TAG, "event=$eventType $packageName -> $result | texts=${texts.take(LOG_TEXT_LIMIT)}")
        }

        // 自检记录：只要窗口像支付页面就留一条（识别成功与失败都留），
        // 设置页直接展示，用户不需要电脑也能判断断在哪一步。
        if (result is PayPageResult.Payment || PayPageParser.hasPaymentKeyword(texts)) {
            PayScanLog.record(
                context = this,
                appSource = appSource,
                result = if (result is PayPageResult.Payment) {
                    "已识别 ${result.amount}"
                } else {
                    "未识别"
                },
                texts = texts,
            )
        }

        val payment = result as? PayPageResult.Payment ?: return

        val lastHandledAt = handledPages[payment.signature]
        if (lastHandledAt != null && now - lastHandledAt < DEDUPE_WINDOW_MILLIS) return
        handledPages[payment.signature] = now
        pruneHandledPages(now)

        scope.launch {
            runCatching {
                container.ledgerRepository.add(
                    Bill(
                        amount = payment.amount,
                        category = "",
                        // 用读到页面的时刻作为交易时间：页面本身不显示秒级时间，
                        // 而通知链路用的是通知时间，两者口径一致到秒级足够统计使用。
                        time = now,
                        isIncome = payment.isIncome,
                        note = payment.note,
                        source = Bill.SOURCE_ACCESSIBILITY,
                        status = Bill.STATUS_PENDING,
                        // 仍要写 externalKey：唯一索引是并发/重入的最后一道防线。
                        externalKey = "a11y:$now:${payment.amount}",
                        appSource = payment.appSource,
                    ),
                )
            }.onFailure { Log.w(TAG, "读屏记账失败", it) }
        }
    }

    override fun onInterrupt() = Unit

    /** 用 `debuggable` 标记判断而不是 BuildConfig：本模块没开 `buildFeatures.buildConfig`。 */
    private val isDebuggable: Boolean
        get() = (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0

    override fun onDestroy() {
        mainHandler.removeCallbacks(followUpScan)
        scope.cancel()
        super.onDestroy()
    }

    /**
     * 广度优先收集**目标应用窗口**的文本节点。
     *
     * 必须按包名过滤：[windows] 会返回屏幕上所有可交互窗口（系统状态栏、最近任务、
     * 以及用户刚切过去的其他应用，包括本应用自己的设置页）。不过滤会读到「前台支付识别（读屏）」
     * 这类本应用文案，既会误判成支付页，也越过了"只读微信/支付宝"的承诺。
     *
     * 同时遍历 [rootInActiveWindow] 与所有窗口的根节点：支付结果页常以对话框/新窗口出现，
     * 只读活动窗口可能拿到的是底下的聊天页。
     *
     * 限制节点数是为了在异常页面（超长聊天列表、RecyclerView）上不至于卡住主线程；
     * 支付结果页节点很少，200 足够覆盖。
     */
    private fun readWindowTexts(packageName: String, source: AccessibilityNodeInfo?): WindowSnapshot? {
        val roots = ArrayList<AccessibilityNodeInfo>(4)
        // 事件源节点最精确：它一定属于刚才发生变化的那个页面。
        source?.takeIf { it.belongsTo(packageName) }?.let(roots::add)
        runCatching { rootInActiveWindow }.getOrNull()
            ?.takeIf { it.belongsTo(packageName) }
            ?.let(roots::add)
        runCatching { windows }.getOrNull()?.forEach { window ->
            runCatching { window.root }.getOrNull()
                ?.takeIf { it.belongsTo(packageName) }
                ?.let(roots::add)
        }
        if (roots.isEmpty()) return null

        // 同一节点可能出现在多个窗口里，用 Set 去重，避免备注/判定被重复文本干扰。
        val texts = LinkedHashSet<String>()
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        roots.forEach(queue::addLast)

        var visited = 0
        var childCount = 0
        while (queue.isNotEmpty() && visited < MAX_NODES) {
            val node = queue.removeFirst()
            visited++

            node.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let(texts::add)
            node.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let(texts::add)

            for (index in 0 until node.childCount) {
                // 节点可能已经失效（页面正在切换），单点失败不应中断整次读取。
                runCatching { node.getChild(index) }.getOrNull()?.let { child ->
                    childCount++
                    queue.addLast(child)
                }
            }
        }
        return WindowSnapshot(texts.toList(), roots.size, childCount)
    }

    /**
     * 一次窗口读取的结果。
     *
     * [rootCount] 与 [childCount] 只用于自检：`texts` 为空时能区分
     * 「拿到根节点但没有任何子节点」（页面自绘/WebView 未暴露）和「有子节点但没有文本」。
     */
    private data class WindowSnapshot(
        val texts: List<String>,
        val rootCount: Int,
        val childCount: Int,
    )

    /**
     * 节点是否属于目标应用。
     *
     * 微信部分页面（WebView / SurfaceView 承载）根节点的 `packageName` 为 null，
     * 直接比较包名会把这些节点全部排除，表现为 `texts=-1`。
     * 此时信任事件来源：能进到这里的只有微信/支付宝的事件（由 `accessibility_service_config.xml`
     * 的 packageNames 限定），并且其他应用（包括本应用设置页）的根节点包名不会是 null。
     */
    private fun AccessibilityNodeInfo.belongsTo(packageName: String): Boolean {
        val actual = this.packageName?.toString() ?: return true
        return actual == packageName
    }

    /** 自检用：屏幕上所有可交互窗口的包名，用于判断"读不到"时被哪个窗口挡住了。 */
    private fun windowPackages(): List<String> =
        runCatching { windows }.getOrNull()?.mapNotNull { window ->
            runCatching { window.root?.packageName?.toString() }.getOrNull()
        }?.distinct().orEmpty()

    /** 只保留窗口内的记录，避免用户长时间使用后 Map 无限增长。 */
    private fun pruneHandledPages(now: Long) {
        handledPages.entries.removeAll { now - it.value > DEDUPE_WINDOW_MILLIS }
    }

    private companion object {
        const val TAG = "UconomyAccessibility"
        const val MAX_NODES = 200

        /** 内容变化的最小扫描间隔：支付页出现后的下一次回调仍在，不会因此漏记。 */
        const val MIN_SCAN_INTERVAL_MILLIS = 500L

        /** 日志里最多输出多少个文本节点：聊天页可能有 200 个，全打会淹没关键信息。 */
        const val LOG_TEXT_LIMIT = 30

        /** 自检里保留的文本样本节点数：足以判断"读到的是哪个页面"。 */
        const val EVENT_SAMPLE_NODES = 5

        /** 页面切换后延迟补扫的时间：等渲染完成，避免只读到 3 个节点。 */
        const val FOLLOW_UP_SCAN_DELAY_MILLIS = 400L

        /** 补扫间隔与次数：微信文本常在事件后 1–2 秒才进入无障碍树，约 5 秒内多扫几次。 */
        const val FOLLOW_UP_INTERVAL_MILLIS = 800L
        const val FOLLOW_UP_MAX_ATTEMPTS = 6

        /** 补扫不是系统事件，用 -1 标记，自检里一眼能看出是补扫。 */
        const val FOLLOW_UP_EVENT_TYPE = -1

        /**
         * 3 分钟：支付结果页通常停留几十秒，这个窗口足以挡住反复回调，
         * 又不会把「半小时后同商户同金额的第二笔」误判成重复。
         */
        const val DEDUPE_WINDOW_MILLIS = 3 * 60 * 1000L
    }
}

/**
 * 无障碍权限的检测与跳转。
 *
 * 与通知使用权一样，无障碍只能由用户在系统设置里手动开启，
 * 没有 runtime 权限 API，代码只能检测 + 引导。
 */
object AccessibilityAccess {

    fun isGranted(context: Context): Boolean {
        val manager = context.getSystemService(AccessibilityManager::class.java) ?: return false
        val expected = ComponentName(context, PayPageAccessibilityService::class.java)
        return manager
            .getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
            .any { info ->
                val serviceInfo = info.resolveInfo.serviceInfo
                serviceInfo.packageName == expected.packageName &&
                    serviceInfo.name == expected.className
            }
    }

    /** 只能打开「已安装的无障碍服务」总列表，无法直接定位到本应用条目。 */
    fun settingsIntent(): Intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
}
