package com.uconomy.di

import android.content.Context
import com.uconomy.data.local.UconomyDatabase
import com.uconomy.data.repository.LedgerRepository
import com.uconomy.data.settings.AutoRecordSettings
import com.uconomy.notification.DailyReminderRunner
import com.uconomy.notification.ReminderNotifier
import com.uconomy.notification.ReminderScheduler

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

    /**
     * 自动记账设置。监听服务与设置页共用同一实例：
     * 服务要同步读 `current`，设置页要订阅 `config` 的 Flow。
     */
    val autoRecordSettings: AutoRecordSettings by lazy { AutoRecordSettings(applicationContext) }

    /**
     * 每日提醒链路：闹钟调度 → 广播落点 → 编排（查待归类数、发通知）。
     *
     * 服务/广播接收器没有 ViewModel 可以注入，只能从 Application 的容器里取，
     * 所以这些也必须是单例，避免每次广播都新建一份。
     */
    val reminderNotifier: ReminderNotifier by lazy { ReminderNotifier(applicationContext) }

    val reminderScheduler: ReminderScheduler by lazy {
        ReminderScheduler(applicationContext, autoRecordSettings)
    }

    val dailyReminderRunner: DailyReminderRunner by lazy {
        DailyReminderRunner(
            repository = ledgerRepository,
            settings = autoRecordSettings,
            notifier = reminderNotifier,
            scheduler = reminderScheduler,
        )
    }
}
