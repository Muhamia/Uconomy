package com.uconomy.ui.chat

import android.app.PendingIntent
import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.annotation.RequiresApi

/**
 * 「把刚发送的截图从相册删掉」的 Android 侧实现。
 *
 * 三条平台约束（改代码前先读一遍）：
 * 1. 应用**不能**静默删除别的应用创建的图片，只能走 [MediaStore.createDeleteRequest]
 *    让系统弹确认——用户会看到「应用的询问 + 系统确认」两次，第二次去不掉；
 * 2. 该 API 从 Android 11（API 30）才有，低版本统一降级为「请到相册手动删除」；
 * 3. 照片选择器给出的是 `content://media/picker/...` 代理 Uri（只带临时读权限），
 *    不能直接交给系统删除，得先换回真正的 MediaStore Uri，见 [toMediaStoreUri]。
 *
 * Uri 解析是纯逻辑（可在 JVM 单测），真正发起请求的那一步才碰 Context。
 */
object ScreenshotDeleter {

    /** Android 11+ 才能向系统申请删除媒体。 */
    val isSupported: Boolean
        get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R

    /**
     * 把照片选择器的代理 Uri 还原成 MediaStore Uri。
     *
     * 解析不出来（不是 picker Uri、或尾部不是数字 id）时原样返回；
     * 后续系统拒绝时由调用方降级提示「请到相册手动删除」，这里不做任何猜测。
     */
    fun toMediaStoreUri(uri: Uri): Uri {
        val id = pickerMediaId(uri) ?: return uri
        return ContentUris.withAppendedId(imagesCollection(), id)
    }

    /**
     * 图片集合 Uri。
     *
     * `getContentUri(volume)` 要到 API 29 才有；本方法只在 30+ 的删除链路上被调用，
     * 但这里仍留一条低版本分支，避免将来误用直接抛 `NoSuchMethodError`。
     */
    private fun imagesCollection(): Uri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
    } else {
        @Suppress("DEPRECATION")
        MediaStore.Images.Media.EXTERNAL_CONTENT_URI
    }

    /**
     * 纯函数：从 picker Uri 里取媒体 id。
     *
     * Photo Picker 的形态是 `content://media/picker/{volume}/{authority}/media/{id}`，
     * 各版本中间段会变（authority 有时省略），但「最后一段是数字 id」是稳定的。
     * 不是 picker Uri 时返回 null——那种 Uri 已经是正常的媒体 Uri，不需要转换。
     */
    fun pickerMediaId(uri: Uri): Long? {
        val segments = uri.pathSegments
        if (segments.size < 2) return null
        if (segments.none { it == PICKER_SEGMENT }) return null
        return segments.last().toLongOrNull()
    }

    /**
     * 构造系统删除请求。用户点「允许」后由系统执行删除，
     * 应用始终没有也不需要任何相册写权限。
     */
    @RequiresApi(Build.VERSION_CODES.R)
    fun createDeleteRequest(context: Context, uri: Uri): PendingIntent =
        MediaStore.createDeleteRequest(context.contentResolver, listOf(uri))

    private const val PICKER_SEGMENT = "picker"
}
