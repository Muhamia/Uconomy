package com.uconomy.data.ai

import android.content.Context
import android.util.Base64
import androidx.test.core.app.ApplicationProvider
import com.uconomy.data.local.entity.AiMessageEntity
import com.uconomy.data.model.AiMessage
import com.uconomy.data.model.Bill
import com.uconomy.data.model.PendingAction
import com.uconomy.data.model.dayOf
import com.uconomy.data.repository.RepositoryTestBase
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json

/**
 * 对话域端到端：发消息 → 工具调用 → 卡片落库 → 用户确认 → 账单出现。
 *
 * 用假 [ChatClient] 固定模型行为，工具执行与消息落库走真实的 Repository 与 Room。
 */
class AiRepositoryTest : RepositoryTestBase() {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private class FakeCipher : KeyCipher {
        override fun encrypt(plain: String): String =
            Base64.encodeToString(plain.toByteArray(), Base64.NO_WRAP)

        override fun decrypt(payload: String): String =
            String(Base64.decode(payload, Base64.NO_WRAP))
    }

    private class FakeChatClient(private val rounds: List<List<ChatStreamEvent>>) : ChatClient {
        var callCount = 0
            private set

        /** 每次请求都留一份，便于断言模型名与是否带了图片。 */
        val requests = mutableListOf<ChatRequest>()

        override fun stream(request: ChatRequest): Flow<ChatStreamEvent> = flow {
            requests += request
            val events = rounds.getOrElse(callCount) { emptyList() }
            callCount++
            events.forEach { emit(it) }
        }

        override suspend fun ping(): Result<Unit> = Result.success(Unit)
    }

    private lateinit var settings: AiSettings
    private lateinit var secrets: SecretStore
    private val json = Json { ignoreUnknownKeys = true }

    /** 设置写入的测试替身：记录「确实被调用了几次、键值是什么」。 */
    private class FakeSettingsGateway : SettingsGateway {
        val values = linkedMapOf(
            SettingsGuide.AI_ENABLED to "true",
            SettingsGuide.AI_MISSED_REMINDER to "true",
            SettingsGuide.AUTO_RECORD_REMIND_TIME to "20:00",
        )
        var applyCount = 0
            private set
        var lastKey: String? = null
            private set
        var lastValue: String? = null
            private set
        var failure: String? = null

        override fun snapshot(): Map<String, String> = values

        override fun apply(key: String, value: String): Result<Unit> {
            applyCount++
            lastKey = key
            lastValue = value
            failure?.let { return Result.failure(IllegalStateException(it)) }
            values[key] = value
            return Result.success(Unit)
        }
    }

    private val settingsGateway = FakeSettingsGateway()

    @Before
    fun setUpAi() {
        context.getSharedPreferences(AiSettings.FILE_NAME, Context.MODE_PRIVATE)
            .edit().clear().commit()
        settings = AiSettings(context)
        secrets = SecretStore(context, FakeCipher())
    }

    private fun repository(
        client: ChatClient,
        gateway: SettingsGateway? = settingsGateway,
    ): AiRepository = AiRepository(
        db = db,
        ledger = repo,
        settings = settings,
        secrets = secrets,
        engine = ChatEngine(
            client = client,
            executor = ToolExecutor(
                repository = repo,
                zone = zone,
                now = { now },
                settings = gateway,
            ),
            contextBuilder = ContextBuilder(zone = zone, now = { now }),
        ),
        compressor = Compressor(client),
        zone = zone,
        now = { now },
        settingsGateway = gateway,
    )

    private fun enableAi() {
        settings.setEnabled(true)
        settings.setPrivacyAccepted(true)
        secrets.save("sk-test-key")
    }

    private fun addBillCall(arguments: String): ChatStreamEvent.ToolCallDelta =
        ChatStreamEvent.ToolCallDelta(
            index = 0,
            id = "c0",
            name = ToolRegistry.PROPOSE_ADD_BILL,
            argumentsFragment = arguments,
        )

