package com.uconomy.data.ai

import com.uconomy.data.model.PendingAction
import com.uconomy.data.repository.RepositoryTestBase
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 工具执行器：读工具必须返回真实数据，写工具**绝不能落库**。
 *
 * 继承 [RepositoryTestBase] 用同一个内存 Room 与固定时区（Asia/Shanghai, 2026-11-12 12:00）。
 */
class ToolExecutorTest : RepositoryTestBase() {

    private lateinit var executor: ToolExecutor

    /** 造一个最小可用的记忆实现，避免测试依赖真实文件系统。 */
    private class FakeMemory : AiMemory {
        var content: String = ""
        override fun read(): String = content
        override fun write(content: String): Result<Unit> = runCatching {
            require(content.isNotBlank()) { "记忆内容不能为空" }
            this.content = content.trim()
        }
        override fun clear() {
            content = ""
        }
    }

    private val memory = FakeMemory()

    /** 设置网关的测试替身：记录写入次数，验证「只出卡片」的边界。 */
    private class FakeSettings : SettingsGateway {
        val values = linkedMapOf(
            SettingsGuide.AI_ENABLED to "true",
            SettingsGuide.AI_START_PAGE to "home",
            SettingsGuide.AI_MISSED_REMINDER to "true",
            SettingsGuide.AI_ASK_DELETE_SCREENSHOT to "true",
            SettingsGuide.AUTO_RECORD_ENABLED to "false",
            SettingsGuide.AUTO_RECORD_NOTIFY to "true",
            SettingsGuide.AUTO_RECORD_REMIND to "true",
            SettingsGuide.AUTO_RECORD_REMIND_TIME to "20:00",
            SettingsGuide.WATCH_WECHAT to "true",
            SettingsGuide.WATCH_ALIPAY to "true",
            SettingsGuide.READ_ONLY_HAS_API_KEY to "false",
        )
        var applyCount = 0

        override fun snapshot(): Map<String, String> = values

        override fun apply(key: String, value: String): Result<Unit> {
            applyCount++
            values[key] = value
            return Result.success(Unit)
        }
    }

    private val settingsGateway = FakeSettings()

    @Before
    fun setUpExecutor() {
        executor = ToolExecutor(
            repository = repo,
            memory = memory,
            zone = zone,
            now = { now },
            settings = settingsGateway,
        )
    }

    private suspend fun listBills(args: String): ToolOutcome =
        executor.execute(ToolRegistry.LIST_BILLS, args)

    private suspend fun proposeAdd(args: String): ToolOutcome =
        executor.execute(ToolRegistry.PROPOSE_ADD_BILL, args)

    // ---- list_bills ----

    @Test
    fun `list_bills 返回区间内条目并带日期时间`() = runTest {
        repo.add(bill(amount = 50.0, time = at("2026-11-12T08:30:00+08:00")))
        repo.add(bill(amount = 20.0, category = "交通", time = at("2026-11-11T19:00:00+08:00")))

        val outcome = listBills("""{"from":"2026-11-11","to":"2026-11-12"}""")

        assertTrue(outcome is ToolOutcome.Read)
        val content = outcome.content
        assertTrue(content.contains("\"count\":2"))
        assertTrue(content.contains("2026-11-12"))
        assertTrue(content.contains("08:30"))
        assertTrue(content.contains("交通"))
        assertFalse(content.contains("\"truncated\":true"))
    }

    @Test
    fun `list_bills 按分类与方向过滤`() = runTest {
        repo.add(bill(amount = 50.0, category = "餐饮"))
        repo.add(bill(amount = 80.0, category = "交通"))
        repo.add(bill(amount = 3000.0, category = "工资", isIncome = true))

        val onlyFood = listBills("""{"from":"2026-11-01","to":"2026-11-30","category":"餐饮"}""")
        assertTrue(onlyFood.content.contains("\"count\":1"))
        assertTrue(onlyFood.content.contains("餐饮"))

        val onlyIncome = listBills("""{"from":"2026-11-01","to":"2026-11-30","is_income":true}""")
        assertTrue(onlyIncome.content.contains("\"count\":1"))
        assertTrue(onlyIncome.content.contains("工资"))
    }

