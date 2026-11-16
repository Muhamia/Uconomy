package com.uconomy.ui.chat

import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 「删除原图」的 Uri 换算（Robolectric：`Uri` 需要 Android 环境）。
 *
 * 必须守住的不变量：只有照片选择器的代理 Uri 才需要换算，
 * 其它 Uri 一律原样返回——猜错会把「删这一张」变成「删别的图」。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ScreenshotDeleterTest {

    private val pickerUri = Uri.parse(
        "content://media/picker/0/com.android.providers.media.photopicker/media/1000000003",
    )

    @Test
    fun `从照片选择器的 Uri 里取出媒体 id`() {
        assertEquals(1000000003L, ScreenshotDeleter.pickerMediaId(pickerUri))
    }

    @Test
    fun `没有 authority 段的 picker Uri 也能解析`() {
        val uri = Uri.parse("content://media/picker/0/media/42")

        assertEquals(42L, ScreenshotDeleter.pickerMediaId(uri))
    }

    @Test
    fun `普通 MediaStore Uri 不当作 picker Uri`() {
        val uri = Uri.parse("content://media/external/images/media/42")

        assertNull(ScreenshotDeleter.pickerMediaId(uri))
    }

    @Test
    fun `尾部不是数字时不解析`() {
        val uri = Uri.parse("content://media/picker/0/media/abc")

        assertNull(ScreenshotDeleter.pickerMediaId(uri))
    }

    @Test
    fun `picker Uri 会被换成真正的 MediaStore Uri`() {
        assertEquals(
            "content://media/external/images/media/1000000003",
            ScreenshotDeleter.toMediaStoreUri(pickerUri).toString(),
        )
    }

    @Test
    fun `已经是 MediaStore Uri 时原样返回`() {
        val media = Uri.parse("content://media/external/images/media/42")

        assertEquals(media, ScreenshotDeleter.toMediaStoreUri(media))
    }
}
