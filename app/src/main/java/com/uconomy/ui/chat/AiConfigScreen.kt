package com.uconomy.ui.chat

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.uconomy.data.ai.AiSettings
import com.uconomy.data.ai.ChatClient
import com.uconomy.data.ai.SecretStore
import com.uconomy.data.ai.SettingsGuide
import com.uconomy.ui.common.showTransientMessage
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun AiConfigRoute(
    settings: AiSettings,
    secrets: SecretStore,
    client: ChatClient,
    onBack: () -> Unit,
) {
    val viewModel: AiConfigViewModel = viewModel(
        factory = AiConfigViewModel.factory(settings, secrets, client),
    )
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val scrollState = rememberScrollState()
    // 键盘弹出时内容区会变矮，Key 输入框在页面下方，必须主动滚到可见位置。
    val keyRequester = remember { BringIntoViewRequester() }
    val scope = rememberCoroutineScope()
    var showKeyGuide by remember { mutableStateOf(false) }

    LaunchedEffect(state.errorMessage) {
        val message = state.errorMessage ?: return@LaunchedEffect
        viewModel.onEvent(AiConfigEvent.ErrorShown)
        snackbarHostState.showTransientMessage(message)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("API 配置") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        // 与新增记账页保持同一套键盘处理：safeDrawing 已包含 IME，
        // 内容里不要再叠一次 imePadding，否则键盘高度会被算两遍。
        contentWindowInsets = WindowInsets.safeDrawing,
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(scrollState)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("快捷预设", style = MaterialTheme.typography.titleSmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AiSettings.PRESETS.take(2).forEach { preset ->
                    AssistChip(
                        onClick = { viewModel.onEvent(AiConfigEvent.PresetPicked(preset)) },
                        label = { Text(preset.label) },
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AiSettings.PRESETS.drop(2).forEach { preset ->
                    AssistChip(
                        onClick = { viewModel.onEvent(AiConfigEvent.PresetPicked(preset)) },
                        label = { Text(preset.label) },
                    )
                }
            }

            OutlinedTextField(
                value = state.baseUrl,
                onValueChange = { viewModel.onEvent(AiConfigEvent.BaseUrlChanged(it)) },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("接口地址 baseUrl") },
                supportingText = { Text("只填到 /v1，请求时会自动追加 /chat/completions") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            )

            OutlinedTextField(
                value = state.model,
                onValueChange = { viewModel.onEvent(AiConfigEvent.ModelChanged(it)) },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("模型名称") },
                placeholder = { Text("如 deepseek-chat、qwen-plus") },
                singleLine = true,
            )

            OutlinedTextField(
                value = state.visionModel,
                onValueChange = { viewModel.onEvent(AiConfigEvent.VisionModelChanged(it)) },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("识图模型（可选）") },
                placeholder = { Text("如 qwen-vl-plus、gpt-4o") },
                supportingText = {
                    Text(
                        "截图记账要把图片发给模型识别，需要支持视觉的模型。" +
                            "留空则复用上面的模型；文字对话仍用上面的模型。",
                    )
                },
                singleLine = true,
            )

            OutlinedTextField(
                value = state.keyInput,
                onValueChange = { viewModel.onEvent(AiConfigEvent.KeyChanged(it)) },
                modifier = Modifier
                    .fillMaxWidth()
                    .bringIntoViewRequester(keyRequester)
                    .onFocusChanged { focus ->
                        if (focus.isFocused) {
                            // 等 IME 弹出动画结束再滚动，否则算出来的可见区域还是旧的。
                            scope.launch {
                                delay(250)
                                keyRequester.bringIntoView()
                            }
                        }
                    },
                label = { Text("API Key") },
                placeholder = {
                    Text(state.keyMasked ?: "sk-…")
                },
                supportingText = {
                    Text(
                        if (state.keyMasked == null) {
                            "Key 会加密保存在本机，不会上传到 Uconomy 的服务器（本应用没有服务器）。"
                        } else {
                            "已保存：${state.keyMasked}；留空表示不修改。"
                        },
                    )
                },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            )

            TextButton(onClick = { showKeyGuide = !showKeyGuide }) {
                Text(if (showKeyGuide) "收起获取 Key 教程" else "如何获取 API Key")
            }
            if (showKeyGuide) {
                Text(
                    text = SettingsGuide.API_KEY_GUIDE,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { viewModel.onEvent(AiConfigEvent.Save) },
                    modifier = Modifier.weight(1f),
                ) { Text("保存") }

                OutlinedButton(
                    onClick = { viewModel.onEvent(AiConfigEvent.Test) },
                    enabled = state.canTest,
                    modifier = Modifier.weight(1f),
                ) { Text(if (state.isTesting) "测试中…" else "测试连接") }
            }

            state.testMessage?.let { message ->
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (state.testSuccess) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.error
                    },
                )
            }

            if (state.keyMasked != null) {
                OutlinedButton(
                    onClick = { viewModel.onEvent(AiConfigEvent.ClearKey) },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("清除 API Key") }
            }

            Text(
                text = "说明：\n" +
                    "· 费用由你的模型账号承担，Uconomy 不代收代付；\n" +
                    "· 对话会把最近的账单摘要与你发送的文字发给该服务商；\n" +
                    "· 关闭 AI 功能后不会发起任何网络请求。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
