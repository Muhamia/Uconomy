package com.uconomy.data.model

import java.math.BigDecimal
import java.math.RoundingMode

/**
 * 金额工具。
 *
 * 设计书要求「所有金额结果四舍五入到两位小数」，并且 `add` 时
 * 「amount 先四舍五入到分且结果大于 0」。
 *
 * 用 [BigDecimal.valueOf] 而不是 `BigDecimal(double)`：前者按 `Double.toString` 的
 * 十进制字面量构造，能避免 `0.1 + 0.2 = 0.30000000000000004` 这类二进制误差被放大。
 */
internal object Money {

    private const val SCALE = 2

    /** 四舍五入到分（HALF_UP，即 0.005 → 0.01）。 */
    fun roundToCents(value: Double): Double =
        BigDecimal.valueOf(value).setScale(SCALE, RoundingMode.HALF_UP).toDouble()

    /** 判断四舍五入到分之后是否仍为正数。 */
    fun isPositiveAfterRounding(value: Double): Boolean {
        if (value.isNaN() || value.isInfinite()) return false
        return BigDecimal.valueOf(value).setScale(SCALE, RoundingMode.HALF_UP) > BigDecimal.ZERO
    }
}
