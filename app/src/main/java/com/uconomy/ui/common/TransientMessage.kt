package com.uconomy.ui.common

import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** 一次性提示的可见时长（毫秒）。 */
const val MESSAGE_VISIBLE_MILLIS = 3_000L

/**
 * 一次性提示文案 + 产生时刻。
 *
 * 为什么要带上时刻：Snackbar 的计时挂在协程上，页面被切走时协程被取消、计时随之停住；
 * 而消息本身留在 UiState 里（ViewModel 活得比页面久），回到页面就会再完整播一遍——
 * 用户看到的现象就是"提示还在"。带上产生时刻后，页面可以按**系统时间**算出剩余可见时长。
 */
data class TransientMessage(
    val text: String,
    val createdAt: Long = System.currentTimeMillis(),
)

/** 剩余可见时长：`<= 0` 表示已过期，不应再显示。 */
fun TransientMessage.remainingVisibleMillis(now: Long = System.currentTimeMillis()): Long =
    MESSAGE_VISIBLE_MILLIS - (now - createdAt)

/**
 * 显示一次性提示：按系统时间算剩余时长，最多 3 秒后自动关闭。
 *
 * 不用 `SnackbarDuration.Short` 是因为它的计时由协程驱动，切走页面时会一起被取消；
 * 这里用"产生时刻 + 剩余时长"自行计时，所以切走再回来只会显示剩下的时间，过期的直接不显示。
 *
 * 调用约定：**先**把 UiState 里的消息消费掉（`onEvent(XxxShown)`）再调用本函数，
 * 否则消息会在下次进入页面时重播。
 */
suspend fun SnackbarHostState.showTransientMessage(message: TransientMessage) {
    val remaining = message.remainingVisibleMillis()
    if (remaining <= 0L) return
    coroutineScope {
        launch {
            delay(remaining)
            // 只关自己这条：期间可能已经有新提示顶上来，不能把别人的计时一起掐掉。
            if (currentSnackbarData?.visuals?.message == message.text) {
                currentSnackbarData?.dismiss()
            }
        }
        showSnackbar(message = message.text, duration = SnackbarDuration.Indefinite)
    }
}
