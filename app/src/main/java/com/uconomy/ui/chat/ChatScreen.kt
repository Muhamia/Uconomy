package com.uconomy.ui.chat

import androidx.compose.foundation.layout.Arrangement
import android.app.Activity
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.CompositionLocalProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.uconomy.data.ai.AiRepository
import com.uconomy.data.ai.AiSettings
import com.uconomy.data.ai.ScreenshotEncoder
import com.uconomy.data.ai.SecretStore
import com.uconomy.data.ai.SettingsGuide
import com.uconomy.data.model.AiMessage
import com.uconomy.data.model.PendingAction
import com.uconomy.ui.common.TransientMessage
import com.uconomy.ui.common.showTransientMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

/** 空态快捷提问：覆盖「查账 / 归因 / 省钱 / 记一笔」四条最常用路径。 */
private val suggestions = listOf(
    "这个月花了多少？",
    "为什么这个月超支了？",
    "给我一点省钱的建议",
    "昨天吃饭 50 块",
)

@Composable
fun ChatRoute(
    aiRepository: AiRepository,
    aiSettings: AiSettings,
    secrets: SecretStore,
    onMenuClick: () -> Unit,
    onNavigateToAiConfig: () -> Unit,
    onNavigateToSettings: () -> Unit,
    /** AI 回答里 [[设置页:...]] 标记对应的按项跳转。 */
    onNavigateToSetting: (String) -> Unit = {},
    /** 从漏记通知进来时预填的一句提问，进入后自动发送一次。 */
    initialPrompt: String? = null,
    onBack: (() -> Unit)? = null,
) {
    val viewModel: ChatViewModel = viewModel(
        factory = ChatViewModel.factory(aiRepository, aiSettings, secrets),
    )
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val scope = rememberCoroutineScope()

    // 从设置页返回时重新判断 Key：用户可能刚填完 Key 就回到对话页。
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) viewModel.refreshKeyState()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(state.errorMessage) {
        val message = state.errorMessage ?: return@LaunchedEffect
        viewModel.onEvent(ChatUiEvent.ErrorShown)
        snackbarHostState.showTransientMessage(message)
    }

    LaunchedEffect(Unit) {
        viewModel.effects.collect { effect ->
            when (effect) {
                ChatUiEffect.NavigateToAiConfig -> {
                    viewModel.consumeEffect()
                    onNavigateToAiConfig()
                }

                ChatUiEffect.NavigateToSettings -> {
                    viewModel.consumeEffect()
                    onNavigateToSettings()
                }

                null -> Unit
            }
        }
    }

    // 从漏记通知进来：只自动发送一次，并且要等会话初始化完成，
    // 否则 `ChatViewModel.send` 会因为 currentSessionId 还是 0 而静默丢弃。
    var promptConsumed by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(initialPrompt) {
        val prompt = initialPrompt ?: return@LaunchedEffect
        if (promptConsumed || prompt.isBlank()) return@LaunchedEffect
        promptConsumed = true
        viewModel.uiState.first { it.currentSessionId > 0L }
        viewModel.onEvent(ChatUiEvent.Send(prompt))
    }

    // 右侧抽屉：Material3 只按 LayoutDirection 决定抽屉方向，
    // 所以外层切 RTL 把抽屉推到右边，内容层再切回 LTR，避免文字与图标镜像。
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
        ModalNavigationDrawer(
            drawerState = drawerState,
            // 对话页把水平手势交给会话栏：左抽屉在别的页面仍可用滑动打开，
            // 这里若也启用手势，右滑会先被外层左抽屉吃掉（真机反馈的问题）。
            gesturesEnabled = true,
            drawerContent = {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    SessionDrawerSheet(
                        sessions = state.sessions,
                        currentSessionId = state.currentSessionId,
                        onSwitch = { id ->
                            viewModel.onEvent(ChatUiEvent.SwitchSession(id))
                            scope.launch { drawerState.close() }
                        },
                        onRename = { id, title ->
                            viewModel.onEvent(ChatUiEvent.RenameSession(id, title))
                        },
                        onDelete = { id -> viewModel.onEvent(ChatUiEvent.DeleteSession(id)) },
                        onNewSession = {
                            viewModel.onEvent(ChatUiEvent.NewSession)
                            scope.launch { drawerState.close() }
                        },
                        onClose = { scope.launch { drawerState.close() } },
                    )
                }
            },
        ) {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                ChatScreen(
                    state = state,
                    snackbarHostState = snackbarHostState,
                    onEvent = viewModel::onEvent,
                    onCreateCategory = viewModel::createCategory,
                    onMenuClick = onMenuClick,
                    onOpenSessions = { scope.launch { drawerState.open() } },
                    onBack = onBack,
                    onNavigateToSetting = onNavigateToSetting,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ChatScreen(
    state: ChatUiState,
    snackbarHostState: SnackbarHostState,
    onEvent: (ChatUiEvent) -> Unit,
    /** 卡片编辑里新建分类；dialog 需要一次性结果，所以用 suspend 而不是事件。 */
    onCreateCategory: suspend (name: String, emoji: String, isIncome: Boolean) -> Result<String>,
    onMenuClick: () -> Unit,
    onOpenSessions: () -> Unit,
    onBack: (() -> Unit)?,
    onNavigateToSetting: (String) -> Unit,
) {
    var input by rememberSaveable { mutableStateOf("") }
    var editing by remember { mutableStateOf<Pair<Long, Int>?>(null) }
    val listState = rememberLazyListState()

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // 系统照片选择器：不需要存储权限，也不需要相机权限；选完立刻压缩成 base64。
    val imagePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val result = withContext(Dispatchers.IO) { ScreenshotEncoder.prepare(context, uri) }
            result.fold(
                // 带上原始 Uri：发送后要据此询问「要不要删除原图」。
                onSuccess = { image ->
                    onEvent(ChatUiEvent.SendImage(image, sourceUri = uri.toString()))
                },
                onFailure = { error ->
                    onEvent(ChatUiEvent.ImageLoadFailed(error.message ?: "无法读取这张图片"))
                },
            )
        }
    }

    // 系统删除确认：用户点「允许」才会真正删除，应用始终没有相册写权限。
    val deleteLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult(),
    ) { result ->
        val text = if (result.resultCode == Activity.RESULT_OK) {
            "已删除这张截图"
        } else {
            "已保留这张截图"
        }
        scope.launch { snackbarHostState.showTransientMessage(TransientMessage(text)) }
    }

    /**
     * 先关掉询问框，再发起系统删除。
     *
     * 失败原因（拿不到权限、Uri 已失效、厂商 ROM 拦截）都不是用户能理解的，
     * 统一降级成「请在相册中手动删除」，且不再重复询问同一张图。
     */
    fun requestDeleteScreenshot(uriString: String) {
        onEvent(ChatUiEvent.KeepScreenshot)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        runCatching {
            ScreenshotDeleter.createDeleteRequest(
                context = context,
                uri = ScreenshotDeleter.toMediaStoreUri(Uri.parse(uriString)),
            )
        }.onSuccess { request ->
            deleteLauncher.launch(IntentSenderRequest.Builder(request.intentSender).build())
        }.onFailure {
            scope.launch {
                snackbarHostState.showTransientMessage(
                    TransientMessage("无法自动删除这张图片，请在相册中手动删除"),
                )
            }
        }
    }

    val visibleMessages = state.messages.filter { item ->
        item.message.role != AiMessage.ROLE_TOOL &&
            (
                item.message.content.isNotBlank() ||
                    item.actions.isNotEmpty() ||
                    item.toolTraces.isNotEmpty()
                )
    }

    LaunchedEffect(visibleMessages.size, state.streamingText) {
        val count = listState.layoutInfo.totalItemsCount
        if (count > 0) listState.scrollToItem(count - 1)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = state.currentTitle,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack ?: onMenuClick) {
                        Icon(
                            if (onBack != null) {
                                Icons.AutoMirrored.Filled.ArrowBack
                            } else {
                                Icons.Default.Menu
                            },
                            contentDescription = if (onBack != null) "返回首页" else "打开导航菜单",
                        )
                    }
                },
                actions = {
                    IconButton(
                        onClick = { onEvent(ChatUiEvent.CompressClicked) },
                        enabled = !state.isCompressing && !state.isSending,
                    ) {
                        Icon(
                            Icons.Default.Refresh,
                            contentDescription = if (state.isCompressing) {
                                "正在压缩"
                            } else {
                                "压缩对话"
                            },
                        )
                    }
                    IconButton(onClick = { onEvent(ChatUiEvent.NewSession) }) {
                        Icon(Icons.Default.Add, contentDescription = "新建对话")
                    }
                    IconButton(onClick = onOpenSessions) {
                        Icon(Icons.AutoMirrored.Filled.List, contentDescription = "对话记录")
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        // 与新增记账页一致：safeDrawing 已含 IME，底部输入栏才不会被键盘遮住。
        contentWindowInsets = WindowInsets.safeDrawing,
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize()
        ) {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (visibleMessages.isEmpty() && !state.isSending) {
                    item(key = "empty") {
                        EmptyState(
                            onSuggestion = { onEvent(ChatUiEvent.SuggestionClicked(it)) },
                        )
                    }
                }

                if (state.currentSummary.isNotBlank()) {
                    item(key = "summary") {
                        SummaryCard(state.currentSummary)
                    }
                }

                items(visibleMessages, key = { it.id }) { item ->
                    // 只解析 assistant：用户自己输入的文字原样显示，不做任何标记处理。
                    val jumps = if (item.message.role == AiMessage.ROLE_ASSISTANT) {
                        SettingsGuide.parseJumps(item.message.content)
                    } else {
                        null
                    }
                    val targets = jumps?.targets.orEmpty()
                    if (item.message.content.isNotBlank()) {
                        MessageBubble(
                            role = item.message.role,
                            content = jumps?.text ?: item.message.content,
                        )
                        if (targets.isNotEmpty()) {
                            SettingJumpRow(
                                targets = targets,
                                onNavigate = onNavigateToSetting,
                            )
                        }
                    }
                    if (item.toolTraces.isNotEmpty()) {
                        ToolTraceRow(item.toolTraces)
                    }
                    // 跳转按钮与设置卡片是两种完成方式：按钮在上、卡片在下，中间用「或」分开。
                    if (targets.isNotEmpty() && item.actions.any { it.isSetting }) {
                        OrRow()
                    }
                    item.actions.forEachIndexed { index, action ->
                        key(item.id, index) {
                            PendingActionCard(
                                action = action,
                                onEdit = { editing = item.id to index },
                                onConfirm = {
                                    onEvent(ChatUiEvent.ConfirmAction(item.id, index))
                                },
                                onDismiss = {
                                    onEvent(ChatUiEvent.DismissAction(item.id, index))
                                },
                                onRequestDelete = {
                                    onEvent(ChatUiEvent.RequestDeleteAction(item.id, index))
                                },
                            )
                        }
                    }
                }

                if (state.isSending) {
                    item(key = "streaming") {
                        if (state.activeTools.isNotEmpty()) {
                            Text(
                                text = "正在调用工具：" + state.activeTools.joinToString("、"),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(vertical = 4.dp),
                            )
                        }
                        if (state.streamingText.isNotEmpty()) {
                            MessageBubble(
                                role = AiMessage.ROLE_ASSISTANT,
                                // 流式阶段也可能已经吐出标记：先去掉，避免正文闪过 `[[设置页:…]]`。
                                content = SettingsGuide.parseJumps(state.streamingText).text,
                            )
                        } else if (state.activeTools.isEmpty()) {
                            Text(
                                text = if (state.isRecognizing) "正在识别截图…" else "正在思考…",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            if (state.needsSetup) {
                SetupHint(
                    state = state,
                    onOpenSettings = { onEvent(ChatUiEvent.SettingsClicked) },
                    onConfigure = { onEvent(ChatUiEvent.ConfigureClicked) },
                )
            } else {
                InputBar(
                    value = input,
                    onValueChange = { input = it },
                    isSending = state.isSending,
                    onPickImage = {
                        imagePicker.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                        )
                    },
                    onSend = {
                        val text = input
                        input = ""
                        onEvent(ChatUiEvent.Send(text))
                    },
                    onStop = { onEvent(ChatUiEvent.Stop) },
                )
            }
        }
    }

    editing?.let { (messageId, index) ->
        val action = state.messages
            .firstOrNull { it.id == messageId }
            ?.actions
            ?.getOrNull(index)
        if (action != null) {
            ActionEditSheet(
                action = action,
                categories = if (action.isIncome == true) {
                    state.incomeCategories
                } else {
                    state.expenseCategories
                },
                onDismiss = { editing = null },
                onSave = { updated ->
                    onEvent(ChatUiEvent.UpdateAction(messageId, index, updated))
                    editing = null
                },
                onCreateCategory = { name, emoji ->
                    onCreateCategory(name, emoji, action.isIncome == true)
                },
            )
        } else {
            editing = null
        }
    }

    // 发送截图后立刻询问是否删除原图；Android 10 及以下没有删除 API，只提示手动删除。
    val pendingDeleteUri = state.pendingDeleteUri
    if (pendingDeleteUri != null) {
        if (ScreenshotDeleter.isSupported) {
            AlertDialog(
                onDismissRequest = { onEvent(ChatUiEvent.KeepScreenshot) },
                title = { Text("删除这张截图？") },
                text = {
                    Text(
                        "截图已经发给 AI 识别。要不要顺便从相册删掉原图？" +
                            "系统随后还会再确认一次，删除后无法恢复。",
                    )
                },
                confirmButton = {
                    TextButton(onClick = { requestDeleteScreenshot(pendingDeleteUri) }) {
                        Text("删除")
                    }
                },
                dismissButton = {
                    TextButton(onClick = { onEvent(ChatUiEvent.KeepScreenshot) }) {
                        Text("保留")
                    }
                },
            )
        } else {
            LaunchedEffect(pendingDeleteUri) {
                onEvent(ChatUiEvent.KeepScreenshot)
                snackbarHostState.showTransientMessage(
                    TransientMessage("当前系统不支持自动删除相册图片，可在相册中手动删除"),
                )
            }
        }
    }

    if (state.showCompressConfirm) {
        AlertDialog(
            onDismissRequest = { onEvent(ChatUiEvent.CompressCancelled) },
            title = { Text("压缩这段对话？") },
            text = {
                Text(
                    "会把较早的消息总结成一段摘要，并保留最近 10 条原文。" +
                        "压缩需要调用一次模型，会产生少量费用。",
                )
            },
            confirmButton = {
                TextButton(onClick = { onEvent(ChatUiEvent.CompressConfirmed) }) { Text("压缩") }
            },
            dismissButton = {
                TextButton(onClick = { onEvent(ChatUiEvent.CompressCancelled) }) { Text("取消") }
            },
        )
    }

    state.pendingDelete?.let { (messageId, index) ->
        AlertDialog(
            onDismissRequest = { onEvent(ChatUiEvent.CancelDeleteAction) },
            title = { Text("删除这条账单？") },
            text = { Text("删除后无法恢复，统计与图表会立即变化。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        onEvent(ChatUiEvent.ConfirmAction(messageId, index))
                        onEvent(ChatUiEvent.CancelDeleteAction)
                    },
                ) { Text("删除") }
            },
            dismissButton = {
                TextButton(onClick = { onEvent(ChatUiEvent.CancelDeleteAction) }) {
                    Text("取消")
                }
            },
        )
    }
}

@Composable
private fun MessageBubble(role: String, content: String) {
    val isUser = role == AiMessage.ROLE_USER
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start,
    ) {
        Surface(
            color = if (isUser) {
                MaterialTheme.colorScheme.primaryContainer
            } else {
                MaterialTheme.colorScheme.surfaceVariant
            },
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.widthIn(max = 320.dp),
        ) {
            Text(
                text = content,
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            )
        }
    }
}

