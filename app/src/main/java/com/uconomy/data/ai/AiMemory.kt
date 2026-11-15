package com.uconomy.data.ai

import android.content.Context
import java.io.File

/**
 * AI 的长期记忆。
 *
 * 只存「代码算不出来的东西」：预算目标、房租、偏好、家庭情况。
 * 消费习惯一律由 [HabitAnalyzer] 从账单实时计算，不写进记忆——否则两份数据会互相矛盾。
 */
interface AiMemory {

    fun read(): String

    /** 整文件覆盖。失败时返回可读原因（超长、IO 错误），不抛异常。 */
    fun write(content: String): Result<Unit>

    fun clear()
}

/**
 * 用应用私有目录下的单个 markdown 文件保存记忆。
 *
 * 选择文件而不是数据库：用户可以在设置页直接查看和编辑，
 * 将来也方便导出给别的工具；内容很小时文件读写足够快。
 */
class MemoryStore(context: Context) : AiMemory {

    private val directory = File(context.applicationContext.filesDir, DIRECTORY_NAME)
    private val file = File(directory, FILE_NAME)

    /** 每次覆盖前留一份备份，供「撤销刚才那次记忆写入」使用。 */
    private val backup = File(directory, "$FILE_NAME.bak")

    override fun read(): String =
        runCatching { if (file.exists()) file.readText() else "" }.getOrDefault("")

    override fun write(content: String): Result<Unit> {
        val trimmed = content.trim()
        if (trimmed.isEmpty()) {
            return Result.failure(IllegalArgumentException("记忆内容不能为空"))
        }
        val bytes = trimmed.toByteArray(Charsets.UTF_8).size
        if (bytes > MAX_BYTES) {
            return Result.failure(
                IllegalArgumentException(
                    "记忆文件最多 $MAX_BYTES 字节，当前 $bytes 字节。请精简后重写（合并重复条目）。",
                ),
            )
        }
        return runCatching {
            if (!directory.exists()) directory.mkdirs()
            if (file.exists()) file.copyTo(backup, overwrite = true)
            file.writeText(trimmed)
        }
    }

    /** 是否有可撤销的上一次写入。 */
    fun hasBackup(): Boolean = backup.exists()

    /** 恢复到上次写入之前的内容；没有备份时返回 false。 */
    fun undo(): Boolean {
        if (!backup.exists()) return false
        return runCatching {
            backup.copyTo(file, overwrite = true)
            backup.delete()
        }.isSuccess
    }

    override fun clear() {
        file.delete()
        backup.delete()
    }

    companion object {
        const val DIRECTORY_NAME = "ai_memory"
        const val FILE_NAME = "profile.md"
        const val MAX_BYTES = 4 * 1024
    }
}
