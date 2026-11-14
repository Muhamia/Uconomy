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
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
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
import com.uconomy.accessibility.AccessibilityAccess
import com.uconomy.accessibility.PayScanLog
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
    onMenuClick: () -> Unit,
    onNavigateToCategories: () -> Unit,
    onNavigateToStats: () -> Unit,
) {
    val viewModel: SettingsViewModel = viewModel(
        factory = SettingsViewModel.factory(autoRecordSettings, reminderScheduler, repository),
    )
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    SettingsScreen(
        state = state,
        onEvent = viewModel::onEvent,
        onMenuClick = onMenuClick,
        onNavigateToCategories = onNavigateToCategories,
        onNavigateToStats = onNavigateToStats,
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
) {
    val context = LocalContext.current
    val config = state.autoRecord

    // 通知使用权是系统级开关，用户可能刚从系统设置页返回，必须在 ON_RESUME 时重查，
    // 否则界面会一直显示“未授权”直到页面重建。
    var notificationAccessGranted by remember {
        mutableStateOf(NotificationAccess.isGranted(context))
    }
    // 无障碍同样是系统级开关，用户从系统设置返回后必须重查。
    var accessibilityGranted by remember {
        mutableStateOf(AccessibilityAccess.isGranted(context))
    }
    // 读屏自检：用户没有电脑/数据线时，这是唯一能自查"读到没读到"的入口。
    // 三类记录分开显示：服务是否连接 → 是否收到事件 → 是否认成支付页。
    var scanLogLifecycle by remember { mutableStateOf(PayScanLog.latestLifecycle(context)) }
    var scanLogEvents by remember { mutableStateOf(PayScanLog.recentEvents(context, 3)) }
    var scanLogPayment by remember { mutableStateOf(PayScanLog.latest(context)) }
    var scanLogReadable by remember { mutableStateOf(PayScanLog.hasReadableText(context)) }
    // 通知自检：回答「这条支付通知到底有没有到达」。
    var notificationEntries by remember {
        mutableStateOf(NotificationScanLog.recentEntries(context, 3))
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        notificationAccessGranted = NotificationAccess.isGranted(context)
        accessibilityGranted = AccessibilityAccess.isGranted(context)
        scanLogLifecycle = PayScanLog.latestLifecycle(context)
        scanLogEvents = PayScanLog.recentEvents(context, 3)
        scanLogPayment = PayScanLog.latest(context)
        scanLogReadable = PayScanLog.hasReadableText(context)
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
                item(key = "accessibility_access") {
                    ListItem(
                        headlineContent = { Text("前台支付识别（读屏）· 实验") },
                        supportingContent = {
                            Text(
                                text = when {
                                    !accessibilityGranted ->
                                        "实验功能。多数机型上微信不向无障碍暴露页面文字，开启后也可能读不到，不建议为此开启"
                                    scanLogReadable ->
                                        "已开启，且已读到过页面文字"
                                    else ->
                                        "已开启，但本机从未读到过页面文字（微信不暴露无障碍内容）。" +
                                            "建议关闭，改用后台通知 + 首页「+」手动补记"
                                },
                                color = when {
                                    !accessibilityGranted -> MaterialTheme.colorScheme.onSurfaceVariant
                                    scanLogReadable -> MaterialTheme.colorScheme.primary
                                    else -> MaterialTheme.colorScheme.error
                                },
                            )
                        },
                        trailingContent = {
                            Text(
                                text = if (accessibilityGranted) "已开启" else "去开启 ›",
                                style = MaterialTheme.typography.labelLarge,
                                color = if (accessibilityGranted) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            )
                        },
                        modifier = Modifier.clickable {
                            runCatching { context.startActivity(AccessibilityAccess.settingsIntent()) }
                        },
                    )
                    HorizontalDivider()
                }
                item(key = "accessibility_diag") {
                    ListItem(
                        headlineContent = { Text("读屏自检") },
                        supportingContent = {
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = "服务：" + (scanLogLifecycle ?: "从未连接（系统没有绑定本服务）"),
                                    color = if (scanLogLifecycle == null) {
                                        MaterialTheme.colorScheme.error
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                )
                                Text(
                                    text = "最近事件：",
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                if (scanLogEvents.isEmpty()) {
                                    Text(
                                        text = "没有收到任何无障碍事件",
                                        color = MaterialTheme.colorScheme.error,
                                    )
                                } else {
                                    scanLogEvents.forEach { line ->
                                        Text(
                                            text = "· $line",
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                                Text(
                                    text = "最近支付页：" + (scanLogPayment ?: "没有读到过支付页面"),
                                )
                            }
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