    private fun settingCall(arguments: String): ChatStreamEvent.ToolCallDelta =
        ChatStreamEvent.ToolCallDelta(
            index = 0,
            id = "s0",
            name = ToolRegistry.PROPOSE_SETTING,
            argumentsFragment = arguments,
        )

    private fun actionsOf(message: AiMessage): List<PendingAction> =
        message.actionsJson?.let { json.decodeFromString<List<PendingAction>>(it) } ?: emptyList()

    @Test
    fun `发消息会保存用户与助手消息并更新标题`() = runTest {
        enableAi()
        val ai = repository(
            FakeChatClient(
                listOf(
                    listOf(ChatStreamEvent.TextDelta("你好，我是记账助手"), ChatStreamEvent.Completed),
                ),
            ),
        )
        val sessionId = ai.ensureSession()

        val events = ai.send(sessionId, "你好").toList()

        assertTrue(events.any { it is ChatEvent.Done })
        val messages = ai.messages(sessionId).first()
        assertEquals(2, messages.size)
        assertEquals(AiMessage.ROLE_USER, messages[0].role)
        assertEquals("你好", messages[0].content)
        assertEquals(AiMessage.ROLE_ASSISTANT, messages[1].role)
        assertEquals("你好，我是记账助手", messages[1].content)

        val session = ai.sessions().first().single()
        assertEquals("你好", session.title)
    }

    @Test
    fun `卡片确认后账单以 ai 来源落库`() = runTest {
        enableAi()
        val ai = repository(
            FakeChatClient(
                listOf(
                    listOf(
                        addBillCall(
                            """{"amount":50,"category":"餐饮","is_income":false,"note":"午饭"}""",
                        ),
                        ChatStreamEvent.Completed,
                    ),
                    listOf(ChatStreamEvent.TextDelta("请确认"), ChatStreamEvent.Completed),
                ),
            ),
        )
        val sessionId = ai.ensureSession()

        ai.send(sessionId, "昨天吃饭 50").toList()

        val messages = ai.messages(sessionId).first()
        val assistant = messages.last { it.role == AiMessage.ROLE_ASSISTANT }
        val actions = actionsOf(assistant)
        assertEquals(1, actions.size)
        assertEquals(PendingAction.STATUS_PENDING, actions.single().status)

        // 确认前不能有账单。
        assertEquals(0, repo.billsBetween(dayOf(now, zone)).first().size)

        val result = ai.confirmAction(assistant.id, 0)
        assertTrue(result.isSuccess)

        val bills = repo.billsBetween(dayOf(now, zone)).first()
        assertEquals(1, bills.size)
        assertEquals(50.0, bills.single().amount, 0.0001)
        assertEquals("餐饮", bills.single().category)
        assertEquals(Bill.SOURCE_AI, bills.single().source)
        assertEquals("午饭", bills.single().note)

        // 卡片状态回写为已确认，重复确认不再新增账单。
        val updated = ai.messages(sessionId).first().first { it.id == assistant.id }
        assertEquals(
            PendingAction.STATUS_CONFIRMED,
            actionsOf(updated).single().status,
        )
        assertTrue(ai.confirmAction(assistant.id, 0).isSuccess)
        assertEquals(1, repo.billsBetween(dayOf(now, zone)).first().size)
    }

    @Test
    fun `忽略卡片不会写账单`() = runTest {
        enableAi()
        val ai = repository(
            FakeChatClient(
                listOf(
                    listOf(
                        addBillCall("""{"amount":30,"category":"餐饮","is_income":false}"""),
                        ChatStreamEvent.Completed,
                    ),
                    listOf(ChatStreamEvent.TextDelta("好的"), ChatStreamEvent.Completed),
                ),
            ),
        )
        val sessionId = ai.ensureSession()
        ai.send(sessionId, "记 30").toList()

        val assistant = ai.messages(sessionId).first().last { it.role == AiMessage.ROLE_ASSISTANT }
        assertTrue(ai.dismissAction(assistant.id, 0).isSuccess)

        assertEquals(0, repo.billsBetween(dayOf(now, zone)).first().size)
        val updated = ai.messages(sessionId).first().first { it.id == assistant.id }
        assertEquals(PendingAction.STATUS_DISMISSED, actionsOf(updated).single().status)
    }