/**
 * 设置问答下方的跳转按钮。
 *
 * 模型可能一次给出多个目标，但界面只保留第一个：设置是纵深菜单，
 * 同时铺一排按钮反而让用户犹豫；其余路径正文里仍然写清楚了。
 */
@Composable
private fun SettingJumpRow(targets: List<String>, onNavigate: (String) -> Unit) {
    val target = targets.firstOrNull() ?: return
    Row(modifier = Modifier.fillMaxWidth()) {
        OutlinedButton(onClick = { onNavigate(target) }) {
            Text(SettingsGuide.targetLabel(target))
        }
    }
}

/**
 * 设置跳转按钮与设置卡片之间的「或」：两种完成方式二选一。
 *
 * 只在同一条消息同时给出跳转按钮和设置卡片时出现；
 * 单独一种方式时没有歧义，不需要这个字。
 */
@Composable
private fun OrRow() {
    Text(
        text = "或",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
    )
}

/**
 * 工具调用链：默认折叠成一行「查看工具调用（N）」。
 *
 * 这是作品里最该被看到的部分——它证明回答里的数字真的来自本地账本，
 * 而不是模型编的。展开后能看到工具名、参数与返回结果。
 */
@Composable
private fun ToolTraceRow(traces: List<ToolTrace>) {
    var expanded by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxWidth()) {
        TextButton(
            onClick = { expanded = !expanded },
            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 4.dp),
        ) {
            Text(
                text = if (expanded) "收起工具调用" else "查看工具调用（${traces.size}）",
                style = MaterialTheme.typography.labelMedium,
            )
        }
        if (expanded) {
            traces.forEach { trace ->
                Surface(
                    color = if (trace.isError) {
                        MaterialTheme.colorScheme.errorContainer
                    } else {
                        MaterialTheme.colorScheme.surface
                    },
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 4.dp),
                ) {
                    Column(Modifier.padding(10.dp)) {
                        Text(
                            text = "${trace.name}(${trace.arguments})",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = trace.result.take(TRACE_PREVIEW_LIMIT),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
        }
    }
}

private const val TRACE_PREVIEW_LIMIT = 400

/** 压缩后的摘要气泡：默认三行，可展开。 */
@Composable
private fun SummaryCard(summary: String) {
    var expanded by remember { mutableStateOf(false) }

    Surface(
        color = MaterialTheme.colorScheme.tertiaryContainer,
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(12.dp)) {
            Text("此前对话摘要", style = MaterialTheme.typography.labelMedium)
            Text(
                text = summary,
                style = MaterialTheme.typography.bodySmall,
                maxLines = if (expanded) Int.MAX_VALUE else 3,
                overflow = TextOverflow.Ellipsis,
            )
            if (summary.length > SUMMARY_COLLAPSE_THRESHOLD) {
                TextButton(
                    onClick = { expanded = !expanded },
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 4.dp),
                ) {
                    Text(if (expanded) "收起" else "展开")
                }
            }
        }
    }
}

