package com.uconomy.data.repository

import com.uconomy.data.model.Bill
import com.uconomy.data.model.Category
import com.uconomy.data.model.UconomyException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 分类管理测试（设计书 3.1.1 / 3.6）。
 */
class LedgerRepositoryCategoryTest : RepositoryTestBase() {

    @Test
    fun `首次启动写入预设分类`() = runTest {
        val expense = repo.categories(isIncome = false).first()
        assertEquals(
            listOf("餐饮", "日用", "交通", "购物", "居住", "娱乐", "医疗", "教育", "人情", "快递"),
            expense.map { it.name },
        )
        assertTrue(expense.all { it.isPreset })
        assertEquals((0..9).toList(), expense.map { it.sortOrder })
        assertEquals(
            listOf("🍜", "🧴", "🚌", "🛍️", "🏠", "🎮", "💊", "📚", "🎀", "📦"),
            expense.map { it.emoji },
        )

        val income = repo.categories(isIncome = true).first()
        assertEquals(
            listOf("工资", "奖金", "红包", "分红", "股票", "兼职"),
            income.map { it.name },
        )
        assertTrue(income.all { it.isPreset })
        assertEquals(listOf("💼", "🎁", "🧧", "📈", "📊", "💪"), income.map { it.emoji })
    }

    @Test
    fun `addCategory 去首尾空格并追加到末尾`() = runTest {
        val id = repo.addCategory("  宠物  ", isIncome = false, emoji = "🐱")

        val categories = repo.categories(isIncome = false).first()
        val added = categories.first { it.id == id }
        assertEquals("宠物", added.name)
        assertFalse(added.isPreset)
        assertEquals(10, added.sortOrder)
        assertEquals("🐱", added.emoji)
        assertEquals("宠物", categories.last().name)
    }

    @Test
    fun `addCategory 的 emoji 去首尾空格后保存`() = runTest {
        val id = repo.addCategory("宠物", isIncome = false, emoji = "  🐶  ")

        val added = repo.categories(isIncome = false).first().first { it.id == id }
        assertEquals("🐶", added.emoji)
    }

    @Test
    fun `addCategory 的 emoji 必须是单个 emoji`() = runTest {
        // 空白
        assertThrowsSuspend(UconomyException.InvalidArgument::class) {
            repo.addCategory("宠物", isIncome = false, emoji = "   ")
        }
        // 多个 emoji
        assertThrowsSuspend(UconomyException.InvalidArgument::class) {
            repo.addCategory("宠物", isIncome = false, emoji = "🐱🐶🐰")
        }
        // emoji 夹着文字
        assertThrowsSuspend(UconomyException.InvalidArgument::class) {
            repo.addCategory("宠物", isIncome = false, emoji = "🐱宠物")
        }
        // 单个但不是 emoji
        assertThrowsSuspend(UconomyException.InvalidArgument::class) {
            repo.addCategory("宠物", isIncome = false, emoji = "A")
        }

        // 🛍️ 是「基础 emoji + 变体选择符」，仍是 1 个用户感知字符，应当合法
        val id = repo.addCategory("购物袋", isIncome = false, emoji = "🛍️")
        assertTrue(id > 0)
    }

    @Test
    fun `addCategory 支持多码点 emoji 序列`() = runTest {
        // 用户感知的「一个 emoji」可能是 2–7 个码点，按码点计长度会把它们全误杀
        val family = repo.addCategory("家庭", isIncome = false, emoji = "👨‍👩‍👧")
        val flag = repo.addCategory("出国", isIncome = false, emoji = "🇨🇳")
        val keycap = repo.addCategory("第一", isIncome = false, emoji = "1️⃣")
        val skin = repo.addCategory("健身", isIncome = false, emoji = "👍🏽")

        val emojis = repo.categories(isIncome = false).first().associate { it.id to it.emoji }
        assertEquals("👨‍👩‍👧", emojis[family])
        assertEquals("🇨🇳", emojis[flag])
        assertEquals("1️⃣", emojis[keycap])
        assertEquals("👍🏽", emojis[skin])
    }

