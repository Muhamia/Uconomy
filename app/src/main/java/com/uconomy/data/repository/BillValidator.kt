package com.uconomy.data.repository

import com.uconomy.data.model.Bill
import com.uconomy.data.model.Money
import com.uconomy.data.model.UconomyException

/**
 * 账单入参校验（设计书 3.3）。
 *
 * 只做**与数据库无关**的校验，保持纯函数、可直接单测；
 * 分类是否存在、externalKey 是否重复这类需要查询数据库的规则，由 Repository 负责。
 */
internal object BillValidator {

    /**
     * 规范化：把金额四舍五入到分，并把空白 externalKey 视为 null。
     *
     * 设计书要求「amount 先四舍五入到分且结果大于 0」，因此校验必须在规范化之后进行。
     */
    fun normalize(bill: Bill): Bill = bill.copy(
        amount = Money.roundToCents(bill.amount),
        externalKey = bill.externalKey?.takeIf { it.isNotEmpty() },
    )

    fun validateForAdd(bill: Bill) {
        if (bill.id != 0L) {
            throw UconomyException.InvalidArgument("新增账单时 id 必须为 0，实际为 ${bill.id}")
        }
        validateCommon(bill)
    }

    fun validateForUpdate(bill: Bill) {
        if (bill.id <= 0L) {
            throw UconomyException.InvalidArgument("修改账单时 id 必须为已存在的正数，实际为 ${bill.id}")
        }
        validateCommon(bill)
    }

    private fun validateCommon(bill: Bill) {
        if (!Money.isPositiveAfterRounding(bill.amount)) {
            throw UconomyException.InvalidArgument("金额必须大于 0（单位：元，正数代表金额大小，收支方向由 isIncome 决定）")
        }
        if (bill.time <= 0L) {
            throw UconomyException.InvalidArgument("交易时间 time 必须是正的毫秒时间戳，实际为 ${bill.time}")
        }
        if (bill.note.length > Bill.NOTE_MAX_LENGTH) {
            throw UconomyException.InvalidArgument("备注长度不能超过 ${Bill.NOTE_MAX_LENGTH} 字，实际为 ${bill.note.length}")
        }
        if (bill.source !in Bill.SOURCES) {
            throw UconomyException.InvalidArgument("source 取值非法：${bill.source}，只允许 ${Bill.SOURCES.joinToString()}")
        }
        if (bill.status !in Bill.STATUSES) {
            throw UconomyException.InvalidArgument("status 取值非法：${bill.status}，只允许 ${Bill.STATUSES.joinToString()}")
        }

        when (bill.status) {
            Bill.STATUS_CONFIRMED -> if (bill.category.isBlank()) {
                throw UconomyException.InvalidArgument("status = confirmed 时 category 不能为空")
            }

            Bill.STATUS_PENDING -> if (bill.category.isNotEmpty()) {
                throw UconomyException.InvalidArgument("status = pending 时 category 必须为空串，实际为「${bill.category}」")
            }
        }

        if (bill.source == Bill.SOURCE_NOTIFICATION && bill.externalKey.isNullOrEmpty()) {
            throw UconomyException.InvalidArgument("source = notification 时必须携带 externalKey 用于去重")
        }
        if (bill.appSource != null && bill.appSource !in Bill.APP_SOURCES) {
            throw UconomyException.InvalidArgument(
                "appSource 取值非法：${bill.appSource}，只允许 ${Bill.APP_SOURCES.joinToString()} 或 null",
            )
        }
    }
}
