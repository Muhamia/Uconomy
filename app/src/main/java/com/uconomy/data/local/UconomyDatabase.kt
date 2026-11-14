package com.uconomy.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.uconomy.data.local.dao.BillDao
import com.uconomy.data.local.dao.CategoryDao
import com.uconomy.data.local.dao.NotificationEventDao
import com.uconomy.data.local.entity.BillEntity
import com.uconomy.data.local.entity.CategoryEntity
import com.uconomy.data.local.entity.NotificationEventEntity

/**
 * 本地数据库。
 *
 * 版本策略：`version = 3`，schema JSON 会导出到 `app/schemas/`（见 `build.gradle.kts` 的
 * `room.schemaLocation`），它是数据库的“契约快照”，升级时应连同迁移脚本一起提交。
 * 一旦需要升级，请编写 [androidx.room.migration.Migration]，**不要**用
 * `fallbackToDestructiveMigration()` 丢用户数据。
 */
@Database(
    entities = [BillEntity::class, CategoryEntity::class, NotificationEventEntity::class],
    version = 3,
    exportSchema = true,
)
abstract class UconomyDatabase : RoomDatabase() {

    abstract fun billDao(): BillDao

    abstract fun categoryDao(): CategoryDao

    abstract fun notificationEventDao(): NotificationEventDao

    companion object {

        const val DATABASE_NAME = "uconomy.db"

        /**
         * 1 → 2：把两个预设「其他」替换为「快递」（支出）与「兼职」（收入）。
         *
         * 只改预设行；账单里保存的是分类名，因此同步更新账单，避免出现指向不存在分类的记录。
         * 若用户恰好已自建同名分类，则用 `UPDATE OR IGNORE` + 删除旧预设行做合并，避免唯一索引冲突。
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
         * 2 → 3：新增通知来源列与通知事件表。
         *
         * `appSource` 可空：历史账单与手动录入都没有来源，用 NULL 表示「不适用」，
         * 不需要回填默认值。事件表是新增表，旧数据不受影响。
         */
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `bills` ADD COLUMN `appSource` TEXT")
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
         * 构建数据库，并挂上「首次创建时写入预设分类」的回调。
         *
         * 用 [Context.getApplicationContext]，避免持有 Activity 造成泄漏。
         */
        fun build(context: Context): UconomyDatabase =
            Room.databaseBuilder(context.applicationContext, UconomyDatabase::class.java, DATABASE_NAME)
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3)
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