    @Test
    fun `list_bills 超过上限时截断并给出提示`() = runTest {
        repeat(ToolRegistry.MAX_LIST_BILLS + 3) { index ->
            repo.add(bill(amount = index + 1.0, time = now - index * 1000L))
        }

        val outcome = listBills("""{"from":"2026-11-12","to":"2026-11-12"}""")

        assertTrue(outcome.content.contains("\"count\":${ToolRegistry.MAX_LIST_BILLS + 3}"))
        assertTrue(outcome.content.contains("\"truncated\":true"))
        assertTrue(outcome.content.contains("hint"))
    }

    @Test
    fun `list_bills 的日期格式错误返回可读错误`() = runTest {
        val outcome = listBills("""{"from":"11/01/2026","to":"2026-11-30"}""")

        assertTrue(outcome is ToolOutcome.Error)
        assertTrue(outcome.content.contains("YYYY-MM-DD"))
    }

    @Test
    fun `list_bills 结束日期早于起始日期被拒`() = runTest {
        val outcome = listBills("""{"from":"2026-11-30","to":"2026-11-01"}""")

        assertTrue(outcome is ToolOutcome.Error)
        assertTrue(outcome.content.contains("结束日期不能早于起始日期"))
    }

    @Test
    fun `list_bills 区间超过一年被拒`() = runTest {
        val outcome = listBills("""{"from":"2024-01-01","to":"2026-11-30"}""")

        assertTrue(outcome is ToolOutcome.Error)
        assertTrue(outcome.content.contains("最多查询"))
    }

    // ---- propose_add_bill ----

    @Test
    fun `propose_add_bill 只生成卡片，不写入数据库`() = runTest {
        val outcome = proposeAdd(
            """{"amount":50,"category":"餐饮","is_income":false,"note":"午饭"}""",
        )

        assertTrue(outcome is ToolOutcome.Write)
        val action = (outcome as ToolOutcome.Write).action
        assertEquals(PendingAction.TYPE_ADD, action.type)
        assertEquals(PendingAction.STATUS_PENDING, action.status)
        assertEquals(50.0, action.amount!!, 0.0001)
        assertEquals("餐饮", action.category)
        assertEquals(false, action.isIncome)
        assertEquals("午饭", action.note)
        assertTrue(outcome.content.contains("pending_confirmation"))

        // 关键：工具本身不落库。
        assertEquals(0, repo.billsBetween(todayRange()).first().size)
    }

    @Test
    fun `propose_add_bill 金额四舍五入到分`() = runTest {
        val outcome = proposeAdd(
            """{"amount":50.005,"category":"餐饮","is_income":false}""",
        )

        assertEquals(50.01, (outcome as ToolOutcome.Write).action.amount!!, 0.0001)
    }

    @Test
    fun `propose_add_bill 金额非正数被拒`() = runTest {
        val outcome = proposeAdd("""{"amount":0,"category":"餐饮","is_income":false}""")

        assertTrue(outcome is ToolOutcome.Error)
        assertTrue(outcome.content.contains("金额必须大于 0"))
    }

    @Test
    fun `propose_add_bill 分类不存在时列出可用分类`() = runTest {
        val outcome = proposeAdd(
            """{"amount":10,"category":"咖啡","is_income":false}""",
        )

        assertTrue(outcome is ToolOutcome.Error)
        assertTrue(outcome.content.contains("分类「咖啡」不存在"))
        assertTrue(outcome.content.contains("餐饮"))
    }

    @Test
    fun `propose_add_bill 按收入方向校验分类`() = runTest {
        // 工资是收入分类，不允许用在支出上。
        val outcome = proposeAdd(
            """{"amount":10,"category":"工资","is_income":false}""",
        )

        assertTrue(outcome is ToolOutcome.Error)
        assertTrue(outcome.content.contains("不存在"))
    }

    @Test
    fun `propose_add_bill 备注超长被拒而不是静默截断`() = runTest {
        val note = "啊".repeat(201)
        val outcome = proposeAdd(
            """{"amount":10,"category":"餐饮","is_income":false,"note":"$note"}""",
        )

        assertTrue(outcome is ToolOutcome.Error)
        assertTrue(outcome.content.contains("备注最多"))
    }

