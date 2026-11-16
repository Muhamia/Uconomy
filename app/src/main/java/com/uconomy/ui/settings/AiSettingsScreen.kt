package com.uconomy.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.uconomy.data.ai.AiSettings
import com.uconomy.data.ai.AiStartPage
import com.uconomy.data.repository.LedgerRepository
import com.uconomy.data.settings.AutoRecordSettings
import com.uconomy.notification.ReminderScheduler

@Composable
fun AiSettingsRoute(
    repository: LedgerRepository,
    autoRecordSettings: AutoRecordSettings,
    reminderScheduler: ReminderScheduler,
    aiSettings: AiSettings,
    onBack: () -> Unit,
    onNavigateToAiConfig: () -> Unit,
    onNavigateToAiMemory: () -> Unit,
) {
    // 与自动记账二级页一样复用 SettingsViewModel：开关写回、隐私弹窗与提醒重排都只有一份实现。
    val viewModel: SettingsViewModel = viewModel(
        factory = SettingsViewModel.factory(
            autoRecordSettings = autoRecordSettings,
            reminderScheduler = reminderScheduler,
            aiSettings = aiSettings,
            repository = repository,
        ),
    )
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    AiSettingsScreen(
        state = state,
        onEvent = viewModel::onEvent,
        onBack = onBack,
        onNavigateToAiConfig = onNavigateToAiConfig,
        onNavigateToAiMemory = onNavigateToAiMemory,
    )
}

/**
 * AI 二级页：内容与改造前「设置 → AI」分组一致，只把分组标题换成顶栏标题。
 *
 * 隐私同意弹窗跟着 AI 总开关走，所以留在本页。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AiSettingsScreen(
    state: SettingsUiState,
    onEvent: (SettingsEvent) -> Unit,
    onBack: () -> Unit,
    onNavigateToAiConfig: () -> Unit,
    onNavigateToAiMemory: () -> Unit,
) {
    val ai = state.ai
    var showStartPageDialog by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("AI") },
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
            item(key = "ai_enabled") {
                SettingsSwitchRow(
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
                    SettingsSwitchRow(
                        title = "漏记提醒",
                        supporting = "每天最多 1 次模型调用，时间跟随归类提醒；至少 7 天记录且有规律才会提醒",
                        checked = ai.missedReminderEnabled,
                        onCheckedChange = { onEvent(SettingsEvent.AiMissedReminderChanged(it)) },
                    )
                    HorizontalDivider()
                }
                item(key = "ai_ask_delete_screenshot") {
                    SettingsSwitchRow(
                        title = "发送截图后询问删除",
                        supporting = "截图记账后询问是否删除相册里的原图；删除需要系统再确认一次（Android 11+）",
                        checked = ai.askDeleteScreenshot,
                        onCheckedChange = { onEvent(SettingsEvent.AiAskDeleteScreenshotChanged(it)) },
                    )
                    HorizontalDivider()
                }
                item(key = "ai_api_config") {
                    SettingsNavigationRow(
                        title = "API 配置",
                        supporting = "接口地址、模型名称、识图模型与 API Key",
                        onClick = onNavigateToAiConfig,
                    )
                    HorizontalDivider()
                }
                item(key = "ai_memory") {
                    SettingsNavigationRow(
                        title = "AI 记忆",
                        supporting = "查看和编辑 AI 记住的长期信息",
                        onClick = onNavigateToAiMemory,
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
                    "开启后，你发送的文字、截图与最近账单摘要会发送给你配置的模型服务商" +
                        "（${ai.baseUrl}）。费用由你的账号承担。\n\n" +
                        "账目本身仍只保存在本机；截图不会被保存到账单或对话记录里。" +
                        "关闭 AI 功能后不会发起任何网络请求。",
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
