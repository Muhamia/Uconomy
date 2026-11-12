package com.uconomy.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import com.uconomy.data.local.dao.BillDao
import com.uconomy.data.local.dao.CategoryDao
import com.uconomy.data.local.entity.BillEntity
import com.uconomy.data.local.entity.CategoryEntity

/**
 * 本地数据库。
 *
 * 版本策略：`version = 1`，schema JSON 会导出到 `app/schemas/`（见 `build.gradle.kts` 的
 * `room.schemaLocation`），它是数据库的“契约快照”，升级时应连同迁移脚本一起提交。
 * 一旦需要升级，请编写 [androidx.room.migration.Migration]，**不要**用
 * `fallbackToDestructiveMigration()` 丢用户数据。
 */
@Database(
    entities = [BillEntity::class, CategoryEntity::class],
    version = 1,
    exportSchema = true,
)
abstract class UconomyDatabase : RoomDatabase() {

    abstract fun billDao(): BillDao

    abstract fun categoryDao(): CategoryDao

    companion object {

        const val DATABASE_NAME = "uconomy.db"

        /**
         * 构建数据库，并挂上「首次创建时写入预设分类」的回调。
         *
         * 用 [Context.getApplicationContext]，避免持有 Activity 造成泄漏。
         */
        fun build(context: Context): UconomyDatabase =
            Room.databaseBuilder(context.applicationContext, UconomyDatabase::class.java, DATABASE_NAME)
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
        seed(db, isIncome = false, names = PresetCategories.expense)
        seed(db, isIncome = true, names = PresetCategories.income)
    }

    private fun seed(db: SupportSQLiteDatabase, isIncome: Boolean, names: List<String>) {
        val sql = "INSERT INTO categories (name, isIncome, isPreset, sortOrder) VALUES (?, ?, 1, ?)"
        names.forEachIndexed { index, name ->
            db.execSQL(sql, arrayOf<Any>(name, if (isIncome) 1 else 0, index))
        }
    }
}
