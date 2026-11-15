package com.uconomy.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.uconomy.data.local.dao.AiChatDao
import com.uconomy.data.local.dao.BillDao
import com.uconomy.data.local.dao.CategoryDao
import com.uconomy.data.local.dao.NotificationEventDao
import com.uconomy.data.local.entity.AiMessageEntity
import com.uconomy.data.local.entity.AiSessionEntity
import com.uconomy.data.local.entity.BillEntity
import com.uconomy.data.local.entity.CategoryEntity
import com.uconomy.data.local.entity.NotificationEventEntity

/**
 * 本地数据库。
 *
 * 版本策略：`version = 4`，schema JSON 会导出到 `app/schemas/`（见 `build.gradle.kts` 的
 * `room.schemaLocation`），它是数据库的“契约快照”，升级时应连同迁移脚本一起提交。
 * 一旦需要升级，请编写 [androidx.room.migration.Migration]，**不要**用
 * `fallbackToDestructiveMigration()` 丢用户数据。
 */
@Database(
    entities = [
        BillEntity::class,
        CategoryEntity::class,
        NotificationEventEntity::class,
        AiSessionEntity::class,
        AiMessageEntity::class,
    ],
    version = 4,
    exportSchema = true,
)
abstract class UconomyDatabase : RoomDatabase() {

    abstract fun billDao(): BillDao

    abstract fun categoryDao(): CategoryDao

    abstract fun notificationEventDao(): NotificationEventDao

    abstract fun aiChatDao(): AiChatDao

