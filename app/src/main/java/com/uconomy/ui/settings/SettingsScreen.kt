package com.uconomy.ui.settings

import android.Manifest
import android.app.TimePickerDialog
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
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
import com.uconomy.data.repository.LedgerRepository
import com.uconomy.data.settings.AutoRecordSettings
import com.uconomy.notification.NotificationAccess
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
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        notificationAccessGranted = NotificationAccess.isGranted(context)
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
                        text = latest?.let { "最近捕获：${formatDateTime(it)}" } ?: "还没有捕获到交易通知",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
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