    @Test
    fun `propose_add_bill 不传日期时今天用当前时刻`() = runTest {
        val outcome = proposeAdd("""{"amount":10,"category":"餐饮","is_income":false}""")

        assertEquals(now, (outcome as ToolOutcome.Write).action.time)
    }

    @Test
    fun `propose_add_bill 历史日期默认中午十二点`() = runTest {
        val outcome = proposeAdd(
            """{"amount":10,"category":"餐饮","is_income":false,"date":"2026-11-11"}""",
        )

        assertEquals(
            at("2026-11-11T12:00:00+08:00"),
            (outcome as ToolOutcome.Write).action.time,
        )
    }

    @Test
    fun `propose_add_bill 显式时间优先于默认值`() = runTest {
        val outcome = proposeAdd(
            """{"amount":10,"category":"餐饮","is_income":false,"date":"2026-11-11","time":"18:30"}""",
        )

        assertEquals(
            at("2026-11-11T18:30:00+08:00"),
            (outcome as ToolOutcome.Write).action.time,
        )
    }

    @Test
    fun `propose_add_bill 时间格式错误返回可读错误`() = runTest {
        val outcome = proposeAdd(
            """{"amount":10,"category":"餐饮","is_income":false,"time":"6点半"}""",
        )

        assertTrue(outcome is ToolOutcome.Error)
        assertTrue(outcome.content.contains("HH:mm"))
    }

    @Test
    fun `未知工具返回错误而不是崩溃`() = runTest {
        val outcome = executor.execute("drop_database", "{}")

        assertTrue(outcome is ToolOutcome.Error)
        assertTrue(outcome.content.contains("未知工具"))
    }

    @Test
    fun `非法 JSON 参数返回错误`() = runTest {
        val outcome = executor.execute(ToolRegistry.LIST_BILLS, "{oops")

        assertTrue(outcome is ToolOutcome.Error)
        assertTrue(outcome.content.contains("合法 JSON"))
    }

    // ---- 统计类工具 ----

    @Test
    fun `summarize 返回收入支出与结余`() = runTest {
        repo.add(bill(amount = 100.0, category = "餐饮"))
        repo.add(bill(amount = 300.0, category = "工资", isIncome = true))

        val outcome = executor.execute(
            ToolRegistry.SUMMARIZE,
            """{"from":"2026-11-12","to":"2026-11-12"}""",
        )

        assertTrue(outcome is ToolOutcome.Read)
        assertTrue(outcome.content.contains("\"expense\":100.0"))
        assertTrue(outcome.content.contains("\"income\":300.0"))
        assertTrue(outcome.content.contains("\"balance\":200.0"))
    }

    @Test
    fun `category_breakdown 按金额降序并给出占比`() = runTest {
        repo.add(bill(amount = 50.0, category = "餐饮"))
        repo.add(bill(amount = 150.0, category = "交通"))

        val outcome = executor.execute(
            ToolRegistry.CATEGORY_BREAKDOWN,
            """{"from":"2026-11-12","to":"2026-11-12"}""",
        )

        assertTrue(outcome is ToolOutcome.Read)
        assertTrue(outcome.content.contains("\"total\":200.0"))
        // 交通 150 在餐饮 50 之前。
        assertTrue(outcome.content.indexOf("交通") < outcome.content.indexOf("餐饮"))
        assertTrue(outcome.content.contains("\"ratio\":0.75"))
    }

    @Test
    fun `trend 返回按日分桶`() = runTest {
        repo.add(bill(amount = 10.0, time = at("2026-11-12T08:00:00+08:00")))

        val outcome = executor.execute(
            ToolRegistry.TREND,
            """{"from":"2026-11-11","to":"2026-11-12","granularity":"day"}""",
        )

        assertTrue(outcome is ToolOutcome.Read)
        assertTrue(outcome.content.contains("\"granularity\":\"day\""))
        assertTrue(outcome.content.contains("2026-11-12"))
        assertTrue(outcome.content.contains("2026-11-11"))
    }

