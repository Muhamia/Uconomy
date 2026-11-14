package com.uconomy.data.model

/**
 * 待入库的通知快照。
 *
 * 由 `NotificationListenerService` 从 `StatusBarNotification` 中提取，
 * 数据层不依赖任何 Android 通知 API，便于纯 JVM 单测。
 */
data class IncomingNotification(
    val notificationKey: String,
    val packageName: String,
    val title: String,
    val text: String,
    /** 通知时间（毫秒）。真实交易发生时间取它，而不是入库时间。 */
    val postedTime: Long,
)

/** [LedgerRepository.ingestNotification] 的结果，调用方据此决定是否提示/刷新。 */
sealed interface IngestResult {

    /** 非目标包名或不含交易关键字：不落库。 */
    data object NotRelevant : IngestResult

    /** 通知过旧（超过保护窗口）：不落库，避免首次绑定监听时把历史交易拉进来。 */
    data object Stale : IngestResult

    /** 同一 notificationKey 已处理过；[billId] 非空表示早前已生成账单。 */
    data class Duplicate(val billId: Long?) : IngestResult

    /** 解析成功并已生成待分类账单。 */
    data class Parsed(val eventId: Long, val billId: Long) : IngestResult

    /** 命中交易关键字但信息不足，已进入「无法识别」列表。 */
    data class NeedsManual(val eventId: Long) : IngestResult

    /** 已知可忽略（退款/收益等），仅保留样本。 */
    data class Ignored(val eventId: Long) : IngestResult
}
