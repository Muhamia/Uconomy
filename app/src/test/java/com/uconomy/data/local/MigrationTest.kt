package com.uconomy.data.local

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * 数据库迁移回归测试。
 *
 * 做法：先用**真实历史结构**（取自 v1 schema 快照）建一个文件库并把 `user_version` 写成分支起点，
 * 再让 Room 用正式配置打开它——Room 在执行完 Migration 后会调用 `onValidateSchema`，
 * 结构对不上就抛 `IllegalStateException: Migration didn't properly handle`。
 * 所以这里断言的就是「真机升级时会不会崩」。
 *
 * 不用 `MigrationTestHelper`：它按 `schemas` 目录里的 JSON 建库，
 * 一旦历史 JSON 被改写，测试就会照着改后的答案判卷，发现不了结构缺失。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MigrationTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private var database: UconomyDatabase? = null

    @After
    fun tearDown() {
        database?.close()
        database = null
    }

    @Test
    fun `v1 升级到 v4 结构必须与当前 Entity 一致`() {
        openAt(version = 1) { it.execV1Schema() }

        // 关键断言：Room 会在 onUpgrade 末尾校验 schema，缺列会直接抛异常。
        val columns = columns("categories")
        assertTrue("categories 应包含 emoji，实际 $columns", "emoji" in columns)
        assertTrue("bills 应包含 appSource，实际 ${columns("bills")}", "appSource" in columns("bills"))
        assertEquals(
            listOf(
                "id", "notificationKey", "appSource", "packageName", "title",
                "text", "postedTime", "outcome", "billId", "createdAt",
            ),
            columns("notification_events"),
        )
        assertEquals(AI_MESSAGE_COLUMNS, columns("ai_messages"))
        assertEquals(AI_SESSION_COLUMNS, columns("ai_sessions"))
    }

    @Test
    fun `v1 的预设其他会被改名成快递与兼职并同步账单`() {
        openAt(version = 1) { it.execV1Schema() }

        assertEquals(listOf("餐饮", "快递"), presetNamesOf(isIncome = false))
        assertEquals(listOf("工资", "兼职"), presetNamesOf(isIncome = true))

        val billCategories = rawQuery("SELECT category FROM bills ORDER BY id") { it.getString(0) }
        assertEquals(listOf("快递", "兼职"), billCategories)
    }

    @Test
    fun `v1 升级后预设分类都带图标`() {
        openAt(version = 1) { it.execV1Schema() }

        val missingEmoji = rawQuery(
            "SELECT name FROM categories WHERE isPreset = 1 AND emoji = ''",
        ) { it.getString(0) }
        assertTrue("预设分类缺少图标：$missingEmoji", missingEmoji.isEmpty())
    }

    @Test
    fun `v2 升级到 v4 结构必须与当前 Entity 一致`() {
        // v2 只是数据迁移，结构仍是 v1 的 5 列 categories。
        openAt(version = 2) { it.execV1Schema() }

        assertTrue("emoji" in columns("categories"))
        assertTrue("appSource" in columns("bills"))
        assertEquals(AI_SESSION_COLUMNS, columns("ai_sessions"))
    }

    @Test
    fun `v3 升级到 v4 只新增 AI 表且旧账单不受影响`() {
        openAt(version = 3) { it.execV3Schema() }

        assertEquals(AI_MESSAGE_COLUMNS, columns("ai_messages"))
        assertEquals(AI_SESSION_COLUMNS, columns("ai_sessions"))
        // 迁移只建表，不许碰账单与分类。
        assertEquals(
            listOf("10.0", "20.0"),
            rawQuery("SELECT amount FROM bills ORDER BY id") { it.getString(0) },
        )
        assertEquals(5, rawQuery("SELECT name FROM categories") { it.getString(0) }.size)
    }

    @Test
    fun `全新安装写入 16 个预设分类且都带图标`() = runBlocking {
        val db = UconomyDatabase.buildInMemory(context)
        try {
            val expense = db.categoryDao().list(isIncome = false)
            val income = db.categoryDao().list(isIncome = true)

            assertEquals(10, expense.size)
            assertEquals(6, income.size)
            assertTrue((expense + income).all { it.isPreset })
            assertTrue("预设分类 emoji 不应为空", (expense + income).all { it.emoji.isNotBlank() })
            assertEquals(expense.indices.toList(), expense.map { it.sortOrder })
        } finally {
            db.close()
        }
    }

    @Test
    fun `历史 schema 快照未被改写 v1 与 v2 结构相同`() {
        val dir = File("schemas/com.uconomy.data.local.UconomyDatabase")
        if (!dir.isDirectory) return // 在别的模块上下文中跑时跳过

        val v1 = File(dir, "1.json").readText()
        val v2 = File(dir, "2.json").readText()
        val v3 = File(dir, "3.json").readText()

        // v2 只做数据迁移，结构必须与 v1 一致——否则说明有人手工改了历史快照。
        assertEquals(
            "v2 的结构应当与 v1 相同（v2 只改名不建列），若不同请检查是否手工改写过快照",
            createSqls(v1),
            createSqls(v2),
        )
        // 真实 v1 的分类表没有 emoji：这条断言防止把 emoji 塞回历史版本掩盖迁移缺失。
        assertTrue("v1 的 categories 不应包含 emoji", "`emoji`" !in v1)
        assertTrue("v3 的 categories 应包含 emoji", "`emoji`" in v3)
        // v4 只是新增 AI 两张表，历史结构与 v3 的旧表必须逐字保留。
        // 注意 `createSql` 里用的是 `${TABLE_NAME}` 占位符，表名只出现在 tableName 字段。
        val v4 = File(dir, "4.json").readText()
        assertTrue("v4 应包含 ai_sessions 表", "\"tableName\": \"ai_sessions\"" in v4)
        assertTrue("v3 不应包含 ai_sessions 表", "\"tableName\": \"ai_sessions\"" !in v3)
    }

    // —— 测试脚手架 ——

    /** v4 新增表的列顺序，必须与 Entity 声明顺序一致。 */
    private val AI_MESSAGE_COLUMNS = listOf(
        "id", "sessionId", "role", "content",
        "toolCallsJson", "toolCallId", "actionsJson", "archived", "createdAt",
    )

    private val AI_SESSION_COLUMNS = listOf(
        "id", "title", "summary", "summaryUpToMessageId", "createdAt", "lastMessageAt",
    )

    /** 真实 v3 结构 = v1 + `categories.emoji` + `bills.appSource` + `notification_events`。 */
    private fun SupportSQLiteDatabase.execV3Schema() {
        execV1Schema()
        execSQL("ALTER TABLE `categories` ADD COLUMN `emoji` TEXT NOT NULL DEFAULT ''")
        execSQL("ALTER TABLE `bills` ADD COLUMN `appSource` TEXT")
        execSQL(
            "CREATE TABLE IF NOT EXISTS `notification_events` (" +
                "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `notificationKey` TEXT NOT NULL, " +
                "`appSource` TEXT NOT NULL, `packageName` TEXT NOT NULL, `title` TEXT NOT NULL, " +
                "`text` TEXT NOT NULL, `postedTime` INTEGER NOT NULL, `outcome` TEXT NOT NULL, " +
                "`billId` INTEGER, `createdAt` INTEGER NOT NULL)",
        )
        execSQL(
            "CREATE UNIQUE INDEX IF NOT EXISTS `index_notification_events_notificationKey` " +
                "ON `notification_events` (`notificationKey`)",
        )
        execSQL(
            "CREATE INDEX IF NOT EXISTS `index_notification_events_outcome_postedTime` " +
                "ON `notification_events` (`outcome`, `postedTime`)",
        )
    }

    /** 用真实 v1 结构建库（`user_version` = [version]），再用正式配置交给 Room 打开。 */
    private fun openAt(version: Int, schema: (SupportSQLiteDatabase) -> Unit): UconomyDatabase {
        val file = context.getDatabasePath("migration_v$version.db")
        file.parentFile?.mkdirs()
        file.delete()

        val config = SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(file.absolutePath)
            .callback(
                object : SupportSQLiteOpenHelper.Callback(version) {
                    override fun onCreate(db: SupportSQLiteDatabase) = schema(db)
                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                },
            )
            .build()
        FrameworkSQLiteOpenHelperFactory().create(config).use { it.writableDatabase }

        return Room.databaseBuilder(context, UconomyDatabase::class.java, file.absolutePath)
            .addMigrations(
                UconomyDatabase.MIGRATION_1_2,
                UconomyDatabase.MIGRATION_2_3,
                UconomyDatabase.MIGRATION_3_4,
            )
            .allowMainThreadQueries()
            .build()
            .also {
                database = it
                it.openHelper.writableDatabase // 触发迁移 + 结构校验
            }
    }

    private fun SupportSQLiteDatabase.execV1Schema() {
        execSQL(
            "CREATE TABLE IF NOT EXISTS `bills` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                "`amount` REAL NOT NULL, `category` TEXT NOT NULL, `time` INTEGER NOT NULL, " +
                "`isIncome` INTEGER NOT NULL, `note` TEXT NOT NULL, `source` TEXT NOT NULL, " +
                "`status` TEXT NOT NULL, `externalKey` TEXT)",
        )
        execSQL("CREATE INDEX IF NOT EXISTS `index_bills_status_time` ON `bills` (`status`, `time`)")
        execSQL("CREATE INDEX IF NOT EXISTS `index_bills_category_isIncome` ON `bills` (`category`, `isIncome`)")
        execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_bills_externalKey` ON `bills` (`externalKey`)")
        execSQL(
            "CREATE TABLE IF NOT EXISTS `categories` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                "`name` TEXT NOT NULL, `isIncome` INTEGER NOT NULL, `isPreset` INTEGER NOT NULL, " +
                "`sortOrder` INTEGER NOT NULL)",
        )
        execSQL(
            "CREATE UNIQUE INDEX IF NOT EXISTS `index_categories_name_isIncome` " +
                "ON `categories` (`name`, `isIncome`)",
        )
        execSQL(
            "CREATE INDEX IF NOT EXISTS `index_categories_isIncome_sortOrder` " +
                "ON `categories` (`isIncome`, `sortOrder`)",
        )
        // 老数据：两个方向的预设「其他」、一条自定义分类、两条引用「其他」的账单。
        execSQL(
            "INSERT INTO categories (name, isIncome, isPreset, sortOrder) VALUES " +
                "('餐饮', 0, 1, 0), ('其他', 0, 1, 1), ('宠物', 0, 0, 2), ('工资', 1, 1, 0), ('其他', 1, 1, 1)",
        )
        execSQL(
            "INSERT INTO bills (amount, category, time, isIncome, note, source, status, externalKey) VALUES " +
                "(10.0, '其他', 1700000000000, 0, '', 'manual', 'confirmed', NULL), " +
                "(20.0, '其他', 1700000000000, 1, '', 'manual', 'confirmed', NULL)",
        )
    }

    private fun rawQuery(sql: String, read: (android.database.Cursor) -> String): List<String> =
        database!!.openHelper.writableDatabase.query(sql).use { cursor ->
            buildList { while (cursor.moveToNext()) add(read(cursor)) }
        }

    private fun presetNamesOf(isIncome: Boolean): List<String> =
        rawQuery(
            // SQLite 没有布尔字面量，必须写成 0/1。
            "SELECT name FROM categories WHERE isPreset = 1 AND isIncome = ${if (isIncome) 1 else 0} " +
                "ORDER BY sortOrder",
        ) { it.getString(0) }

    private fun columns(table: String): List<String> = rawQuery("PRAGMA table_info(`$table`)") {
        it.getString(it.getColumnIndexOrThrow("name"))
    }

    private fun createSqls(json: String): Set<String> =
        Regex("\"createSql\"\\s*:\\s*\"([^\"]+)\"").findAll(json).map { it.groupValues[1] }.toSet()
}