    @Test
    fun `改金额后确认使用新金额`() = runTest {
        enableAi()
        val ai = repository(
            FakeChatClient(
                listOf(
                    listOf(
                        addBillCall("""{"amount":268,"category":"餐饮","is_income":false}"""),
                        ChatStreamEvent.Completed,
                    ),
                    listOf(ChatStreamEvent.TextDelta("请确认"), ChatStreamEvent.Completed),
                ),
            ),
        )
        val sessionId = ai.ensureSession()
        ai.send(sessionId, "和老王吃饭 268 AA").toList()

        val assistant = ai.messages(sessionId).first().last { it.role == AiMessage.ROLE_ASSISTANT }
        val action = actionsOf(assistant).single()

        assertTrue(ai.updateAction(assistant.id, 0, action.copy(amount = 134.0)).isSuccess)
        assertTrue(ai.confirmAction(assistant.id, 0).isSuccess)

        val bill = repo.billsBetween(dayOf(now, zone)).first().single()
        assertEquals(134.0, bill.amount, 0.0001)
    }

    @Test
    fun `未开启 AI 时直接失败且不写库`() = runTest {
        val ai = repository(FakeChatClient(emptyList()))
        val sessionId = ai.ensureSession()

        val events = ai.send(sessionId, "你好").toList()

        val failed = events.filterIsInstance<ChatEvent.Failed>().single()
        assertTrue(failed.message.contains("未开启"))
        assertTrue(ai.messages(sessionId).first().isEmpty())
    }

    @Test
    fun `未配置 Key 时直接失败`() = runTest {
        settings.setEnabled(true)
        val ai = repository(FakeChatClient(emptyList()))
        val sessionId = ai.ensureSession()

        val events = ai.send(sessionId, "你好").toList()

        val failed = events.filterIsInstance<ChatEvent.Failed>().single()
        assertTrue(failed.message.contains("API Key"))
    }

    @Test
    fun `ensureSession 复用最近会话而不是每次新建`() = runTest {
        val ai = repository(FakeChatClient(emptyList()))

        val first = ai.ensureSession()
        val second = ai.ensureSession()

        assertEquals(first, second)
        assertEquals(1, ai.sessions().first().size)
    }

    @Test
    fun `删除会话会连同消息一起删掉`() = runTest {
        enableAi()
        val ai = repository(
            FakeChatClient(
                listOf(listOf(ChatStreamEvent.TextDelta("在"), ChatStreamEvent.Completed)),
            ),
        )
        val sessionId = ai.ensureSession()
        ai.send(sessionId, "你好").toList()
        assertFalse(ai.messages(sessionId).first().isEmpty())

        ai.deleteSession(sessionId)

        assertTrue(ai.sessions().first().isEmpty())
        assertTrue(ai.messages(sessionId).first().isEmpty())
    }

    @Test
    fun `压缩会写入摘要并归档旧消息`() = runTest {
        enableAi()
        val client = FakeChatClient(
            listOf(listOf(ChatStreamEvent.TextDelta("早期对话摘要"), ChatStreamEvent.Completed)),
        )
        val ai = repository(client)
        val sessionId = ai.ensureSession()

        val dao = db.aiChatDao()
        repeat(15) { index ->
            dao.insertMessage(
                AiMessageEntity(
                    sessionId = sessionId,
                    role = AiMessage.ROLE_USER,
                    content = "第 $index 条",
                    toolCallsJson = null,
                    toolCallId = null,
                    actionsJson = null,
                    archived = false,
                    createdAt = index.toLong() + 1,
                ),
            )
        }

        val result = ai.compress(sessionId)

        assertTrue(result.isSuccess)
        assertEquals(5, result.getOrThrow().archivedCount)
        assertEquals("早期对话摘要", ai.sessions().first().single().summary)
        // 上下文只剩最近 10 条；UI 仍能看到全部。
        assertEquals(10, ai.activeMessageCount(sessionId))
        assertEquals(15, ai.messages(sessionId).first().size)
    }

