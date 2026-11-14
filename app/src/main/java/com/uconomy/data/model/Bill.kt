package com.uconomy.data.model

/**
 * 账单条目（领域模型）。
 *
 * 与设计书 3.1.1 完全一致：字段名、类型、默认值、含义均不做改动。
 *
 * 约定：
 * - [amount] 单位元，恒为正数；收支方向由 [isIncome] 决定，禁止用负数表示支出。
 * - [time] 是交易**实际发生时间**（毫秒时间戳），不是录入时间。
 * - [category] 存的是分类**名称**而不是 id，因此分类改名时由后端在同一事务内同步账单。
 * - [status] 为 [STATUS_PENDING] 时 [category] 必须为空串，且该条目不计入任何统计。
 * - [externalKey] 为通知去重键，非空时全局唯一。
 * - [appSource] 标记通知来源（微信/支付宝），手动录入为 null。
 */
data class Bill(
    val id: Long = 0,
    val amount: Double,
    val category: String,
    val time: Long,
    val isIncome: Boolean,
    val note: String = "",
    val source: String = "manual",
    val status: String = "confirmed",
    val externalKey: String? = null,
    val appSource: String? = null,
) {
    companion object {
        /** 已确认：参与列表、日历与所有统计。 */
        const val STATUS_CONFIRMED = "confirmed"

        /** 待归类/未归类：只出现在待归类页，不参与任何统计。 */
        const val STATUS_PENDING = "pending"

        /** 手动录入。 */
        const val SOURCE_MANUAL = "manual"

        /** 通知自动录入，必须携带 [externalKey]。 */
        const val SOURCE_NOTIFICATION = "notification"

        /**
         * 读屏自动录入（前台支付）：微信/支付宝把支付结果页显示在屏幕上时，
         * 无障碍服务读取页面文本生成待归类账单。
         *
         * 与 [SOURCE_NOTIFICATION] 分开存，是为了在排查时能区分「通知抓到的」和「读屏抓到的」，
         * 也让用户能判断要不要为了前台支付去开无障碍权限。
         */
        const val SOURCE_ACCESSIBILITY = "accessibility"

        /** 自然语言解析后确认录入。 */
        const val SOURCE_AI = "ai"

        /** 通知来源：微信。 */
        const val APP_SOURCE_WECHAT = "wechat"

        /** 通知来源：支付宝。 */
        const val APP_SOURCE_ALIPAY = "alipay"

        /** 允许的通知来源取值；手动录入等场景为 null。 */
        val APP_SOURCES: Set<String> = setOf(APP_SOURCE_WECHAT, APP_SOURCE_ALIPAY)

        /** 备注最大长度。 */
        const val NOTE_MAX_LENGTH = 200

        /** 允许的取值，用于校验。 */
        val SOURCES: Set<String> =
            setOf(SOURCE_MANUAL, SOURCE_NOTIFICATION, SOURCE_ACCESSIBILITY, SOURCE_AI)
        val STATUSES: Set<String> = setOf(STATUS_CONFIRMED, STATUS_PENDING)
    }
}
