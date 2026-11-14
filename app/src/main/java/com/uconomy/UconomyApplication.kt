package com.uconomy

import android.app.Application
import com.uconomy.di.AppContainer

/**
 * 应用入口。
 *
 * 职责只有一件：创建并持有 [AppContainer]。
 * Repository 必须全局唯一，否则每处 `new` 一个就会重复打开数据库、重复建连接池，
 * 还会让 Room 的 Flow 各自监听不同的实例。
 *
 * UI 层获取依赖：
 * ```kotlin
 * val repo = (application as UconomyApplication).container.ledgerRepository
 * ```
 *
 * 测试中不走这里：单测直接用 `UconomyDatabase.buildInMemory()` 建独立的库，
 * 每个用例互不影响。
 */
class UconomyApplication : Application() {

    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        // 冷启动时补一次重排：用户可能强停过程序、或系统清理过闹钟，
        // 而开机广播不一定会再来（部分 ROM 会拦截）。这里幂等，重复设同一时刻无副作用。
        container.reminderScheduler.reschedule()
    }
}
