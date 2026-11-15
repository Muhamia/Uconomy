package com.uconomy.data.ai

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MemoryStoreTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private lateinit var store: MemoryStore

    @Before
    fun setUp() {
        File(context.filesDir, MemoryStore.DIRECTORY_NAME).deleteRecursively()
        store = MemoryStore(context)
    }

    @Test
    fun `初始状态为空串`() {
        assertEquals("", store.read())
    }

    @Test
    fun `写入后能读回并去掉首尾空白`() {
        assertTrue(store.write("  我房租每月 1 号 3000\n  ").isSuccess)

        assertEquals("我房租每月 1 号 3000", store.read())
    }

    @Test
    fun `空白内容被拒绝`() {
        val result = store.write("   \n  ")

        assertTrue(result.isFailure)
        assertEquals("", store.read())
    }

    @Test
    fun `超过 4KB 被拒绝且保留原内容`() {
        store.write("旧内容")
        val tooLong = "啊".repeat(MemoryStore.MAX_BYTES)

        val result = store.write(tooLong)

        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()?.message.orEmpty().contains("最多"))
        assertEquals("旧内容", store.read())
    }

    @Test
    fun `撤销会恢复到上一次内容`() {
        store.write("第一版")
        store.write("第二版")

        assertTrue(store.undo())
        assertEquals("第一版", store.read())
    }

    @Test
    fun `没有可撤销的内容时返回 false`() {
        assertFalse(store.undo())
    }

    @Test
    fun `清空后读不到任何内容`() {
        store.write("一些记忆")
        store.clear()

        assertEquals("", store.read())
    }

    @Test
    fun `新实例能读到同一份文件`() {
        store.write("跨实例可见")

        assertEquals("跨实例可见", MemoryStore(context).read())
    }
}