    @Test
    fun `updateCategoryEmoji 拒绝非 emoji 的图标`() = runTest {
        val id = repo.addCategory("宠物", isIncome = false, emoji = "🐱")

        assertThrowsSuspend(UconomyException.InvalidArgument::class) {
            repo.updateCategoryEmoji(id, "宠物")
        }
        // 校验失败不能落库：图标仍是原值
        val unchanged = repo.categories(isIncome = false).first().first { it.id == id }
        assertEquals("🐱", unchanged.emoji)
    }

    @Test
    fun `updateCategoryEmoji 只修改自定义分类的图标`() = runTest {
        val id = repo.addCategory("宠物", isIncome = false, emoji = "🐱")

        repo.updateCategoryEmoji(id, "🐶")

        val updated = repo.categories(isIncome = false).first().first { it.id == id }
        assertEquals("🐶", updated.emoji)
        assertEquals("宠物", updated.name)
    }

    @Test
    fun `updateCategoryEmoji 可以修改预设分类的图标`() = runTest {
        val preset = repo.categories(isIncome = false).first().first { it.name == "餐饮" }

        repo.updateCategoryEmoji(preset.id, "🍔")

        val updated = repo.categories(isIncome = false).first().first { it.id == preset.id }
        assertEquals("🍔", updated.emoji)
        assertEquals("餐饮", updated.name)
        // 预设标记本身不变：它只表示「由初始化写入」，不是只读标记。
        assertTrue(updated.isPreset)
    }

    @Test
    fun `updateCategoryEmoji 的 id 不存在时抛 NotFound`() = runTest {
        assertThrowsSuspend(UconomyException.NotFound::class) {
            repo.updateCategoryEmoji(999L, "🐶")
        }
    }

    @Test
    fun `同一方向内分类名唯一 不同方向允许同名`() = runTest {
        repo.addCategory("宠物", isIncome = false, emoji = "🐱")

        assertThrowsSuspend(UconomyException.InvalidArgument::class) {
            repo.addCategory("宠物", isIncome = false, emoji = "🐱")
        }

        // 收入方向允许与支出同名
        val incomeId = repo.addCategory("宠物", isIncome = true, emoji = "🐱")
        assertTrue(incomeId > 0)
    }

    @Test
    fun `分类名不能是保留名未归类`() = runTest {
        assertThrowsSuspend(UconomyException.InvalidArgument::class) {
            repo.addCategory(Category.RESERVED_NAME, isIncome = false, emoji = "🐱")
        }
        assertThrowsSuspend(UconomyException.InvalidArgument::class) {
            repo.addCategory("  未归类  ", isIncome = true, emoji = "🐱")
        }
    }

    @Test
    fun `分类名去空格后必须为 1 到 10 字`() = runTest {
        assertThrowsSuspend(UconomyException.InvalidArgument::class) {
            repo.addCategory("   ", isIncome = false, emoji = "🐱")
        }
        assertThrowsSuspend(UconomyException.InvalidArgument::class) {
            repo.addCategory("一二三四五六七八九十一", isIncome = false, emoji = "🐱")
        }

        val id = repo.addCategory("一二三四五六七八九十", isIncome = false, emoji = "🐱")
        assertTrue(id > 0)
    }

    @Test
    fun `renameCategory 同步更新同方向的账单`() = runTest {
        val categoryId = repo.addCategory("宠物", isIncome = false, emoji = "🐱")
        val billId = repo.add(bill(amount = 100.0, category = "宠物"))

        repo.renameCategory(categoryId, "猫粮")

        assertEquals("猫粮", repo.billById(billId)!!.category)
        assertTrue(repo.categories(isIncome = false).first().any { it.name == "猫粮" })
    }

    @Test
    fun `renameCategory 不影响另一方向的同名分类及其账单`() = runTest {
        val expenseCategoryId = repo.addCategory("宠物", isIncome = false, emoji = "🐱")
        repo.addCategory("宠物", isIncome = true, emoji = "🐱")
        val expenseBill = repo.add(bill(amount = 20.0, category = "宠物", isIncome = false))
        val incomeBill = repo.add(bill(amount = 50.0, category = "宠物", isIncome = true))

        repo.renameCategory(expenseCategoryId, "猫粮")

        assertEquals("猫粮", repo.billById(expenseBill)!!.category)
        assertEquals("宠物", repo.billById(incomeBill)!!.category)
    }

