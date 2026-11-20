package com.uconomy

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.uconomy.ui.navigation.UconomyApp
import com.uconomy.ui.theme.UconomyTheme

/**
 * 应用唯一的 Activity。
 *
 * 按架构约定（严格 UDF），这里只做两件事：
 * 1. 从 [UconomyApplication.container] 取出全局唯一的 Repository；
 * 2. 建立 Compose 内容树。
 *
 * 不写任何业务逻辑、不直接读写 Room：数据全部经由 Repository，
 * UI 只消费 ViewModel 暴露的 State 并向上发送事件。
 */
class MainActivity : ComponentActivity() {

    /**
     * 通知点击带来的目标路由。用 state 而非普通字段：
     * 进程已存在时走 onNewIntent，Activity 不会重新 setContent，
     * 只有 state 变化才能让 Compose 重新执行导航副作用。
     */
    private var startRoute by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val container = (application as UconomyApplication).container
        val repository = container.ledgerRepository
        val incomingRoute = intent?.getStringExtra(EXTRA_START_ROUTE)
        // 从通知进入时主动清掉本应用的通知：autoCancel 在部分 ROM 上不可靠，
        // 而记账通知又延迟 1 秒由闹钟发出，可能在点击之后才出现。
        if (incomingRoute != null) container.autoRecordNotifier.cancelAll()
        startRoute = incomingRoute

        setContent {
            UconomyTheme {
                UconomyApp(
                    repository = repository,
                    autoRecordSettings = container.autoRecordSettings,
                    noticeGate = container.noticeGate,
                    reminderScheduler = container.reminderScheduler,
                    aiRepository = container.aiRepository,
                    aiSettings = container.aiSettings,
                    secretStore = container.secretStore,
                    chatClient = container.chatClient,
                    memoryStore = container.memoryStore,
                    startRoute = startRoute,
                    onStartRouteConsumed = { startRoute = null },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        // 复用已在栈顶的实例时，只有这里能拿到新的跳转目标。
        intent.getStringExtra(EXTRA_START_ROUTE)?.let { route ->
            (application as? UconomyApplication)?.container?.autoRecordNotifier?.cancelAll()
            startRoute = route
        }
    }

    companion object {
        const val EXTRA_START_ROUTE = "com.uconomy.extra.START_ROUTE"
    }
}
