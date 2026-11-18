package com.uconomy.ui.settings

import android.Manifest
import android.app.TimePickerDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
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
import com.uconomy.data.repository.LedgerRepository
import com.uconomy.data.settings.AutoRecordSettings
import com.uconomy.notification.NotificationAccess
import com.uconomy.notification.NotificationScanLog
import com.uconomy.notification.ReminderScheduler
import com.uconomy.ui.common.formatDateTime

@Composable
fun AutoRecordSettingsRoute(
    repository: LedgerRepository,
    autoRecordSettings: AutoRecordSettings,
    reminderScheduler: ReminderScheduler,
    aiSettings: AiSettings,
    onBack: () -> Unit,
) {
    // 二级页复用同一个 ViewModel：设置项本来就写回同一份 SharedPreferences，
    // 另造一个 VM 只会多出一份重复的事件分发逻辑。
    val viewModel: SettingsViewModel = viewModel(
        factory = SettingsViewModel.factory(
            autoRecordSettings = autoRecordSettings,
            reminderScheduler = reminderScheduler,
            aiSettings = aiSettings,
            repository = repository,
        ),
    )
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    AutoRecordSettingsScreen(
        state = state,
        onEvent = viewModel::onEvent,
        onBack = onBack,
    )
}

/**
 * 自动记账二级页：内容与改造前「设置 → 自动记账」分组一致，只把分组标题换成顶栏标题。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AutoRecordSettingsScreen(
    state: SettingsUiState,
    onEvent: (SettingsEvent) -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val config = state.autoRecord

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
                title = { Text("自动记账") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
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
            item(key = "auto_record_enabled") {
                SettingsSwitchRow(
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
                item(key = "auto_record_notify") {
                    SettingsSwitchRow(
                        title = "记账通知",
                        supporting = "自动生成待归类账单时发一条通知，点开可直接去归类",
                        checked = config.notifyEnabled,
                        onCheckedChange = { enabled ->
                            onEvent(SettingsEvent.AutoRecordNotifyChanged(enabled))
                            // 13+ 没有通知权限时系统会静默丢弃，开关打开时顺手申请。
                            if (enabled) requestNotificationPermissionIfNeeded()
                        },
                    )
                }
                if (config.notifyEnabled) {
                    item(key = "auto_record_notify_hint") {
                        ListItem(
                            headlineContent = { Text("支付后收不到通知？") },
                            supportingContent = {
                                Text(
                                    "华为/荣耀：设置 → 应用和服务 → 应用启动管理 → Uconomy，" +
                                        "关闭「自动管理」，打开自启动 / 关联启动 / 后台活动；" +
                                        "再到「电池 → 应用耗电管理」允许 Uconomy 后台活动。" +
                                        "小米等系统请允许自启动与后台运行，并关闭电池优化。",
                                )
                            },
                            trailingContent = {
                                Text(
                                    text = "去设置 ›",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            },
                            modifier = Modifier.clickable {
                                // 直接落到本应用的系统详情页：通知、电池、后台管理都在这一页的入口附近。
                                val intent = Intent(
                                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                    Uri.fromParts("package", context.packageName, null),
                                )
                                runCatching { context.startActivity(intent) }
                            },
                        )
                        HorizontalDivider()
                    }
                }
                item(key = "remind_enabled") {
                    SettingsSwitchRow(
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
                    SettingsSwitchRow(
                        title = "监听微信",
                        supporting = "只识别支付/收款类通知，聊天消息不会记录",
                        checked = config.watchWechat,
                        onCheckedChange = { onEvent(SettingsEvent.WatchWechatChanged(it)) },
                    )
                }
                item(key = "watch_alipay") {
                    SettingsSwitchRow(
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
                    // 前台支付同样会产生系统通知（实测），所以“没记上”要先确认通知是否到达，
                    // 而不是假设前台付款不会通知。
                    Text(
                        text = "前台支付同样会产生系统通知，能否记账只取决于通知有没有到达。" +
                            "数字没有变化时，先确认上方「通知使用权」已开启、应用未被系统限制。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    )
                }
            }
        }
    }
}

private fun formatHourMinute(hour: Int, minute: Int): String =
    "%02d:%02d".format(hour, minute)