    @Test
    fun `预设分类可以改名并同步账单`() = runTest {
        val preset = repo.categories(isIncome = false).first().first { it.name == "餐饮" }
        val billId = repo.add(bill(amount = 30.0, category = "餐饮"))

        repo.renameCategory(preset.id, "吃饭")

        val updated = repo.categories(isIncome = false).first().first { it.id == preset.id }
        assertEquals("吃饭", updated.name)
        assertTrue(updated.isPreset)
        assertEquals("吃饭", repo.billById(billId)!!.category)
    }

    @Test
    fun `renameCategory 的重名校验与新增一致`() = runTest {
        val id = repo.addCategory("宠物", isIncome = false, emoji = "🐱")

        assertThrowsSuspend(UconomyException.InvalidArgument::class) {
            repo.renameCategory(id, "餐饮")
        }
        assertThrowsSuspend(UconomyException.InvalidArgument::class) {
            repo.renameCategory(id, Category.RESERVED_NAME)
        }
        assertThrowsSuspend(UconomyException.InvalidArgument::class) {
            repo.renameCategory(id, "  ")
        }
    }

    @Test
    fun `renameCategory 改成相同名称是幂等的`() = runTest {
        val id = repo.addCategory("宠物", isIncome = false, emoji = "🐱")
        val billId = repo.add(bill(amount = 9.0, category = "宠物"))

        repo.renameCategory(id, "宠物")

        assertEquals("宠物", repo.billById(billId)!!.category)
    }

    @Test
    fun `renameCategory 的 id 不存在时抛 NotFound`() = runTest {
        assertThrowsSuspend(UconomyException.NotFound::class) {
            repo.renameCategory(999L, "新名字")
        }
    }

    @Test
    fun `deleteCategory 返回受影响账单数并让账单退回待归类`() = runTest {
        val id = repo.addCategory("宠物", isIncome = false, emoji = "🐱")
        val first = repo.add(bill(amount = 10.0, category = "宠物"))
        val second = repo.add(bill(amount = 20.0, category = "宠物"))
        repo.add(bill(amount = 30.0, category = "餐饮"))

        val affected = repo.deleteCategory(id)

        assertEquals(2, affected)
        val pending = repo.pendingBills().first()
        assertEquals(setOf(first, second), pending.map { it.id }.toSet())
        assertTrue(pending.all { it.category == "" && it.status == Bill.STATUS_PENDING })
        assertFalse(repo.categories(isIncome = false).first().any { it.name == "宠物" })
    }

    @Test
    fun `预设分类可以删除 账单退回待归类`() = runTest {
        val preset = repo.categories(isIncome = false).first().first { it.name == "快递" }
        val billId = repo.add(bill(amount = 12.0, category = "快递"))

        val affected = repo.deleteCategory(preset.id)

        assertEquals(1, affected)
        assertFalse(repo.categories(isIncome = false).first().any { it.id == preset.id })
        val bill = repo.billById(billId)!!
        assertEquals(Bill.STATUS_PENDING, bill.status)
        assertEquals("", bill.category)
    }

    @Test
    fun `分类名长度按码点计算 emoji 只占一个字`() = runTest {
        // 10 个 🍜 在 UTF-16 里是 20 个单元，按码点算才是 10 字——输入框和校验必须用同一口径，
        // 否则会出现「输入 6 个字就被拦住」或把代理对切半导致显示成别的字符。
        val id = repo.addCategory("🍜".repeat(Category.NAME_MAX_LENGTH), isIncome = false, emoji = "🍜")
        assertTrue(id > 0)

        assertThrowsSuspend(UconomyException.InvalidArgument::class) {
            repo.addCategory("🍜".repeat(Category.NAME_MAX_LENGTH + 1), isIncome = false, emoji = "🍜")
        }
    }

    @Test
    fun `categories 的 Flow 在新增分类后自动推送`() = runTest {
        val before = repo.categories(isIncome = false).first().size

        repo.addCategory("宠物", isIncome = false, emoji = "🐱")

        val after = repo.categories(isIncome = false).first()
        assertEquals(before + 1, after.size)
        assertEquals("宠物", after.last().name)
    }
}
