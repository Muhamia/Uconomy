package com.uconomy.data.local.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * 通知事件表：记录「来自微信/支付宝且命中交易关键字」的每一条通知。
 *
 * 为什么独立于 `bills`：
 * - 事件没有金额、没有收支方向，塞进 `bills` 需要绕过 `amount > 0`、`isIncome` 必填、
 *   `pending` 必须空分类等一串校验，还会污染统计口径。
 * - 一张表同时服务三个目的：解析成功→生成账单、解析失败→「无法识别」提示、
 *   已知可忽略（退款/收益）→ 保留样本供后续补规则。
 *
 * 索引设计：
 * - `notificationKey`（唯一）：`StatusBarNotification.key` 在同一条通知被更新时保持不变，
 *   用它可以做到「更新而非插入」，从源头杜绝重复账单。
 * - `(outcome, postedTime)`：待处理列表与今日捕获计数都是「按结果过滤 + 按时间排序」。
 */
@Entity(
    tableName = "notification_events",
    indices = [
        Index(value = ["notificationKey"], unique = true),
        Index(value = ["outcome", "postedTime"]),
    ],
)
data class NotificationEventEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val notificationKey: String,
    /** wechat / alipay。 */
    val appSource: String,
    val packageName: String,
    val title: String,
    val text: String,
    /** 通知时间（毫秒），作为账单交易时间。 */
    val postedTime: Long,
    /** parsed / needs_manual / ignored。 */
    val outcome: String,
    /** 解析成功时关联的账单 id；其余情况为 null。 */
    val billId: Long? = null,
    /** 入库时间（毫秒），用于清理策略。 */
    val createdAt: Long,
)
