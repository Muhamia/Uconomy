package com.uconomy.ui.navigation

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Badge
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.dropUnlessResumed
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.uconomy.data.ai.AiRepository
import com.uconomy.data.ai.AiSettings
import com.uconomy.data.ai.AiStartPage
import com.uconomy.data.ai.ChatClient
import com.uconomy.data.ai.MemoryStore
import com.uconomy.data.ai.SecretStore
import com.uconomy.data.ai.SettingsGuide
import com.uconomy.data.repository.LedgerRepository
import com.uconomy.data.settings.AutoRecordSettings
import com.uconomy.data.settings.NoticeGate
import com.uconomy.notification.ReminderScheduler
import com.uconomy.ui.about.AboutRoute
import com.uconomy.ui.about.FaqRoute
import com.uconomy.ui.addbill.AddBillRoute
import com.uconomy.ui.bills.BillsRoute
import com.uconomy.ui.categories.CategoriesRoute
import com.uconomy.ui.chat.AiConfigRoute
import com.uconomy.ui.chat.AiMemoryRoute
import com.uconomy.ui.chat.ChatRoute
import com.uconomy.ui.classify.ClassifyRoute
import com.uconomy.ui.common.FeatureNoticeDialog
import com.uconomy.ui.common.missingFeatures
import com.uconomy.ui.editbill.EditBillRoute
import com.uconomy.ui.home.HomeRoute
import com.uconomy.ui.pending.PendingRoute
import com.uconomy.ui.settings.AiSettingsRoute
import com.uconomy.ui.settings.AutoRecordSettingsRoute
import com.uconomy.ui.settings.SettingsRoute
import com.uconomy.ui.unrecognized.UnrecognizedRoute
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

object Routes {
    const val HOME = "home"

    /** 账单页。[focusSearch] 为 true 时进入页面直接聚焦搜索框（首页搜索入口使用）。 */
    const val BILLS = "bills?focusSearch={focusSearch}"
    const val PENDING = "pending"
    const val SETTINGS = "settings"

    /** 设置二级页：自动记账的所有开关项。 */
    const val SETTINGS_AUTO_RECORD = "settings/auto_record"

    /** 设置二级页：AI 的开关项与 API 配置 / 记忆入口。 */
    const val SETTINGS_AI = "settings/ai"

    /** 新增/补录记账。note 用于「无法识别」页补录时预填通知原文。 */
    const val ADD_BILL = "add_bill?note={note}&time={time}&eventId={eventId}"
    const val CATEGORIES = "categories?isIncome={isIncome}"
    const val CLASSIFY = "classify?billId={billId}"

    /** 编辑已有账单：从账单页或首页的条目光标进入。 */
    const val EDIT_BILL = "edit_bill?billId={billId}"
    const val UNRECOGNIZED = "unrecognized"

    /** AI 对话：sessionId 为 0 表示由页面自行选择最近会话。 */
    const val CHAT = "chat?prompt={prompt}"

    /** AI 的接口地址 / 模型 / Key 配置页。 */
    const val AI_CONFIG = "ai_config"

    /** AI 长期记忆的查看 / 编辑页。 */
    const val AI_MEMORY = "ai_memory"

    /** 应用介绍：随包发布的说明文本，离线可读。 */
    const val ABOUT = "about"

    /** 使用说明QA：自动记账与 AI 的常见问题，同属随包发布的离线文本。 */
    const val FAQ = "faq"

    const val ARG_IS_INCOME = "isIncome"
    const val ARG_NOTE = "note"
    const val ARG_TIME = "time"
    const val ARG_EVENT_ID = "eventId"
    const val ARG_BILL_ID = "billId"
    const val ARG_PROMPT = "prompt"
    const val ARG_FOCUS_SEARCH = "focusSearch"

    fun categories(isIncome: Boolean): String = "categories?isIncome=$isIncome"

    fun bills(focusSearch: Boolean = false): String = "bills?focusSearch=$focusSearch"

    fun addBill(note: String = "", time: Long = 0L, eventId: Long = 0L): String =
        // 备注里可能出现 &、#、换行等字符，必须编码后再拼进路由，否则参数会被截断。
        "add_bill?note=${Uri.encode(note)}&time=$time&eventId=$eventId"

