package com.uconomy.di

import android.content.Context
import com.uconomy.data.local.UconomyDatabase
import com.uconomy.data.repository.LedgerRepository

/**
 * 极简手工依赖注入容器（对应 Android 官方「Manual dependency injection」指南）。
 *
 * 为什么不用 Hilt：本模块只有一条依赖链 `Database → Repository`，
 * 手写容器足够清晰，也便于在测试里用 `UconomyDatabase.buildInMemory()` 替换。
 *
 * 用法：在 `Application` 中创建一份并全局复用，让 Repository 保持单例，
 * **不要**在 Activity/Composable 里重复创建（会重复开库、重复建连接池）。
 *
 * ```kotlin
 * class UconomyApplication : Application() {
 *     lateinit var container: AppContainer
 *         private set
 *
 *     override fun onCreate() {
 *         super.onCreate()
 *         container = AppContainer(this)
 *     }
 * }
 * ```
 */
class AppContainer(context: Context) {

    private val applicationContext: Context = context.applicationContext

    /** 懒加载：首次使用数据层时才打开数据库，减少冷启动开销。 */
    val database: UconomyDatabase by lazy { UconomyDatabase.build(applicationContext) }

    val ledgerRepository: LedgerRepository by lazy { LedgerRepository(database) }
}