    @Test
    fun `search_bills 命中备注关键字`() = runTest {
        repo.add(bill(amount = 32.0, category = "餐饮", note = "咖啡"))
        repo.add(bill(amount = 15.0, category = "交通", note = "地铁"))

        val outcome = executor.execute(
            ToolRegistry.SEARCH_BILLS,
            """{"keyword":"咖啡","from":"2026-11-01","to":"2026-11-30"}""",
        )

        assertTrue(outcome is ToolOutcome.Read)
        assertTrue(outcome.content.contains("\"count\":1"))
        assertTrue(outcome.content.contains("咖啡"))
    }

    @Test
    fun `list_categories 返回名称与图标`() = runTest {
        val outcome = executor.execute(ToolRegistry.LIST_CATEGORIES, """{"is_income":false}""")

        assertTrue(outcome is ToolOutcome.Read)
        assertTrue(outcome.content.contains("餐饮"))
        assertTrue(outcome.content.contains("\"is_income\":false"))
        // 预设分类都带图标。
        assertTrue(outcome.content.contains("\"emoji\":\"🍜\""))
    }

    @Test
    fun `spending_habits 能识别每天固定的餐饮支出`() = runTest {
        repeat(14) { index ->
            val day = now - index * 86_400_000L
            repo.add(bill(amount = 20.0, category = "餐饮", time = day))
            repo.add(bill(amount = 25.0, category = "餐饮", time = day + 3_600_000L))
        }

        val outcome = executor.execute(ToolRegistry.SPENDING_HABITS, """{"days":14}""")

        assertTrue(outcome is ToolOutcome.Read)
        assertTrue(outcome.content.contains("\"has_enough_data\":true"))
        assertTrue(outcome.content.contains("\"category\":\"餐饮\""))
        assertTrue(outcome.content.contains("\"total_count\":28"))
    }

    // ---- 修改 / 删除卡片 ----

    @Test
    fun `propose_update_bill 只出卡片不改库`() = runTest {
        val id = repo.add(bill(amount = 50.0, category = "餐饮"))

        val outcome = executor.execute(
            ToolRegistry.PROPOSE_UPDATE_BILL,
            """{"bill_id":$id,"amount":80}""",
        )

        assertTrue(outcome is ToolOutcome.Write)
        val action = (outcome as ToolOutcome.Write).action
        assertEquals(PendingAction.TYPE_UPDATE, action.type)
        assertEquals(id, action.billId)
        assertEquals(80.0, action.amount!!, 0.0001)
        assertEquals("餐饮", action.category)

        assertEquals(50.0, repo.billById(id)!!.amount, 0.0001)
    }

    @Test
    fun `propose_update_bill 拒绝不存在的账单`() = runTest {
        val outcome = executor.execute(
            ToolRegistry.PROPOSE_UPDATE_BILL,
            """{"bill_id":999,"amount":80}""",
        )

        assertTrue(outcome is ToolOutcome.Error)
        assertTrue(outcome.content.contains("不存在"))
    }

    @Test
    fun `propose_update_bill 没给任何字段时报错`() = runTest {
        val id = repo.add(bill(amount = 50.0))

        val outcome = executor.execute(ToolRegistry.PROPOSE_UPDATE_BILL, """{"bill_id":$id}""")

        assertTrue(outcome is ToolOutcome.Error)
        assertTrue(outcome.content.contains("没有提供任何要修改的字段"))
    }

    @Test
    fun `propose_delete_bill 出红色卡片且不删除`() = runTest {
        val id = repo.add(bill(amount = 66.0, category = "交通"))

        val outcome = executor.execute(ToolRegistry.PROPOSE_DELETE_BILL, """{"bill_id":$id}""")

        assertTrue(outcome is ToolOutcome.Write)
        val action = (outcome as ToolOutcome.Write).action
        assertEquals(PendingAction.TYPE_DELETE, action.type)
        assertEquals(id, action.billId)
        assertEquals(66.0, action.amount!!, 0.0001)
        // 工具本身绝不删除。
        assertEquals(66.0, repo.billById(id)!!.amount, 0.0001)
    }

    @Test
    fun `propose_delete_bill 拒绝不存在的账单`() = runTest {
        val outcome = executor.execute(ToolRegistry.PROPOSE_DELETE_BILL, """{"bill_id":404}""")

        assertTrue(outcome is ToolOutcome.Error)
        assertTrue(outcome.content.contains("不存在"))
    }