    @Test
    fun `消息太少时压缩直接失败且不调用模型`() = runTest {
        enableAi()
        val client = FakeChatClient(emptyList())
        val ai = repository(client)
        val sessionId = ai.ensureSession()
        val dao = db.aiChatDao()
        repeat(3) { index ->
            dao.insertMessage(
                AiMessageEntity(
                    sessionId = sessionId,
                    role = AiMessage.ROLE_USER,
                    content = "第 $index 条",
                    toolCallsJson = null,
                    toolCallId = null,
                    actionsJson = null,
                    archived = false,
                    createdAt = index.toLong() + 1,
                ),
            )
        }

        val result = ai.compress(sessionId)

        assertTrue(result.isFailure)
        assertEquals(0, client.callCount)
    }

    @Test
    fun `编辑卡片后确认使用新的分类与时间`() = runTest {
        enableAi()
        val ai = repository(
            FakeChatClient(
                listOf(
                    listOf(
                        addBillCall("""{"amount":50,"category":"餐饮","is_income":false}"""),
                        ChatStreamEvent.Completed,
                    ),
                    listOf(ChatStreamEvent.TextDelta("请确认"), ChatStreamEvent.Completed),
                ),
            ),
        )
        val sessionId = ai.ensureSession()
        ai.send(sessionId, "记 50").toList()

        val assistant = ai.messages(sessionId).first().last { it.role == AiMessage.ROLE_ASSISTANT }
        val action = actionsOf(assistant).single()
        val newTime = at("2026-11-10T19:00:00+08:00")

        assertTrue(
            ai.updateAction(
                assistant.id,
                0,
                action.copy(category = "交通", time = newTime, note = "打车"),
            ).isSuccess,
        )
        assertTrue(ai.confirmAction(assistant.id, 0).isSuccess)

        val bill = repo.billsBetween(dayOf(newTime, zone)).first().single()
        assertEquals("交通", bill.category)
        assertEquals(newTime, bill.time)
        assertEquals("打车", bill.note)
        assertEquals(50.0, bill.amount, 0.0001)
    }

    @Test
    fun `已确认的卡片不允许再改`() = runTest {
        enableAi()
        val ai = repository(
            FakeChatClient(
                listOf(
                    listOf(
                        addBillCall("""{"amount":50,"category":"餐饮","is_income":false}"""),
                        ChatStreamEvent.Completed,
                    ),
                    listOf(ChatStreamEvent.TextDelta("请确认"), ChatStreamEvent.Completed),
                ),
            ),
        )
        val sessionId = ai.ensureSession()
        ai.send(sessionId, "记 50").toList()

        val assistant = ai.messages(sessionId).first().last { it.role == AiMessage.ROLE_ASSISTANT }
        val action = actionsOf(assistant).single()
        ai.confirmAction(assistant.id, 0)

        val result = ai.updateAction(assistant.id, 0, action.copy(amount = 1.0))
        assertTrue(result.isFailure)
        // 账单仍是确认时的金额。
        assertEquals(50.0, repo.billsBetween(dayOf(now, zone)).first().single().amount, 0.0001)
    }