private const val SUMMARY_COLLAPSE_THRESHOLD = 60

@Composable
private fun InputBar(
    value: String,
    onValueChange: (String) -> Unit,
    isSending: Boolean,
    onPickImage: () -> Unit,
    onSend: () -> Unit,
    onStop: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // 用文字按钮而不是图标：material-icons-core 里没有图片类图标，
        // 为它单独引入 material-icons-extended 会让 APK 多出几十 MB。
        TextButton(
            onClick = onPickImage,
            enabled = !isSending,
            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp),
        ) { Text("截图") }
        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier.weight(1f),
            placeholder = { Text("说一句话记账，或问点什么") },
            maxLines = 4,
            enabled = !isSending,
        )
        FilledIconButton(
            onClick = { if (isSending) onStop() else onSend() },
            enabled = isSending || value.isNotBlank(),
            modifier = Modifier.padding(start = 8.dp),
        ) {
            Icon(
                if (isSending) Icons.Default.Close else Icons.AutoMirrored.Filled.Send,
                contentDescription = if (isSending) "停止" else "发送",
            )
        }
    }
}

@Composable
private fun EmptyState(onSuggestion: (String) -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text("问点什么，或直接说一笔账", style = MaterialTheme.typography.titleMedium)
        Text(
            text = "例如「昨天吃饭 50」「这个月为什么超支」「给我省钱的建议」。" +
                "也可以点左下角「截图」，把微信/支付宝的付款截图交给 AI 自动记账。",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        suggestions.forEach { suggestion ->
            AssistChip(
                onClick = { onSuggestion(suggestion) },
                label = { Text(suggestion) },
            )
        }
    }
}

