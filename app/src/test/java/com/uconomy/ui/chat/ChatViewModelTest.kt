package com.uconomy.ui.chat

import android.content.Context
import android.util.Base64
import androidx.test.core.app.ApplicationProvider
import com.uconomy.data.ai.AiRepository
import com.uconomy.data.ai.AiSettings
import com.uconomy.data.ai.ChatClient
import com.uconomy.data.ai.ChatEngine
import com.uconomy.data.ai.ChatStreamEvent
import com.uconomy.data.ai.ChatRequest
import com.uconomy.data.ai.ContextBuilder
import com.uconomy.data.ai.KeyCipher
import com.uconomy.data.ai.ScreenshotImage
import com.uconomy.data.ai.SecretStore
import com.uconomy.data.ai.ToolExecutor
import com.uconomy.data.ai.ToolRegistry
import com.uconomy.data.local.UconomyDatabase
import com.uconomy.data.model.PendingAction
import com.uconomy.data.model.dayOf
import com.uconomy.data.repository.LedgerRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.ZoneId

/**
 * 对话页 ViewModel：发送状态、卡片确认、错误提示。
 *
 * 与项目里其他 ViewModel 测试同一套做法（Robolectric + 内存库 + Unconfined Main + 轮询等待）。
 */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ChatViewModelTest {

    private val zone: ZoneId = ZoneId.of("Asia/Shanghai")

    private class FakeCipher : KeyCipher {
        override fun encrypt(plain: String): String =
            Base64.encodeToString(plain.toByteArray(), Base64.NO_WRAP)

        override fun decrypt(payload: String): String =
            String(Base64.decode(payload, Base64.NO_WRAP))
    }

    private class FakeChatClient(private val rounds: List<List<ChatStreamEvent>>) : ChatClient {
        var callCount = 0
            private set

        override fun stream(request: ChatRequest): Flow<ChatStreamEvent> = flow {
            val events = rounds.getOrElse(callCount) { emptyList() }
            callCount++
            events.forEach { emit(it) }
        }

        override suspend fun ping(): Result<Unit> = Result.success(Unit)
    }

    private lateinit var db: UconomyDatabase
    private lateinit var repository: LedgerRepository
    private lateinit var settings: AiSettings
    private lateinit var secrets: SecretStore
    private lateinit var viewModel: ChatViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(Dispatchers.Unconfined)
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences(AiSettings.FILE_NAME, Context.MODE_PRIVATE)
            .edit().clear().commit()
        db = UconomyDatabase.buildInMemory(context)
        repository = LedgerRepository(db, zone)
        settings = AiSettings(context)
        secrets = SecretStore(context, FakeCipher())
    }

    @After
    fun tearDown() {
        db.close()
        Dispatchers.resetMain()
    }

    private fun createViewModel(client: ChatClient) {
        val aiRepository = AiRepository(
            db = db,
            ledger = repository,
            settings = settings,
            secrets = secrets,
            engine = ChatEngine(
                client = client,
                executor = ToolExecutor(repository = repository, zone = zone),
                contextBuilder = ContextBuilder(zone = zone),
            ),
            zone = zone,
        )
        viewModel = ChatViewModel(aiRepository, settings, secrets)
    }

    private fun enableAi() {
        settings.setEnabled(true)
        settings.setPrivacyAccepted(true)
        secrets.save("sk-test-key")
    }

    private suspend fun awaitState(predicate: (ChatUiState) -> Boolean): ChatUiState =
        withTimeout(5_000) { viewModel.uiState.first(predicate) }

    @Test
    fun `发送后进入发送态并最终落库两条消息`() = runBlocking {
        enableAi()
        createViewModel(
            FakeChatClient(
                listOf(listOf(ChatStreamEvent.TextDelta("你好"), ChatStreamEvent.Completed)),
            ),
        )
        awaitState { it.currentSessionId > 0L }

        viewModel.onEvent(ChatUiEvent.Send("你好"))

        val done = awaitState { !it.isSending && it.messages.size >= 2 }
        assertEquals(2, done.messages.size)
        assertTrue(done.streamingText.isEmpty())
        assertFalse(done.needsSetup)
    }

    @Test
    fun `确认卡片后账单出现且状态变为已确认`() = runBlocking {
        enableAi()
        createViewModel(
            FakeChatClient(
                listOf(
                    listOf(
                        ChatStreamEvent.ToolCallDelta(
                            index = 0,
                            id = "c0",
                            name = ToolRegistry.PROPOSE_ADD_BILL,
                            argumentsFragment =
                            """{"amount":50,"category":"餐饮","is_income":false}""",
                        ),
                        ChatStreamEvent.Completed,
                    ),
                    listOf(ChatStreamEvent.TextDelta("请确认"), ChatStreamEvent.Completed),
                ),
            ),
        )
        awaitState { it.currentSessionId > 0L }
        viewModel.onEvent(ChatUiEvent.Send("吃饭 50"))

        val withCard = awaitState { state ->
            state.messages.any { it.actions.any { action -> action.isPending } }
        }
        val item = withCard.messages.first { it.actions.any { a -> a.isPending } }
        assertEquals(PendingAction.TYPE_ADD, item.actions.single().type)

        viewModel.onEvent(ChatUiEvent.ConfirmAction(item.id, 0))

        val confirmed = awaitState { state ->
            state.messages.firstOrNull { it.id == item.id }
                ?.actions
                ?.singleOrNull()
                ?.status == PendingAction.STATUS_CONFIRMED
        }
        assertEquals(PendingAction.STATUS_CONFIRMED, confirmed.messages.first { it.id == item.id }.actions.single().status)

        // 账单真的落库了（按固定时区取今天）。
        withTimeout(5_000) {
            var bills = repository.billsBetween(dayOf(System.currentTimeMillis(), zone)).first()
            while (bills.isEmpty()) {
                delay(50)
                bills = repository.billsBetween(dayOf(System.currentTimeMillis(), zone)).first()
            }
            assertEquals(50.0, bills.single().amount, 0.0001)
        }
    }

    @Test
    fun `发送截图后落库文字消息并复位识别态`() = runBlocking {
        enableAi()
        createViewModel(
            FakeChatClient(
                listOf(listOf(ChatStreamEvent.TextDelta("没认出交易"), ChatStreamEvent.Completed)),
            ),
        )
        awaitState { it.currentSessionId > 0L }

        viewModel.onEvent(ChatUiEvent.SendImage(ScreenshotImage(base64 = "QUJD")))

        val done = awaitState { !it.isSending && it.messages.size >= 2 }
        assertFalse(done.isRecognizing)
        assertEquals(2, done.messages.size)
        // 气泡里只显示一句文字，图片本身不进消息表。
        assertTrue(done.messages.first().message.content.contains("截图"))
    }

    @Test
    fun `截图发送后立刻记录待删除的原始 Uri`() = runBlocking {
        enableAi()
        createViewModel(
            FakeChatClient(
                listOf(listOf(ChatStreamEvent.TextDelta("没认出交易"), ChatStreamEvent.Completed)),
            ),
        )
        awaitState { it.currentSessionId > 0L }

        viewModel.onEvent(
            ChatUiEvent.SendImage(
                ScreenshotImage(base64 = "QUJD"),
                sourceUri = "content://media/picker/0/media/42",
            ),
        )

        val asking = awaitState { it.pendingDeleteUri != null }
        assertEquals("content://media/picker/0/media/42", asking.pendingDeleteUri)

        // 等这一轮真正结束再收尾：否则 tearDown 关库时协程还在写，异常会漏到下一个测试类。
        awaitState { !it.isSending && it.messages.size >= 2 }

        // 用户点「保留」后询问不再出现。
        viewModel.onEvent(ChatUiEvent.KeepScreenshot)
        assertNull(viewModel.uiState.value.pendingDeleteUri)
    }

    @Test
    fun `关掉询问开关后不再弹删除询问`() = runBlocking {
        enableAi()
        settings.setAskDeleteScreenshot(false)
        createViewModel(
            FakeChatClient(
                listOf(listOf(ChatStreamEvent.TextDelta("没认出交易"), ChatStreamEvent.Completed)),
            ),
        )
        awaitState { it.currentSessionId > 0L }

        viewModel.onEvent(
            ChatUiEvent.SendImage(
                ScreenshotImage(base64 = "QUJD"),
                sourceUri = "content://media/picker/0/media/42",
            ),
        )

        val done = awaitState { !it.isSending && it.messages.size >= 2 }
        assertNull(done.pendingDeleteUri)
    }

    @Test
    fun `图片读取失败会以提示形式暴露`() = runBlocking {
        enableAi()
        createViewModel(FakeChatClient(emptyList()))
        awaitState { it.currentSessionId > 0L }

        viewModel.onEvent(ChatUiEvent.ImageLoadFailed("这张图片无法读取，请换一张截图试试"))

        assertEquals(
            "这张图片无法读取，请换一张截图试试",
            viewModel.uiState.value.errorMessage?.text,
        )
    }

    @Test
    fun `未配置 Key 时给出可读错误`() = runBlocking {
        settings.setEnabled(true)
        settings.setPrivacyAccepted(true)
        createViewModel(FakeChatClient(emptyList()))
        awaitState { it.currentSessionId > 0L }
        assertTrue(viewModel.uiState.value.needsSetup)

        viewModel.onEvent(ChatUiEvent.Send("你好"))

        val failed = awaitState { it.errorMessage != null }
        assertTrue(failed.errorMessage!!.text.contains("API Key"))
    }

    @Test
    fun `新建会话会切换 currentSessionId`() = runBlocking {
        enableAi()
        createViewModel(FakeChatClient(emptyList()))
        val first = awaitState { it.currentSessionId > 0L }.currentSessionId

        viewModel.onEvent(ChatUiEvent.NewSession)

        val switched = awaitState { it.currentSessionId != first && it.sessions.size == 2 }
        assertEquals(2, switched.sessions.size)
    }

    @Test
    fun `刷新 Key 状态会更新 needsSetup`() = runBlocking {
        enableAi()
        createViewModel(FakeChatClient(emptyList()))
        awaitState { it.currentSessionId > 0L }
        // 先清掉 Key，模拟用户在设置页删除。
        secrets.clear()
        assertTrue(viewModel.uiState.value.hasApiKey)

        viewModel.refreshKeyState()

        assertFalse(viewModel.uiState.value.hasApiKey)
        assertTrue(viewModel.uiState.value.needsSetup)
    }

    @Test
    fun `卡片编辑新建分类按传入的收支方向保存`() = runBlocking {
        createViewModel(FakeChatClient(emptyList()))

        val created = viewModel.createCategory("宠物", "🐱", isIncome = true)

        assertEquals("宠物", created.getOrNull())
        assertTrue(repository.categories(isIncome = true).first().any { it.name == "宠物" })
        assertFalse(repository.categories(isIncome = false).first().any { it.name == "宠物" })
    }
}