    fun classify(billId: Long): String = "classify?billId=$billId"

    fun editBill(billId: Long): String = "edit_bill?billId=$billId"

    fun chat(prompt: String = ""): String = "chat?prompt=" + Uri.encode(prompt)
}

/** 新增记账页从分类管理页接收「刚创建的分类名」的 SavedStateHandle key。 */
const val CREATED_CATEGORY_KEY = "created_category"

/** 分类页完成后回传给待归类页的结果 key（用于 Snackbar 与撤销）。 */
const val CLASSIFIED_BILL_ID_KEY = "classified_bill_id"
const val CLASSIFIED_CATEGORY_KEY = "classified_category"

private data class DrawerDestination(
    val route: String,
    val label: String,
    /** 抽屉实际导航用的地址：带可选参数的路由需要填充默认值才能 navigate。 */
    val navigateTo: () -> String = { route },
)

/**
 * 抽屉入口。
 *
 * AI 关闭时**不出现**「AI 对话」——开关的语义是「彻底隐藏」，而不是灰掉。
 * 其他页面不受影响，用户仍可正常记账。
 */
private fun drawerDestinations(aiEnabled: Boolean): List<DrawerDestination> = buildList {
    add(DrawerDestination(Routes.HOME, "首页"))
    add(DrawerDestination(Routes.BILLS, "账单") { Routes.bills() })
    add(DrawerDestination(Routes.PENDING, "待归类"))
    if (aiEnabled) add(DrawerDestination(Routes.CHAT, "AI 对话") { Routes.chat() })
    add(DrawerDestination(Routes.SETTINGS, "设置"))
    add(DrawerDestination(Routes.ABOUT, "应用介绍"))
    add(DrawerDestination(Routes.FAQ, "使用说明QA"))
}

/**
 * 只在当前页面处于 RESUMED 时才执行返回。
 *
 * 页面退场动画期间，旧页面的返回按钮仍可能收到点击；连续调用
 * `popBackStack()` 会把起始页一起弹出，NavHost 没有可渲染的目标，表现为白屏。
 * 注意必须在 `composable { }` 内调用，这样 [dropUnlessResumed] 取到的是
 * 该页面的 NavBackStackEntry 生命周期。
 */
@Composable
private fun safeBack(navController: NavHostController): () -> Unit =
    dropUnlessResumed { navController.popBackStack() }

/**
 * 应用导航根：抽屉 + NavHost。
 *
 * Activity 只负责注入 [LedgerRepository] 与自动记账设置，页面之间的跳转、抽屉状态都收在这里。
 */
