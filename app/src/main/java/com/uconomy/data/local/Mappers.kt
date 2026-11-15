package com.uconomy.data.local

import com.uconomy.data.local.entity.BillEntity
import com.uconomy.data.local.entity.CategoryEntity
import com.uconomy.data.local.entity.NotificationEventEntity
import com.uconomy.data.local.entity.AiMessageEntity
import com.uconomy.data.local.entity.AiSessionEntity
import com.uconomy.data.model.AiMessage
import com.uconomy.data.model.AiSession
import com.uconomy.data.model.Bill
import com.uconomy.data.model.Category
import com.uconomy.data.model.NotificationEvent

/**
 * Entity ↔ 领域模型 的相互转换。
 *
 * 分开存放的原因：领域模型（`data/model`）不依赖 Room，Room 类型不出现在 Repository 之外，
 * 这样领域模型可以被纯 JVM 单测直接使用，也方便将来换存储实现。
 */
internal fun BillEntity.toDomain(): Bill = Bill(
    id = id,
    amount = amount,
    category = category,
    time = time,
    isIncome = isIncome,
    note = note,
    source = source,
    status = status,
    externalKey = externalKey,
    appSource = appSource,
)

internal fun Bill.toEntity(): BillEntity = BillEntity(
    id = id,
    amount = amount,
    category = category,
    time = time,
    isIncome = isIncome,
    note = note,
    source = source,
    status = status,
    externalKey = externalKey,
    appSource = appSource,
)

internal fun CategoryEntity.toDomain(): Category = Category(
    id = id,
    name = name,
    isIncome = isIncome,
    isPreset = isPreset,
    sortOrder = sortOrder,
    emoji = emoji,
)

internal fun NotificationEventEntity.toDomain(): NotificationEvent = NotificationEvent(
    id = id,
    notificationKey = notificationKey,
    appSource = appSource,
    packageName = packageName,
    title = title,
    text = text,
    postedTime = postedTime,
    outcome = outcome,
    billId = billId,
    createdAt = createdAt,
)

internal fun AiSessionEntity.toDomain(): AiSession = AiSession(
    id = id,
    title = title,
    summary = summary,
    summaryUpToMessageId = summaryUpToMessageId,
    createdAt = createdAt,
    lastMessageAt = lastMessageAt,
)

internal fun AiSession.toEntity(): AiSessionEntity = AiSessionEntity(
    id = id,
    title = title,
    summary = summary,
    summaryUpToMessageId = summaryUpToMessageId,
    createdAt = createdAt,
    lastMessageAt = lastMessageAt,
)

internal fun AiMessageEntity.toDomain(): AiMessage = AiMessage(
    id = id,
    sessionId = sessionId,
    role = role,
    content = content,
    toolCallsJson = toolCallsJson,
    toolCallId = toolCallId,
    actionsJson = actionsJson,
    archived = archived,
    createdAt = createdAt,
)

internal fun AiMessage.toEntity(): AiMessageEntity = AiMessageEntity(
    id = id,
    sessionId = sessionId,
    role = role,
    content = content,
    toolCallsJson = toolCallsJson,
    toolCallId = toolCallId,
    actionsJson = actionsJson,
    archived = archived,
    createdAt = createdAt,
)
