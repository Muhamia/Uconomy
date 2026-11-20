package com.uconomy.data.model

import kotlinx.serialization.Serializable

/**
 * 一条 AI 会话（右侧会话列表里的一行）。
 *
 * [summary] 与 [summaryUpToMessageId] 只有在用户手动压缩后才有值：
 * 摘要覆盖到 id ≤ [summaryUpToMessageId] 的消息，那些消息会被标记 `archived`，不再进入上下文。
 */
data class AiSession(
    val id: Long = 0,
    val title: String,
    val summary: String = "",
    val summaryUpToMessageId: Long = 0,
    val createdAt: Long,
    val lastMessageAt: Long,
) {
    companion object {
        const val MAX_TITLE_LENGTH = 20
        private const val DEFAULT_TITLE = "新对话"

        /** 会话标题默认取首条用户消息的纯文本前缀，避免把工具 JSON 写进列表。 */
        fun titleFrom(text: String): String {
            val normalized = text.trim().replace(Regex("\\s+"), " ")
            if (normalized.isEmpty()) return DEFAULT_TITLE
            return normalized.codePointPrefix(MAX_TITLE_LENGTH)
        }
    }
}

/**
 * 对话消息。
 *
 * 工具调用、待确认卡片都以 JSON 文本保存，而不是在数据层建模：
 * 这两者的结构跟随模型协议变化，数据层只负责原样存取，解析交给 `data/ai`。
 * 这样改协议时不需要动数据库。
 */
data class AiMessage(
    val id: Long = 0,
    val sessionId: Long,
    val role: String,
    val content: String = "",
    val toolCallsJson: String? = null,
    val toolCallId: String? = null,
    val actionsJson: String? = null,
    val archived: Boolean = false,
    val createdAt: Long,
) {
    companion object {
        const val ROLE_USER = "user"
        const val ROLE_ASSISTANT = "assistant"
        const val ROLE_TOOL = "tool"
        const val ROLE_SYSTEM = "system"

        val ROLES = setOf(ROLE_USER, ROLE_ASSISTANT, ROLE_TOOL, ROLE_SYSTEM)
    }
}

/**
 * AI 想对账目或设置做的一次写操作。
 *
 * 写工具**不会**直接落库，只产出一张卡片；用户点确认后才由 `AiRepository` 转成
 * Repository / SettingsGateway 调用。状态随消息一起持久化，杀掉进程再回来仍可确认。
 */
@Serializable
data class PendingAction(
    /** add / update / delete / setting。 */
    val type: String,
    val status: String = STATUS_PENDING,
    /** update / delete 必填；add 为 null。 */
    val billId: Long? = null,
    val amount: Double? = null,
    val category: String? = null,
    /** 交易时间（毫秒）。模型只给日期，具体时刻由工具层补。 */
    val time: Long? = null,
    val isIncome: Boolean? = null,
    val note: String = "",
    /** setting 卡片的目标键，取值见 `SettingsGuide.settings`。 */
    val settingKey: String? = null,
    /** setting 卡片的新值，已由工具层规范化。 */
    val settingValue: String? = null,
) {
    val isPending: Boolean get() = status == STATUS_PENDING

    val isSetting: Boolean get() = type == TYPE_SETTING

    companion object {
        const val TYPE_ADD = "add"
        const val TYPE_UPDATE = "update"
        const val TYPE_DELETE = "delete"
        const val TYPE_SETTING = "setting"

        const val STATUS_PENDING = "pending"
        const val STATUS_CONFIRMED = "confirmed"
        const val STATUS_DISMISSED = "dismissed"

        val TYPES = setOf(TYPE_ADD, TYPE_UPDATE, TYPE_DELETE, TYPE_SETTING)
    }
}

/** 按 Unicode 码点截断，避免把 emoji 劈成半个字符。 */
internal fun String.codePointPrefix(maxCodePoints: Int): String {
    if (maxCodePoints <= 0) return ""
    var count = 0
    var index = 0
    while (index < length && count < maxCodePoints) {
        index += Character.charCount(Character.codePointAt(this, index))
        count++
    }
    return substring(0, index)
}
