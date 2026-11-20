package com.uconomy.di

import android.content.Context
import com.uconomy.data.ai.AiRepository
import com.uconomy.data.ai.AiSettings
import com.uconomy.data.ai.AndroidSettingsGateway
import com.uconomy.data.ai.ChatClient
import com.uconomy.data.ai.ChatEngine
import com.uconomy.data.ai.Compressor
import com.uconomy.data.ai.OpenAiChatClient
import com.uconomy.data.ai.MemoryStore
import com.uconomy.data.ai.SecretStore
import com.uconomy.data.ai.SettingsGateway
import com.uconomy.data.ai.ToolExecutor
import com.uconomy.data.local.UconomyDatabase
import com.uconomy.data.repository.LedgerRepository
import com.uconomy.data.settings.AutoRecordSettings
import com.uconomy.data.settings.NoticeGate
import com.uconomy.notification.AiMissedRecordWorker
import com.uconomy.notification.AutoRecordNotifier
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

    /** 「功能未开启」弹窗的「不再显示」标记；与功能配置分开存，见 [NoticeGate]。 */
    val noticeGate: NoticeGate by lazy { NoticeGate(applicationContext) }

    /**
     * 每日提醒链路：闹钟调度 → 广播落点 → 编排（查待归类数、发通知）。
     *
     * 服务/广播接收器没有 ViewModel 可以注入，只能从 Application 的容器里取，
     * 所以这些也必须是单例，避免每次广播都新建一份。
     */
    val reminderNotifier: ReminderNotifier by lazy { ReminderNotifier(applicationContext) }

    /** 自动记账成功后的即时通知：逐笔一条，与每日提醒的汇总通知互不覆盖。 */
    val autoRecordNotifier: AutoRecordNotifier by lazy { AutoRecordNotifier(applicationContext) }

    val reminderScheduler: ReminderScheduler by lazy {
        ReminderScheduler(applicationContext, autoRecordSettings) {
            // 只开 AI 漏记、关掉自动记账时，闹钟仍要保留。
            val ai = aiSettings.current
            ai.enabled && ai.missedReminderEnabled && ai.privacyAccepted && secretStore.hasKey()
        }
    }

    val dailyReminderRunner: DailyReminderRunner by lazy {
        DailyReminderRunner(
            repository = ledgerRepository,
            settings = autoRecordSettings,
            notifier = reminderNotifier,
            scheduler = reminderScheduler,
            scheduleAiMissedRecord = {
                val ai = aiSettings.current
                // 四道闸：总开关、漏记开关、隐私同意、已配置 Key。任一不满足都不排任务。
                if (ai.enabled && ai.missedReminderEnabled && ai.privacyAccepted &&
                    secretStore.hasKey()
                ) {
                    AiMissedRecordWorker.enqueue(applicationContext)
                }
            },
        )
    }

    // ---- AI ----

    /** AI 总开关、模型配置与启动页设置。设置页、对话页、后台 Worker 共用同一实例。 */
    val aiSettings: AiSettings by lazy { AiSettings(applicationContext) }

    /** API Key 的加密存取；Key 明文不进入内存快照，也不写日志。 */
    val secretStore: SecretStore by lazy { SecretStore(applicationContext) }

    /** 长期记忆文件（ai_memory/profile.md）。切片 2 起由 write_memory 工具写入。 */
    val memoryStore: MemoryStore by lazy { MemoryStore(applicationContext) }

    val chatClient: ChatClient by lazy { OpenAiChatClient(aiSettings, secretStore) }

    /**
     * AI 修改设置的出口：读当前快照、写单个键，并在影响提醒时立刻重排闹钟。
     *
     * 与设置页共用同一批 SharedPreferences 实例，所以 AI 改完开关后，
     * 已经打开的设置页会通过 `StateFlow` 自动刷新，不会出现两份不一致的状态。
     */
    val settingsGateway: SettingsGateway by lazy {
        AndroidSettingsGateway(
            aiSettings = aiSettings,
            autoSettings = autoRecordSettings,
            hasApiKey = { secretStore.hasKey() },
            reschedule = { reminderScheduler.reschedule() },
        )
    }

    /**
     * 对话域入口。和 [ledgerRepository] 一样只创建一次：
     * 它持有 DAO 与引擎，重复创建会让 Room 的 Flow 各自监听不同实例。
     */
    val aiRepository: AiRepository by lazy {
        AiRepository(
            db = database,
            ledger = ledgerRepository,
            settings = aiSettings,
            secrets = secretStore,
            engine = ChatEngine(
                chatClient,
                ToolExecutor(ledgerRepository, memoryStore, settings = settingsGateway),
            ),
            memoryStore = memoryStore,
            compressor = Compressor(chatClient),
            settingsGateway = settingsGateway,
        )
    }
}