    @Test
    fun `设置卡片确认后才真正写入设置`() = runTest {
        enableAi()
        val gateway = FakeSettingsGateway()
        val ai = repository(
            FakeChatClient(
                listOf(
                    listOf(
                        settingCall(
                            """{"key":"ai_missed_reminder","value":"false","reason":"不想被提醒"}""",
                        ),
                        ChatStreamEvent.Completed,
                    ),
                    listOf(ChatStreamEvent.TextDelta("请确认"), ChatStreamEvent.Completed),
                ),
            ),
            gateway,
        )
        val sessionId = ai.ensureSession()
        ai.send(sessionId, "关掉漏记提醒").toList()

        val assistant = ai.messages(sessionId).first().last { it.role == AiMessage.ROLE_ASSISTANT }
        val action = actionsOf(assistant).single()
        assertEquals(PendingAction.TYPE_SETTING, action.type)
        assertEquals(SettingsGuide.AI_MISSED_REMINDER, action.settingKey)
        assertEquals("false", action.settingValue)
        // 生成卡片时还没有写设置。
        assertEquals(0, gateway.applyCount)

        assertTrue(ai.confirmAction(assistant.id, 0).isSuccess)
        assertEquals(1, gateway.applyCount)
        assertEquals(SettingsGuide.AI_MISSED_REMINDER, gateway.lastKey)
        assertEquals("false", gateway.lastValue)

        val confirmed = ai.messages(sessionId).first()
            .last { it.role == AiMessage.ROLE_ASSISTANT }
        assertEquals(PendingAction.STATUS_CONFIRMED, actionsOf(confirmed).single().status)
    }

    @Test
    fun `忽略设置卡片不会写设置`() = runTest {
        enableAi()
        val gateway = FakeSettingsGateway()
        val ai = repository(
            FakeChatClient(
                listOf(
                    listOf(
                        settingCall("""{"key":"watch_wechat","value":"false"}"""),
                        ChatStreamEvent.Completed,
                    ),
                    listOf(ChatStreamEvent.TextDelta("请确认"), ChatStreamEvent.Completed),
                ),
            ),
            gateway,
        )
        val sessionId = ai.ensureSession()
        ai.send(sessionId, "别监听微信").toList()

        val assistant = ai.messages(sessionId).first().last { it.role == AiMessage.ROLE_ASSISTANT }
        assertTrue(ai.dismissAction(assistant.id, 0).isSuccess)

        assertEquals(0, gateway.applyCount)
        val dismissed = ai.messages(sessionId).first()
            .last { it.role == AiMessage.ROLE_ASSISTANT }
        assertEquals(PendingAction.STATUS_DISMISSED, actionsOf(dismissed).single().status)
    }