    companion object {

        const val DATABASE_NAME = "uconomy.db"

        /**
         * 1 → 2：只做数据迁移——把两个预设「其他」替换为「快递」（支出）与「兼职」（收入）。
         *
         * 该版本**不改变表结构**，所以 `1.json` 与 `2.json` 的建表语句完全一致；
         * 分类图标 `emoji` 是 v3 才引入的列，见 [MIGRATION_2_3]。
         *
         * 账单里保存的是分类名，因此改名必须同步更新账单，避免出现指向不存在分类的记录。
         * 若用户恰好自建了同名分类，则用 `UPDATE OR IGNORE` + 删除旧预设行做合并，避免唯一索引冲突。
         */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                renamePreset(db, isIncome = false, oldName = "其他", newName = "快递")
                renamePreset(db, isIncome = true, oldName = "其他", newName = "兼职")
            }
        }

        private fun renamePreset(
            db: SupportSQLiteDatabase,
            isIncome: Boolean,
            oldName: String,
            newName: String,
        ) {
            val income = if (isIncome) 1 else 0
            db.execSQL(
                "UPDATE bills SET category = ? WHERE category = ? AND isIncome = ?",
                arrayOf<Any>(newName, oldName, income),
            )
            db.execSQL(
                "UPDATE OR IGNORE categories SET name = ? " +
                    "WHERE name = ? AND isIncome = ? AND isPreset = 1",
                arrayOf<Any>(newName, oldName, income),
            )
            // 若存在同名自定义分类，上面的 UPDATE 会被忽略，这里删掉遗留的旧预设行完成合并。
            db.execSQL(
                "DELETE FROM categories WHERE name = ? AND isIncome = ? AND isPreset = 1 " +
                    "AND EXISTS (SELECT 1 FROM categories WHERE name = ? AND isIncome = ?)",
                arrayOf<Any>(oldName, income, newName, income),
            )
        }

        /**
         * 幂等地补一列。
         *
         * 迁移脚本可能被重复执行到同一结构上（旧库被手工修过、或 2→3 需要兜底），
         * 直接 `ALTER TABLE ... ADD COLUMN` 会报 `duplicate column name`，所以先问 PRAGMA。
         */
        private fun ensureColumn(db: SupportSQLiteDatabase, table: String, column: String, ddl: String) {
            if (column in columnsOf(db, table)) return
            db.execSQL("ALTER TABLE `$table` ADD COLUMN $ddl")
        }

        private fun columnsOf(db: SupportSQLiteDatabase, table: String): Set<String> =
            db.query("PRAGMA table_info(`$table`)").use { cursor ->
                val nameIndex = cursor.getColumnIndexOrThrow("name")
                buildSet {
                    while (cursor.moveToNext()) add(cursor.getString(nameIndex))
                }
            }

        /**
         * 给升级上来的预设分类补图标（已设置过的不动）。
         *
         * 图标在这里**内联固化**，而不是读 [PresetCategories]：迁移一旦发布就不该随业务常量漂移，
         * 否则同一台设备在不同 App 版本上升级会得到不同结果。
         */
        private fun backfillPresetEmoji(db: SupportSQLiteDatabase) {
            val sql = "UPDATE categories SET emoji = ? " +
                "WHERE name = ? AND isIncome = ? AND isPreset = 1 AND emoji = ''"
            PRESET_EMOJI_AT_V3.forEach { (name, isIncome, emoji) ->
                db.execSQL(sql, arrayOf<Any>(emoji, name, if (isIncome) 1 else 0))
            }
        }

        /** v3 引入 `emoji` 时 16 个预设分类的图标快照，只用于迁移回填。 */
        private val PRESET_EMOJI_AT_V3: List<Triple<String, Boolean, String>> = listOf(
            Triple("餐饮", false, "\uD83C\uDF5C"),
            Triple("日用", false, "\uD83E\uDDF4"),
            Triple("交通", false, "\uD83D\uDE8C"),
            Triple("购物", false, "\uD83D\uDECD\uFE0F"),
            Triple("居住", false, "\uD83C\uDFE0"),
            Triple("娱乐", false, "\uD83C\uDFAE"),
            Triple("医疗", false, "\uD83D\uDC8A"),
            Triple("教育", false, "\uD83D\uDCDA"),
            Triple("人情", false, "\uD83C\uDF80"),
            Triple("快递", false, "\uD83D\uDCE6"),
            Triple("工资", true, "\uD83D\uDCBC"),
            Triple("奖金", true, "\uD83C\uDF81"),
            Triple("红包", true, "\uD83E\uDDE7"),
            Triple("分红", true, "\uD83D\uDCC8"),
            Triple("股票", true, "\uD83D\uDCCA"),
            Triple("兼职", true, "\uD83D\uDCAA"),
        )

        /**
         * 2 → 3：新增通知来源列与通知事件表。
         *
         * `appSource` 可空：历史账单与手动录入都没有来源，用 NULL 表示「不适用」，
         * 不需要回填默认值。事件表是新增表，旧数据不受影响。
         */
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // 兜底：个别 v2 库可能是从 v1 升级中断留下的，结构里没有 emoji，先补齐再继续。
                ensureColumn(db, table = "categories", column = "emoji", ddl = "`emoji` TEXT NOT NULL DEFAULT ''")
                backfillPresetEmoji(db)
                ensureColumn(db, table = "bills", column = "appSource", ddl = "`appSource` TEXT")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `notification_events` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `notificationKey` TEXT NOT NULL,
                        `appSource` TEXT NOT NULL,
                        `packageName` TEXT NOT NULL,
                        `title` TEXT NOT NULL,
                        `text` TEXT NOT NULL,
                        `postedTime` INTEGER NOT NULL,
                        `outcome` TEXT NOT NULL,
                        `billId` INTEGER,
                        `createdAt` INTEGER NOT NULL
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_notification_events_notificationKey` " +
                        "ON `notification_events` (`notificationKey`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_notification_events_outcome_postedTime` " +
                        "ON `notification_events` (`outcome`, `postedTime`)",
                )
            }
        }

        /**
         * 3 → 4：新增 AI 会话与消息两张表。
         *
         * 纯新增，不改动 `bills` / `categories` / `notification_events`，旧数据零影响。
         * SQL 里**不写 DEFAULT**：实体上没有 `@ColumnInfo(defaultValue = …)`，
         * 写了会让 Room 的 schema 校验判定为不一致，迁移完成时直接抛
         * “Migration didn't properly handle”。
         */
        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `ai_sessions` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `title` TEXT NOT NULL,
                        `summary` TEXT NOT NULL,
                        `summaryUpToMessageId` INTEGER NOT NULL,
                        `createdAt` INTEGER NOT NULL,
                        `lastMessageAt` INTEGER NOT NULL
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_ai_sessions_lastMessageAt` " +
                        "ON `ai_sessions` (`lastMessageAt`)",
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `ai_messages` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `sessionId` INTEGER NOT NULL,
                        `role` TEXT NOT NULL,
                        `content` TEXT NOT NULL,
                        `toolCallsJson` TEXT,
                        `toolCallId` TEXT,
                        `actionsJson` TEXT,
                        `archived` INTEGER NOT NULL,
                        `createdAt` INTEGER NOT NULL
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_ai_messages_sessionId_createdAt` " +
                        "ON `ai_messages` (`sessionId`, `createdAt`)",
                )
            }
        }

        /**
         * 构建数据库，并挂上「首次创建时写入预设分类」的回调。
         *
         * 用 [Context.getApplicationContext]，避免持有 Activity 造成泄漏。
         */
        fun build(context: Context): UconomyDatabase =
            Room.databaseBuilder(context.applicationContext, UconomyDatabase::class.java, DATABASE_NAME)
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4)
                .addCallback(PresetCategorySeeder)
                .build()

        /** 仅测试用：内存库，进程退出即消失。 */
        internal fun buildInMemory(context: Context): UconomyDatabase =
            Room.inMemoryDatabaseBuilder(context.applicationContext, UconomyDatabase::class.java)
                .addCallback(PresetCategorySeeder)
                .allowMainThreadQueries()
                .build()
    }
}

/**
 * 预设分类播种。
 *
 * 在 `onCreate` 里用 `execSQL` 直接写入，而不是调用 DAO：
 * `onCreate` 回调发生在 Room 完成建表的事务中，此时 DAO 还不可用，
 * 但同一事务内的 SQL 可以正常工作。数据与建表同成同败，不会出现“有表无分类”的中间态。
 */
private object PresetCategorySeeder : RoomDatabase.Callback() {

    override fun onCreate(db: SupportSQLiteDatabase) {
        super.onCreate(db)
        seed(db, isIncome = false, categories = PresetCategories.expense)
        seed(db, isIncome = true, categories = PresetCategories.income)
    }

    private fun seed(db: SupportSQLiteDatabase, isIncome: Boolean, categories: List<Pair<String, String>>) {
        val sql = "INSERT INTO categories (name, isIncome, isPreset, sortOrder, emoji) VALUES (?, ?, 1, ?, ?)"
        categories.forEachIndexed { index, (name, emoji) ->
            db.execSQL(sql, arrayOf<Any>(name, if (isIncome) 1 else 0, index, emoji))
        }
    }
}
