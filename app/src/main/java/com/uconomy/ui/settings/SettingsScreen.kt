package com.uconomy.ui.settings

import android.Manifest
import android.app.TimePickerDialog
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.uconomy.data.ai.AiSettings
import com.uconomy.data.ai.AiStartPage
import com.uconomy.data.repository.LedgerRepository
import com.uconomy.data.settings.AutoRecordSettings
import com.uconomy.notification.NotificationAccess
import com.uconomy.notification.NotificationScanLog
import com.uconomy.notification.ReminderScheduler
import com.uconomy.ui.common.formatDateTime

@Composable
fun SettingsRoute(
    repository: LedgerRepository,
    autoRecordSettings: AutoRecordSettings,
    reminderScheduler: ReminderScheduler,
    aiSettings: AiSettings,
    onMenuClick: () -> Unit,
    onNavigateToCategories: () -> Unit,
    onNavigateToStats: () -> Unit,
    onNavigateToAiConfig: () -> Unit,
    onNavigateToAiMemory: () -> Unit,
) {
    val viewModel: SettingsViewModel = viewModel(
        factory = SettingsViewModel.factory(
            autoRecordSettings = autoRecordSettings,
            reminderScheduler = reminderScheduler,
            aiSettings = aiSettings,
            repository = repository,
        ),
    )
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    SettingsScreen(
        state = state,
        onEvent = viewModel::onEvent,
        onMenuClick = onMenuClick,
        onNavigateToCategories = onNavigateToCategories,
        onNavigateToStats = onNavigateToStats,
        onNavigateToAiConfig = onNavigateToAiConfig,
        onNavigateToAiMemory = onNavigateToAiMemory,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    state: SettingsUiState,
    onEvent: (SettingsEvent) -> Unit,
    onMenuClick: () -> Unit,
    onNavigateToCategories: () -> Unit,
    onNavigateToStats: () -> Unit,
    onNavigateToAiConfig: () -> Unit,
    onNavigateToAiMemory: () -> Unit,
) {
    val context = LocalContext.current
    val config = state.autoRecord
    val ai = state.ai
    var showStartPageDialog by remember { mutableStateOf(false) }

    // 通知使用权是系统级开关，用户可能刚从系统设置页返回，必须在 ON_RESUME 时重查，
    // 否则界面会一直显示“未授权”直到页面重建。
    var notificationAccessGranted by remember {
        mutableStateOf(NotificationAccess.isGranted(context))
    }
    // 通知自检：回答「这条支付通知到底有没有到达」。
    var notificationEntries by remember {
        mutableStateOf(NotificationScanLog.recentEntries(context, 3))
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        notificationAccessGranted = NotificationAccess.isGranted(context)
        notificationEntries = NotificationScanLog.recentEntries(context, 3)
    }

    // 13+ 的 POST_NOTIFICATIONS 是运行时权限。申请结果不需要回写状态：
    // 真正发通知前 ReminderNotifier 会再检查一次，且系统弹窗本身就是结果反馈。
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { }
    val requestNotificationPermissionIfNeeded = {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("设置") },
                navigationIcon = {
                    IconButton(onClick = onMenuClick) {
                        Icon(Icons.Default.Menu, contentDescription = "打开导航菜单")
                    }
                },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            item(key = "auto_record_title") {
                SectionTitle("自动记账")
            }
            item(key = "auto_record_enabled") {
                SwitchItem(
                    title = "自动记账",
                    supporting = "读取微信/支付宝的支付通知，自动生成待归类账单",
                    checked = config.enabled,
                    onCheckedChange = { onEvent(SettingsEvent.AutoRecordEnabledChanged(it)) },
                )
                HorizontalDivider()
            }

            if (config.enabled) {
                item(key = "notification_access") {
                    ListItem(
                        headlineContent = { Text("通知使用权") },
                        supportingContent = {
                            Text(
                                text = if (notificationAccessGranted) {
                                    "已授权，可以读取支付通知"
                                } else {
                                    "未授权，读不到任何通知。点此去系统设置开启"
                                },
                                color = if (notificationAccessGranted) {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                } else {
                                    MaterialTheme.colorScheme.error
                                },
                            )
                        },
                        trailingContent = {
                            Text(
                                text = if (notificationAccessGranted) "已开启" else "去开启 ›",
                                style = MaterialTheme.typography.labelLarge,
                                color = if (notificationAccessGranted) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.error
                                },
                            )
                        },
                        modifier = Modifier.clickable {
                            // 个别 ROM 没有通知使用权设置页，跳转失败时不要让应用崩溃。
                            runCatching { context.startActivity(NotificationAccess.settingsIntent()) }
                        },
                    )
                    HorizontalDivider()
                }
                item(key = "notification_diag") {
                    ListItem(
                        headlineContent = { Text("通知自检") },
                        supportingContent = {
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                if (notificationEntries.isEmpty()) {
                                    Text(
                                        text = "还没有收到微信/支付宝的通知。" +
                                            "付款前后数字不变，就说明这笔交易没有产生通知",
                                    )
                                } else {
                                    notificationEntries.forEach { line ->
                                        Text(
                                            text = "· $line",
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                        },
                    )
                    HorizontalDivider()
                }
                item(key = "remind_enabled") {
                    SwitchItem(
                        title = "每日提醒",
                        supporting = "到点提醒还有账单没归类（没有待归类时不打扰）",
                        checked = config.remindEnabled,
                        onCheckedChange = { enabled ->
                            onEvent(SettingsEvent.RemindEnabledChanged(enabled))
                            // 13+ 通知权限是运行时的：开关打开时顺手申请，
                            // 否则跑起来才被系统静默丢弃，用户会以为提醒坏了。
                            if (enabled) requestNotificationPermissionIfNeeded()
                        },
                    )
                }
                if (config.remindEnabled) {
                    item(key = "remind_time") {
                        ListItem(
                            headlineContent = { Text("提醒时间") },
                            supportingContent = {
                                Text(formatHourMinute(config.remindHour, config.remindMinute))
                            },
                            modifier = Modifier.clickable {
                                TimePickerDialog(
                                    context,
                                    { _, hour, minute ->
                                        onEvent(SettingsEvent.RemindTimeChanged(hour, minute))
                                    },
                                    config.remindHour,
                                    config.remindMinute,
                                    // 24 小时制：与 20:00 默认值、下方展示格式一致。
                                    true,
                                ).show()
                            },
                        )
                        HorizontalDivider()
                    }
                }
                item(key = "watch_wechat") {
                    SwitchItem(
                        title = "监听微信",
                        supporting = "只识别支付/收款类通知，聊天消息不会记录",
                        checked = config.watchWechat,
                        onCheckedChange = { onEvent(SettingsEvent.WatchWechatChanged(it)) },
                    )
                }
                item(key = "watch_alipay") {
                    SwitchItem(
                        title = "监听支付宝",
                        supporting = "只识别支付/收款类通知，其他通知不会记录",
                        checked = config.watchAlipay,
                        onCheckedChange = { onEvent(SettingsEvent.WatchAlipayChanged(it)) },
                    )
                    HorizontalDivider()
                }
                item(key = "watch_hint") {
                    if (!config.hasWatchTarget) {
                        Text(
                            text = "两个监听对象都关闭了，自动记账不会记录任何通知。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        )
                    }
                    val latest = state.latestCaptureTime
                    Text(
                        text = latest
                            ?.let { "今日捕获 ${state.todayCaptureCount} 条 · 最近 ${formatDateTime(it)}" }
                            ?: "今日还没有捕获到交易通知",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                    // 这条说明直接影响用户对“为什么没记上”的判断，必须写在界面上而不是只放文档里：
                    // 微信/支付宝在后台时才会把支付结果发到通知栏，在前台支付时通常没有系统通知，
                    // 通知监听拿不到这种场景，只能手动记账。
                    Text(
                        text = "微信/支付宝在前台支付时通常不会弹系统通知，这种交易需要在账单页手动记录。" +
                            "数字没有变化说明通知没到达，可检查上方「通知使用权」是否已开启。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    )
                }
            }

            item(key = "ai_title") {
                SectionTitle("AI")
            }
            item(key = "ai_enabled") {
                SwitchItem(
                    title = "AI 功能",
                    supporting = "关闭后不发起任何网络请求，抽屉里的「AI 对话」入口也会隐藏",
                    checked = ai.enabled,
                    onCheckedChange = { onEvent(SettingsEvent.AiEnabledChanged(it)) },
                )
                HorizontalDivider()
            }
            if (ai.enabled) {
                item(key = "ai_start_page") {
                    ListItem(
                        headlineContent = { Text("启动时打开") },
                        supportingContent = {
                            Text(
                                if (ai.startPage == AiStartPage.CHAT) "AI 对话" else "首页",
                            )
                        },
                        trailingContent = {
                            Text(
                                text = "›",
                                style = MaterialTheme.typography.titleLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        },
                        modifier = Modifier.clickable { showStartPageDialog = true },
                    )
                    HorizontalDivider()
                }
                item(key = "ai_missed_reminder") {
                    SwitchItem(
                        title = "漏记提醒",
                        supporting = "每天最多 1 次模型调用，时间跟随归类提醒；至少 7 天记录且有规律才会提醒",
                        checked = ai.missedReminderEnabled,
                        onCheckedChange = { onEvent(SettingsEvent.AiMissedReminderChanged(it)) },
                    )
                    HorizontalDivider()
                }
                item(key = "ai_api_config") {
                    ListItem(
                        headlineContent = { Text("API 配置") },
                        supportingContent = { Text("接口地址、模型名称与 API Key") },
                        trailingContent = {
                            Text(
                                text = "›",
                                style = MaterialTheme.typography.titleLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        },
                        modifier = Modifier.clickable(onClick = onNavigateToAiConfig),
                    )
                    HorizontalDivider()
                }
                item(key = "ai_memory") {
                    ListItem(
                        headlineContent = { Text("AI 记忆") },
                        supportingContent = { Text("查看和编辑 AI 记住的长期信息") },
                        trailingContent = {
                            Text(
                                text = "›",
                                style = MaterialTheme.typography.titleLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        },
                        modifier = Modifier.clickable(onClick = onNavigateToAiMemory),
                    )
                    HorizontalDivider()
                }
                item(key = "ai_usage") {
                    ListItem(
                        headlineContent = { Text("累计用量") },
                        supportingContent = {
                            Text(
                                "输入 ${ai.totalPromptTokens} tokens · " +
                                    "输出 ${ai.totalCompletionTokens} tokens（仅本机统计）",
                            )
                        },
                    )
                    HorizontalDivider()
                }
            }

            item(key = "general_title") {
                SectionTitle("通用")
            }
            item(key = "categories") {
                ListItem(
                    headlineContent = { Text("分类管理") },
                    supportingContent = { Text("管理支出/收入分类的名称与图标") },
                    trailingContent = {
                        Text(
                            text = "›",
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    },
                    modifier = Modifier.clickable(onClick = onNavigateToCategories),
                )
                HorizontalDivider()
            }
            item(key = "stats") {
                ListItem(
                    headlineContent = { Text("统计") },
                    supportingContent = { Text("分类占比与趋势分析") },
                    trailingContent = {
                        Text(
                            text = "›",
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    },
                    modifier = Modifier.clickable(onClick = onNavigateToStats),
                )
                HorizontalDivider()
            }
        }
    }

    if (showStartPageDialog) {
        AlertDialog(
            onDismissRequest = { showStartPageDialog = false },
            title = { Text("启动时打开") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    StartPageOption(
                        label = "首页",
                        selected = ai.startPage == AiStartPage.HOME,
                        onClick = {
                            onEvent(SettingsEvent.AiStartPageChanged(AiStartPage.HOME))
                            showStartPageDialog = false
                        },
                    )
                    StartPageOption(
                        label = "AI 对话",
                        selected = ai.startPage == AiStartPage.CHAT,
                        onClick = {
                            onEvent(SettingsEvent.AiStartPageChanged(AiStartPage.CHAT))
                            showStartPageDialog = false
                        },
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { showStartPageDialog = false }) { Text("关闭") }
            },
        )
    }

    if (state.askPrivacy) {
        AlertDialog(
            onDismissRequest = { onEvent(SettingsEvent.AiPrivacyDismissed) },
            title = { Text("AI 隐私说明") },
            text = {
                Text(
                    "开启后，你发送的文字与最近账单摘要会发送给你配置的模型服务商" +
                        "（${ai.baseUrl}）。费用由你的账号承担。\n\n" +
                        "账目本身仍只保存在本机；关闭 AI 功能后不会发起任何网络请求。",
                )
            },
            confirmButton = {
                TextButton(onClick = { onEvent(SettingsEvent.AiPrivacyAccepted) }) {
                    Text("同意并开启")
                }
            },
            dismissButton = {
                TextButton(onClick = { onEvent(SettingsEvent.AiPrivacyDismissed) }) {
                    Text("不同意")
                }
            },
        )
    }
}

@Composable
private fun StartPageOption(label: String, selected: Boolean, onClick: () -> Unit) {
    ListItem(
        headlineContent = { Text(label) },
        trailingContent = { if (selected) Text("✓") },
        modifier = Modifier.clickable(onClick = onClick),
    )
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 16.dp, top = 20.dp, bottom = 6.dp),
    )
}

@Composable
private fun SwitchItem(
    title: String,
    supporting: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = { Text(supporting) },
        trailingContent = {
            Switch(checked = checked, onCheckedChange = onCheckedChange)
        },
        // 整行可点：开关本身很小，手指宽的用户更容易点到整行。
        modifier = Modifier.clickable { onCheckedChange(!checked) },
    )
}

private fun formatHourMinute(hour: Int, minute: Int): String =
    "%02d:%02d".format(hour, minute)