@Composable
private fun SetupHint(
    state: ChatUiState,
    onOpenSettings: () -> Unit,
    onConfigure: () -> Unit,
) {
    var showKeyGuide by remember { mutableStateOf(false) }
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier
            .fillMaxWidth()
            .padding(12.dp),
        shape = RoundedCornerShape(16.dp),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = when {
                    !state.config.enabled -> "AI 功能未开启"
                    !state.hasApiKey -> "还没有配置 API Key"
                    else -> "需要先确认隐私说明"
                },
                style = MaterialTheme.typography.titleSmall,
            )
            Text(
                text = when {
                    !state.config.enabled ->
                        "在设置里打开 AI 功能后即可对话。关闭时不会产生任何网络请求。"

                    !state.hasApiKey ->
                        "填入你自己的 API Key（OpenAI 兼容接口）。费用由你的账号承担。"

                    else ->
                        "账单数据会发送给你配置的模型服务商，请在设置页确认后再使用。"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            // 开关与隐私同意都只在设置页完成；只有「已开启、已同意、缺 Key」才直达配置页。
            val needsSettings = !state.config.enabled || !state.config.privacyAccepted
            OutlinedButton(
                onClick = if (needsSettings) onOpenSettings else onConfigure,
            ) {
                Text(if (needsSettings) "去设置" else "去配置 API")
            }

            // 没有 Key 时模型不可用，教程必须随包本地展示，不能指望 AI 自己回答。
            if (!state.hasApiKey) {
                TextButton(onClick = { showKeyGuide = !showKeyGuide }) {
                    Text(if (showKeyGuide) "收起获取 Key 教程" else "如何获取 API Key")
                }
                if (showKeyGuide) {
                    Surface(
                        color = MaterialTheme.colorScheme.surface,
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = SettingsGuide.API_KEY_GUIDE,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(10.dp),
                        )
                    }
                }
            }
        }
    }
}
