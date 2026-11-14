package com.uconomy.ui.common

/**
 * 按 **Unicode 码点** 截断字符串，最多保留 [maxCodePoints] 个字符。
 *
 * 为什么不用 `take(n)`：`String` 的索引是 UTF-16 单元，`🍜`、`🛍️` 这类字符要占 2 个单元，
 * 直接 `take(10)` 会带来两个问题：
 * 1. 一个 emoji 吃掉两个字的额度，用户明明只输了 6 个字就被拦住；
 * 2. 更糟的是可能切在代理对中间，留下孤立的半个字符，输入框里显示成 `�`，
 *    存进去之后列表里又显示成别的样子——表现为「输入的名字和显示的不一致」。
 *
 * 这里逐码点复制，保证截断点永远落在字符边界上。
 */
fun String.takeCodePoints(maxCodePoints: Int): String {
    if (maxCodePoints <= 0) return ""
    if (this.isEmpty()) return this

    var count = 0
    var index = 0
    while (index < length && count < maxCodePoints) {
        index += Character.charCount(codePointAt(index))
        count++
    }
    return if (index >= length) this else substring(0, index)
}

/** 按码点计算长度，与 [takeCodePoints] 的口径保持一致。 */
fun String.codePointLength(): Int = codePointCount(0, length)