    @Test
    fun `设置写入失败时卡片保持待确认`() = runTest {
        enableAi()
        val gateway = FakeSettingsGateway().apply {
            // 当前为关闭，才能生成「打开 AI」的卡片；再用失败模拟未同意隐私。
            values[SettingsGuide.AI_ENABLED] = "false"
            failure = "请先在「设置 → AI」手动同意隐私说明"
        }
        val ai = repository(
            FakeChatClient(
                listOf(
                    listOf(
                        settingCall("""{"key":"ai_enabled","value":"true"}"""),
                        ChatStreamEvent.Completed,
                    ),
                    listOf(ChatStreamEvent.TextDelta("请确认"), ChatStreamEvent.Completed),
                ),
            ),
            gateway,
        )
        val sessionId = ai.ensureSession()
        ai.send(sessionId, "打开 AI").toList()

        val assistant = ai.messages(sessionId).first().last { it.role == AiMessage.ROLE_ASSISTANT }
        val result = ai.confirmAction(assistant.id, 0)

        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()?.message.orEmpty().contains("隐私"))
        val after = ai.messages(sessionId).first()
            .last { it.role == AiMessage.ROLE_ASSISTANT }
        // 失败不落「已确认」，用户可以改完再点。
        assertEquals(PendingAction.STATUS_PENDING, actionsOf(after).single().status)
    }

    @Test
    fun `空输入不会产生任何消息`() = runTest {
        enableAi()
        val ai = repository(FakeChatClient(emptyList()))
        val sessionId = ai.ensureSession()

        val events = ai.send(sessionId, "   ").toList()

        assertTrue(events.isEmpty())
        assertTrue(ai.messages(sessionId).first().isEmpty())
    }

    @Test
    fun `截图轮次用识图模型，且图片不进入历史`() = runTest {
        enableAi()
        settings.setModel("text-model")
        settings.setVisionModel("vision-model")
        val client = FakeChatClient(
            listOf(
                listOf(
                    addBillCall(
                        """{"amount":32.5,"category":"餐饮","is_income":false,"note":"瑞幸咖啡"}""",
                    ),
                    ChatStreamEvent.Completed,
                ),
                listOf(
                    ChatStreamEvent.TextDelta("识别到一笔：瑞幸咖啡 32.5 元"),
                    ChatStreamEvent.Completed,
                ),
                listOf(ChatStreamEvent.TextDelta("记的是瑞幸咖啡"), ChatStreamEvent.Completed),
            ),
        )
        val ai = repository(client)
        val sessionId = ai.ensureSession()

        ai.sendImage(sessionId, ScreenshotImage(base64 = "QUJD")).toList()

        val imageTurn = client.requests.first()
        assertEquals("vision-model", imageTurn.model)
        val sentLast = imageTurn.messages.last()
        assertEquals(AiMessage.ROLE_USER, sentLast.role)
        assertEquals("data:image/jpeg;base64,QUJD", sentLast.imageDataUrl)

        // 落库的是文字：气泡与历史里都没有 base64。
        val stored = ai.messages(sessionId).first().first { it.role == AiMessage.ROLE_USER }
        assertTrue(stored.content.contains("截图"))
        assertTrue(!stored.content.contains("base64"))

        // 之后的文字对话既不带图，也用回对话模型。
        ai.send(sessionId, "刚才那笔是什么").toList()

        val textTurn = client.requests.last()
        assertEquals("text-model", textTurn.model)
        assertTrue(textTurn.messages.all { it.imageDataUrl == null })
    }

    @Test
    fun `截图卡片确认后账单以 ai 来源落库`() = runTest {
        enableAi()
        val ai = repository(
            FakeChatClient(
                listOf(
                    listOf(
                        addBillCall(
                            """{"amount":32.5,"category":"餐饮","is_income":false,"time":"12:30","note":"瑞幸咖啡"}""",
                        ),
                        ChatStreamEvent.Completed,
                    ),
                    listOf(ChatStreamEvent.TextDelta("请确认"), ChatStreamEvent.Completed),
                ),
            ),
        )
        val sessionId = ai.ensureSession()

        ai.sendImage(sessionId, ScreenshotImage(base64 = "QUJD")).toList()

        val assistant = ai.messages(sessionId).first().last { it.role == AiMessage.ROLE_ASSISTANT }
        assertEquals(1, actionsOf(assistant).size)
        assertTrue(ai.confirmAction(assistant.id, 0).isSuccess)

        val bill = repo.billsBetween(dayOf(now, zone)).first().single()
        assertEquals(32.5, bill.amount, 0.0001)
        assertEquals("瑞幸咖啡", bill.note)
        assertEquals(Bill.SOURCE_AI, bill.source)
    }

    @Test
    fun `一张截图里的多笔交易各生成一张卡片`() = runTest {
        enableAi()
        val client = FakeChatClient(
            listOf(
                listOf(
                    ChatStreamEvent.ToolCallDelta(
                        index = 0,
                        id = "c0",
                        name = ToolRegistry.PROPOSE_ADD_BILL,
                        argumentsFragment = """{"amount":18,"category":"餐饮","is_income":false}""",
                    ),
                    ChatStreamEvent.ToolCallDelta(
                        index = 1,
                        id = "c1",
                        name = ToolRegistry.PROPOSE_ADD_BILL,
                        argumentsFragment = """{"amount":6,"category":"交通","is_income":false}""",
                    ),
                    ChatStreamEvent.Completed,
                ),
                listOf(ChatStreamEvent.TextDelta("识别到两笔"), ChatStreamEvent.Completed),
            ),
        )
        val ai = repository(client)
        val sessionId = ai.ensureSession()

        ai.sendImage(sessionId, ScreenshotImage(base64 = "QUJD")).toList()

        val assistant = ai.messages(sessionId).first().last { it.role == AiMessage.ROLE_ASSISTANT }
        val actions = actionsOf(assistant)
        assertEquals(listOf(18.0, 6.0), actions.map { it.amount })
        assertEquals(listOf("餐饮", "交通"), actions.map { it.category })
    }

    @Test
    fun `未配置识图模型时回退到对话模型`() = runTest {
        enableAi()
        settings.setModel("only-model")
        val client = FakeChatClient(
            listOf(listOf(ChatStreamEvent.TextDelta("没认出交易"), ChatStreamEvent.Completed)),
        )
        val ai = repository(client)
        val sessionId = ai.ensureSession()

        ai.sendImage(sessionId, ScreenshotImage(base64 = "QUJD")).toList()

        assertEquals("only-model", client.requests.single().model)
    }

    @Test
    fun `未开启 AI 时发送截图直接失败且不写库`() = runTest {
        val ai = repository(FakeChatClient(emptyList()))
        val sessionId = ai.ensureSession()

        val events = ai.sendImage(sessionId, ScreenshotImage(base64 = "QUJD")).toList()

        val failed = events.filterIsInstance<ChatEvent.Failed>().single()
        assertTrue(failed.message.contains("未开启"))
        assertTrue(ai.messages(sessionId).first().isEmpty())
    }

    @Test
    fun `卡片编辑时新建的自定义分类可以直接用于确认`() = runTest {
        enableAi()
        val ai = repository(
            FakeChatClient(
                listOf(
                    listOf(
                        addBillCall("""{"amount":20,"category":"餐饮","is_income":false}"""),
                        ChatStreamEvent.Completed,
                    ),
                    listOf(ChatStreamEvent.TextDelta("请确认"), ChatStreamEvent.Completed),
                ),
            ),
        )
        val sessionId = ai.ensureSession()
        ai.send(sessionId, "买猫粮 20").toList()
        val assistant = ai.messages(sessionId).first()
            .last { it.role == AiMessage.ROLE_ASSISTANT }
        val action = actionsOf(assistant).single()

        // 卡片编辑里新建分类：与分类管理页走同一个 addCategory。
        val created = ai.addCategory("宠物", isIncome = false, emoji = "🐱")

        assertTrue(created.isSuccess)
        assertEquals("宠物", created.getOrNull())
        assertTrue(ai.categories(isIncome = false).first().any { it.name == "宠物" })

        assertTrue(ai.updateAction(assistant.id, 0, action.copy(category = "宠物")).isSuccess)
        assertTrue(ai.confirmAction(assistant.id, 0).isSuccess)

        val bills = repo.billsBetween(dayOf(now, zone)).first()
        assertEquals("宠物", bills.single().category)
    }

    @Test
    fun `新建分类的非法输入以失败结果返回`() = runTest {
        val ai = repository(FakeChatClient(emptyList()))

        // 同方向重名：预设「餐饮」已存在（名字首尾空格会先被 trim）。
        val duplicated = ai.addCategory(" 餐饮 ", isIncome = false, emoji = "🐱")
        assertTrue(duplicated.isFailure)
        assertTrue(duplicated.exceptionOrNull()?.message.orEmpty().contains("已存在"))

        // 图标必须是单个 emoji。
        val badEmoji = ai.addCategory("宠物", isIncome = false, emoji = "A")
        assertTrue(badEmoji.isFailure)
    }
}