@Composable
fun UconomyApp(
    repository: LedgerRepository,
    autoRecordSettings: AutoRecordSettings,
    noticeGate: NoticeGate,
    reminderScheduler: ReminderScheduler,
    aiRepository: AiRepository,
    aiSettings: AiSettings,
    secretStore: SecretStore,
    chatClient: ChatClient,
    memoryStore: MemoryStore,
    // 从提醒通知点进来时的目标路由；null 表示正常启动。
    startRoute: String? = null,
    onStartRouteConsumed: () -> Unit = {},
) {
    val navController = rememberNavController()
    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route
    val scope = rememberCoroutineScope()

    val aiConfig by aiSettings.config.collectAsStateWithLifecycle()
    val destinations = drawerDestinations(aiConfig.enabled)
    val topLevelRoutes = destinations.map { it.route }.toSet()

    // 「功能未开启」提示只在冷启动时判定**一次**：这里取当时的开关快照，
    // 之后用户在设置里改开关（哪怕两个都关掉）都不会再触发，避免反复打扰。
    // 从通知深链进来（startRoute 非空）时跳过——用户正要去处理某件具体的事，弹窗只会挡路。
    val missingFeatureNames = remember {
        if (noticeGate.suppressed || startRoute != null) {
            emptyList()
        } else {
            missingFeatures(autoRecordSettings.current.enabled, aiSettings.current.enabled)
        }
    }
    // 用 rememberSaveable：旋转屏幕或进程恢复后，已经关掉的弹窗不该重新冒出来。
    var noticeVisible by rememberSaveable { mutableStateOf(missingFeatureNames.isNotEmpty()) }

    // 启动页只在首次组合时取快照：运行中改设置不应重建 NavHost 把返回栈清空。
    val startDestination = remember {
        val config = aiSettings.current
        if (startRoute == null && config.enabled && config.startPage == AiStartPage.CHAT) {
            Routes.CHAT
        } else {
            Routes.HOME
        }
    }

    // 抽屉角标要跟着待归类列表实时变化，所以直接订阅 Flow，不额外包一层 ViewModel。
    val pendingBills by remember(repository) { repository.pendingBills() }
        .collectAsStateWithLifecycle(initialValue = emptyList())
    val pendingBillCount = pendingBills.size

    // 通知点击直达目标页：用 navigate 而不是改 startDestination，
    // 这样返回栈里仍有首页，用户按返回是回首页而不是直接退出。
    LaunchedEffect(startRoute) {
        val route = startRoute ?: return@LaunchedEffect
        navController.navigate(route) { launchSingleTop = true }
        onStartRouteConsumed()
    }

    // 点击菜单时只登记「想打开抽屉」，真正开抽屉放到当前页面 RESUMED 之后。
    var drawerOpenPending by remember { mutableStateOf(false) }

    LaunchedEffect(navController) {
        snapshotFlow { drawerOpenPending }
            .filter { it }
            .collect {
                // 页面刚返回、NavHost 转场还没结束时调用 drawerState.open()，
                // 会取消抽屉正在进行的动画，布局停在半途，表现为白屏。
                // 等当前页面真正 RESUMED（转场结束）后再打开。
                navController.currentBackStackEntryFlow
                    .first()
                    .lifecycle
                    .currentStateFlow
                    .first { it == Lifecycle.State.RESUMED }
                drawerOpenPending = false
                // 动画可能被手势等新的抽屉操作取消，放在独立协程里，
                // 避免 CancellationException 结束上面的收集循环。
                scope.launch { drawerState.open() }
            }
    }

    val openDrawer: () -> Unit = {
        if (drawerState.currentValue == DrawerValue.Closed &&
            drawerState.targetValue == DrawerValue.Closed
        ) {
            drawerOpenPending = true
        }
    }
    val navigateToTopLevel: (String) -> Unit = { route ->
        scope.launch {
            drawerState.close()
            navController.navigate(route) {
                // 顶部入口一律回到该页的根节点：不 saveState / restoreState。
                // 之前用 saveState 把「从通知进入的待归类」当成首页的子栈保存，
                // restoreState 又会在之后点任意顶部页时把它恢复出来 ——
                // 表现为点「首页」或「设置」却弹回待归类。
                popUpTo(navController.graph.findStartDestination().id)
                launchSingleTop = true
            }
        }
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        // 对话页内还有一个右侧会话抽屉，水平手势让给它；左抽屉在该页用顶栏菜单按钮打开。
        gesturesEnabled = currentRoute in topLevelRoutes && currentRoute != Routes.CHAT,
        drawerContent = {
            ModalDrawerSheet {
                Spacer(Modifier.height(24.dp))
                Text(
                    text = "Uconomy",
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
                )
                Text(
                    text = "简单记账，心里有数",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp),
                )
                Spacer(Modifier.height(12.dp))
                destinations.forEach { destination ->
                    val pendingCount = if (destination.route == Routes.PENDING) {
                        pendingBillCount
                    } else {
                        0
                    }
                    NavigationDrawerItem(
                        label = { Text(destination.label) },
                        selected = currentRoute == destination.route,
                        onClick = { navigateToTopLevel(destination.navigateTo()) },
                        // 待归类条数直接标在抽屉上：自动记账是后台产生的，
                        // 用户不主动进来就不知道有东西待处理。
                        badge = if (pendingCount > 0) {
                            { Badge { Text(pendingCount.toString()) } }
                        } else {
                            null
                        },
                        modifier = Modifier.padding(horizontal = 12.dp),
                    )
                }
            }
        },
    ) {
        NavHost(
            navController = navController,
            startDestination = startDestination,
            modifier = Modifier.fillMaxSize(),
        ) {
            composable(Routes.HOME) {
                HomeRoute(
                    repository = repository,
                    onMenuClick = openDrawer,
                    onNavigateToAddBill = { navController.navigate(Routes.addBill()) },
                    onNavigateToEditBill = { billId ->
                        navController.navigate(Routes.editBill(billId))
                    },
                    // 首页只放搜索入口：跳过去即聚焦搜索框，之后的输入/范围选择都在账单页完成。
                    onNavigateToBillsSearch = {
                        navController.navigate(Routes.bills(focusSearch = true)) {
                            launchSingleTop = true
                        }
                    },
                )
            }
            composable(
                route = Routes.BILLS,
                arguments = listOf(
                    navArgument(Routes.ARG_FOCUS_SEARCH) {
                        type = NavType.BoolType
                        defaultValue = false
                    },
                ),
            ) { entry ->
                BillsRoute(
                    repository = repository,
                    onMenuClick = openDrawer,
                    // 日历选中某天时带上该天 00:00，新增页默认时间即为这一天。
                    onNavigateToAddBill = { time -> navController.navigate(Routes.addBill(time = time)) },
                    onNavigateToEditBill = { billId ->
                        navController.navigate(Routes.editBill(billId))
                    },
                    focusSearch = entry.arguments?.getBoolean(Routes.ARG_FOCUS_SEARCH) ?: false,
                    // 首页跳过来的账单页要能一键回首页：键盘弹出时系统返回键只收键盘，用户会以为回不去。
                    onBack = safeBack(navController),
                )
            }
            composable(Routes.PENDING) { entry ->
                // 分类页压在待归类页之上，完成后把结果写回本页的 SavedStateHandle，
                // 这样待归类页能在恢复时立刻弹出「已归类 / 撤销」。
                val classifiedBillId by entry.savedStateHandle
                    .getStateFlow<Long?>(CLASSIFIED_BILL_ID_KEY, null)
                    .collectAsStateWithLifecycle()
                val classifiedCategory by entry.savedStateHandle
                    .getStateFlow<String?>(CLASSIFIED_CATEGORY_KEY, null)
                    .collectAsStateWithLifecycle()
                PendingRoute(
                    repository = repository,
                    onMenuClick = openDrawer,
                    onNavigateToClassify = { billId ->
                        navController.navigate(Routes.classify(billId))
                    },
                    onNavigateToUnrecognized = { navController.navigate(Routes.UNRECOGNIZED) },
                    classifiedBillId = classifiedBillId,
                    classifiedCategory = classifiedCategory,
                    onClassifiedConsumed = {
                        entry.savedStateHandle[CLASSIFIED_BILL_ID_KEY] = null
                        entry.savedStateHandle[CLASSIFIED_CATEGORY_KEY] = null
                    },
                )
            }
            composable(
                route = Routes.CLASSIFY,
                arguments = listOf(
                    navArgument(Routes.ARG_BILL_ID) {
                        type = NavType.LongType
                        defaultValue = 0L
                    },
                ),
            ) { entry ->
                ClassifyRoute(
                    repository = repository,
                    billId = entry.arguments?.getLong(Routes.ARG_BILL_ID) ?: 0L,
                    onBack = safeBack(navController),
                    onClassified = { billId, categoryName ->
                        val previous = navController.previousBackStackEntry
                        if (previous?.destination?.route == Routes.PENDING) {
                            previous.savedStateHandle[CLASSIFIED_BILL_ID_KEY] = billId
                            previous.savedStateHandle[CLASSIFIED_CATEGORY_KEY] = categoryName
                        }
                        navController.popBackStack()
                    },
                    onNavigateToCategories = { isIncome ->
                        navController.navigate(Routes.categories(isIncome))
                    },
                )
            }
            composable(
                route = Routes.EDIT_BILL,
                arguments = listOf(
                    navArgument(Routes.ARG_BILL_ID) {
                        type = NavType.LongType
                        defaultValue = 0L
                    },
                ),
            ) { entry ->
                // 与新增记账共用同一条「新建分类」回填通道：
                // 分类管理页把新分类名写回本页 SavedStateHandle，回来即可自动选中。
                val createdCategory by entry.savedStateHandle
                    .getStateFlow<String?>(CREATED_CATEGORY_KEY, null)
                    .collectAsStateWithLifecycle()
                EditBillRoute(
                    repository = repository,
                    billId = entry.arguments?.getLong(Routes.ARG_BILL_ID) ?: 0L,
                    createdCategoryName = createdCategory,
                    onCreatedCategoryConsumed = {
                        entry.savedStateHandle[CREATED_CATEGORY_KEY] = null
                    },
                    onBack = safeBack(navController),
                    onNavigateToCategories = { isIncome ->
                        navController.navigate(Routes.categories(isIncome))
                    },
                )
            }
            composable(Routes.UNRECOGNIZED) {
                UnrecognizedRoute(
                    repository = repository,
                    onBack = safeBack(navController),
                    onManualEntry = { event ->
                        // 补录走新增记账页：只有那里同时具备金额、分类、时间三个输入，
                        // 事件原文与通知时间预填，保存后由 AddBillViewModel 回写事件状态。
                        navController.navigate(
                            Routes.addBill(
                                note = event.text.ifBlank { event.title },
                                time = event.postedTime,
                                eventId = event.id,
                            ),
                        )
                    },
                )
            }
            composable(Routes.SETTINGS) {
                SettingsRoute(
                    onMenuClick = openDrawer,
                    onNavigateToAutoRecord = {
                        navController.navigate(Routes.SETTINGS_AUTO_RECORD)
                    },
                    onNavigateToAi = { navController.navigate(Routes.SETTINGS_AI) },
                    onNavigateToCategories = {
                        navController.navigate(Routes.categories(isIncome = false))
                    },
                )
            }
            composable(Routes.ABOUT) {
                AboutRoute(onMenuClick = openDrawer)
            }
            composable(Routes.FAQ) {
                FaqRoute(onMenuClick = openDrawer)
            }
            composable(Routes.SETTINGS_AUTO_RECORD) {
                AutoRecordSettingsRoute(
                    repository = repository,
                    autoRecordSettings = autoRecordSettings,
                    reminderScheduler = reminderScheduler,
                    aiSettings = aiSettings,
                    onBack = safeBack(navController),
                )
            }
            composable(Routes.SETTINGS_AI) {
                AiSettingsRoute(
                    repository = repository,
                    autoRecordSettings = autoRecordSettings,
                    reminderScheduler = reminderScheduler,
                    aiSettings = aiSettings,
                    onBack = safeBack(navController),
                    onNavigateToAiConfig = { navController.navigate(Routes.AI_CONFIG) },
                    onNavigateToAiMemory = { navController.navigate(Routes.AI_MEMORY) },
                )
            }
            composable(
                route = Routes.CHAT,
                arguments = listOf(
                    navArgument(Routes.ARG_PROMPT) {
                        type = NavType.StringType
                        defaultValue = ""
                    },
                ),
            ) { entry ->
                // 启动页就是对话页时，系统返回键应该回首页而不是直接退出应用。
                BackHandler(enabled = startDestination == Routes.CHAT) {
                    navController.navigate(Routes.HOME) {
                        popUpTo(Routes.CHAT) { inclusive = true }
                        launchSingleTop = true
                    }
                }
                ChatRoute(
                    aiRepository = aiRepository,
                    aiSettings = aiSettings,
                    secrets = secretStore,
                    onMenuClick = openDrawer,
                    onNavigateToAiConfig = { navController.navigate(Routes.AI_CONFIG) },
                    onNavigateToSettings = {
                        navController.navigate(Routes.SETTINGS) { launchSingleTop = true }
                    },
                    // AI 回答「怎么设置」时附带的按项跳转；键来自 SettingsGuide.Target。
                    onNavigateToSetting = { target ->
                        val route = when (target) {
                            SettingsGuide.Target.AUTO_RECORD -> Routes.SETTINGS_AUTO_RECORD
                            SettingsGuide.Target.AI -> Routes.SETTINGS_AI
                            SettingsGuide.Target.AI_CONFIG -> Routes.AI_CONFIG
                            SettingsGuide.Target.AI_MEMORY -> Routes.AI_MEMORY
                            SettingsGuide.Target.CATEGORIES -> Routes.categories(false)
                            SettingsGuide.Target.ABOUT -> Routes.ABOUT
                            SettingsGuide.Target.FAQ -> Routes.FAQ
                            else -> Routes.SETTINGS
                        }
                        navController.navigate(route) { launchSingleTop = true }
                    },
                    // 只有「启动页是对话页」时顶栏才显示返回箭头；从抽屉进来走菜单按钮。
                    // 漏记通知会带一句预填提问，进入对话页后自动发送。
                    initialPrompt = entry.arguments
                        ?.getString(Routes.ARG_PROMPT)
                        ?.takeIf { it.isNotBlank() },
                    onBack = if (startDestination == Routes.CHAT) {
                        {
                            navController.navigate(Routes.HOME) {
                                popUpTo(Routes.CHAT) { inclusive = true }
                                launchSingleTop = true
                            }
                        }
                    } else {
                        null
                    },
                )
            }
            composable(Routes.AI_CONFIG) {
                AiConfigRoute(
                    settings = aiSettings,
                    secrets = secretStore,
                    client = chatClient,
                    onBack = safeBack(navController),
                )
            }
            composable(Routes.AI_MEMORY) {
                AiMemoryRoute(
                    memory = memoryStore,
                    onBack = safeBack(navController),
                )
            }
            composable(
                route = Routes.ADD_BILL,
                arguments = listOf(
                    navArgument(Routes.ARG_NOTE) {
                        type = NavType.StringType
                        defaultValue = ""
                    },
                    navArgument(Routes.ARG_TIME) {
                        type = NavType.LongType
                        defaultValue = 0L
                    },
                    navArgument(Routes.ARG_EVENT_ID) {
                        type = NavType.LongType
                        defaultValue = 0L
                    },
                ),
            ) { entry ->
                val createdCategory by entry.savedStateHandle
                    .getStateFlow<String?>(CREATED_CATEGORY_KEY, null)
                    .collectAsStateWithLifecycle()
                AddBillRoute(
                    repository = repository,
                    createdCategoryName = createdCategory,
                    onCreatedCategoryConsumed = {
                        entry.savedStateHandle[CREATED_CATEGORY_KEY] = null
                    },
                    onBack = safeBack(navController),
                    onNavigateToCategories = { isIncome ->
                        navController.navigate(Routes.categories(isIncome))
                    },
                    // 补录场景才有值；普通新增记账保持空备注、当前时间。
                    initialNote = entry.arguments?.getString(Routes.ARG_NOTE).orEmpty(),
                    initialTime = entry.arguments?.getLong(Routes.ARG_TIME) ?: 0L,
                    linkedEventId = entry.arguments?.getLong(Routes.ARG_EVENT_ID) ?: 0L,
                )
            }
            composable(
                route = Routes.CATEGORIES,
                arguments = listOf(
                    navArgument(Routes.ARG_IS_INCOME) {
                        type = NavType.BoolType
                        defaultValue = false
                    },
                ),
            ) { entry ->
                val initialIsIncome = entry.arguments?.getBoolean(Routes.ARG_IS_INCOME) ?: false
                CategoriesRoute(
                    repository = repository,
                    initialIsIncome = initialIsIncome,
                    onBack = safeBack(navController),
                    onCategoryCreated = { name ->
                        val previous = navController.previousBackStackEntry
                        val previousRoute = previous?.destination?.route
                        // 新增记账和编辑记账都带分类网格，新建分类后都要能自动选中。
                        if (previous != null &&
                            (previousRoute == Routes.ADD_BILL || previousRoute == Routes.EDIT_BILL)
                        ) {
                            previous.savedStateHandle[CREATED_CATEGORY_KEY] = name
                        }
                    },
                )
            }
        }

        // 冷启动时若两个功能都没开（或只开了一个），提示用户去设置。
        // 放在 NavHost 之外：弹窗不参与导航，换页时不会跟着重建。
        if (noticeVisible && missingFeatureNames.isNotEmpty()) {
            FeatureNoticeDialog(
                names = missingFeatureNames,
                onClose = { noticeVisible = false },
                onDontShowAgain = {
                    // 永久生效：写入偏好后，之后每次冷启动都直接跳过。
                    noticeGate.suppress()
                    noticeVisible = false
                },
                // 与抽屉「设置」按钮完全一致：回到顶部页的根节点。
                onGoSettings = {
                    noticeVisible = false
                    navigateToTopLevel(Routes.SETTINGS)
                },
            )
        }
    }
}