    // ---- 设置 ----

    @Test
    fun `get_settings 返回当前值与可修改清单`() = runTest {
        val outcome = executor.execute(ToolRegistry.GET_SETTINGS, "{}")

        assertTrue(outcome is ToolOutcome.Read)
        val content = outcome.content
        assertTrue(content.contains("\"ai_enabled\""))
        assertTrue(content.contains("\"display\":\"开启\""))
        assertTrue(content.contains("\"editable_keys\""))
        assertTrue(content.contains("propose_setting"))
        // 只读项也要能回答「我现在配的什么」。
        assertTrue(content.contains("\"ai_has_api_key\""))
        assertTrue(content.contains("\"not_editable\""))
    }

    @Test
    fun `propose_setting 只出卡片不写设置`() = runTest {
        val outcome = executor.execute(
            ToolRegistry.PROPOSE_SETTING,
            """{"key":"ai_missed_reminder","value":"false","reason":"不想被提醒"}""",
        )

        assertTrue(outcome is ToolOutcome.Write)
        val action = (outcome as ToolOutcome.Write).action
        assertEquals(PendingAction.TYPE_SETTING, action.type)
        assertEquals(SettingsGuide.AI_MISSED_REMINDER, action.settingKey)
        assertEquals("false", action.settingValue)
        assertEquals("不想被提醒", action.note)
        // 工具本身绝不写设置，等用户确认。
        assertEquals(0, settingsGateway.applyCount)
        assertEquals("true", settingsGateway.values[SettingsGuide.AI_MISSED_REMINDER])
    }

    @Test
    fun `propose_setting 目标值与当前一致时不生成卡片`() = runTest {
        val outcome = executor.execute(
            ToolRegistry.PROPOSE_SETTING,
            """{"key":"ai_enabled","value":"开启"}""",
        )

        assertTrue(outcome is ToolOutcome.Read)
        assertTrue(outcome.content.contains("无需修改"))
        assertEquals(0, settingsGateway.applyCount)
    }

    @Test
    fun `propose_setting 规范化提醒时间`() = runTest {
        val outcome = executor.execute(
            ToolRegistry.PROPOSE_SETTING,
            """{"key":"auto_record_remind_time","value":"9:5"}""",
        )

        assertTrue(outcome is ToolOutcome.Write)
        assertEquals(
            "09:05",
            (outcome as ToolOutcome.Write).action.settingValue,
        )
    }

    @Test
    fun `propose_setting 拒绝未知键与非法值`() = runTest {
        val unknown = executor.execute(
            ToolRegistry.PROPOSE_SETTING,
            """{"key":"api_key","value":"sk-test"}""",
        )
        assertTrue(unknown is ToolOutcome.Error)
        assertTrue(unknown.content.contains("不支持修改设置项"))

        val badTime = executor.execute(
            ToolRegistry.PROPOSE_SETTING,
            """{"key":"auto_record_remind_time","value":"25:00"}""",
        )
        assertTrue(badTime is ToolOutcome.Error)
        assertTrue(badTime.content.contains("HH:mm"))

        val badBool = executor.execute(
            ToolRegistry.PROPOSE_SETTING,
            """{"key":"watch_wechat","value":"也许"}""",
        )
        assertTrue(badBool is ToolOutcome.Error)
    }

    // ---- 记忆 ----

    @Test
    fun `write_memory 直接写入并返回字节数`() = runTest {
        val outcome = executor.execute(
            ToolRegistry.WRITE_MEMORY,
            """{"content":"房租每月 1 号 3000"}""",
        )

        assertTrue(outcome is ToolOutcome.Read)
        assertEquals("房租每月 1 号 3000", memory.content)
        assertTrue(outcome.content.contains("\"status\":\"saved\""))
    }

    @Test
    fun `write_memory 拒绝空内容`() = runTest {
        val outcome = executor.execute(ToolRegistry.WRITE_MEMORY, """{"content":"   "}""")

        assertTrue(outcome is ToolOutcome.Error)
        assertEquals("", memory.content)
    }

    private fun todayRange() = com.uconomy.data.model.dayOf(now, zone)
}
