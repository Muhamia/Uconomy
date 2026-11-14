package com.uconomy.data.model

/**
 * 通知事件（领域模型）：一条来自微信/支付宝、且命中交易关键字的通知。
 *
 * 与 [Bill] 分开的原因：事件没有金额与收支方向，且需要保存「解析失败/已忽略」的原始样本，
 * 供“无法识别”提示与解析规则迭代使用。
 *
 * 约定：
 * - [notificationKey] 全局唯一，同一条通知被系统更新时保持不变，用于「更新而非插入」。
 * - [outcome] 为 [OUTCOME_PARSED] 时 [billId] 必须非空；其余情况必须为空。
 */
data class NotificationEvent(
    val id: Long = 0,
    val notificationKey: String,
    val appSource: String,
    val packageName: String,
    val title: String,
    val text: String,
    val postedTime: Long,
    val outcome: String,
    val billId: Long? = null,
    val createdAt: Long = 0,
) {
    companion object {
        /** 解析成功，已生成待分类账单。 */
        const val OUTCOME_PARSED = "parsed"

        /** 命中交易关键字，但金额或收支方向无法确定，等待用户手动补录。 */
        const val OUTCOME_NEEDS_MANUAL = "needs_manual"

        /** 已知可忽略：退款、退货、理财收益、利息、报销、提现。 */
        const val OUTCOME_IGNORED = "ignored"

        val OUTCOMES: Set<String> = setOf(OUTCOME_PARSED, OUTCOME_NEEDS_MANUAL, OUTCOME_IGNORED)
    }
}
