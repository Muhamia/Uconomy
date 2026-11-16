package com.uconomy.data.ai

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Base64
import java.io.ByteArrayOutputStream
import kotlin.math.max

/**
 * 一张待交给模型识别的截图（已压缩并 base64 编码）。
 *
 * 只作为请求参数存在：不落库、不写文件——识别完即丢弃，
 * 对话记录里只留一句「［截图记账］…」的文字，历史消息不会被几 MB 的 base64 撑大。
 */
data class ScreenshotImage(
    val base64: String,
    val mimeType: String = DEFAULT_MIME_TYPE,
) {
    /** OpenAI 兼容接口的图片来源写法：data URL。 */
    val dataUrl: String get() = "data:$mimeType;base64,$base64"

    companion object {
        const val DEFAULT_MIME_TYPE = "image/jpeg"
    }
}

/**
 * 把用户从相册选中的图片压成模型能接受的体积。
 *
 * 为什么不直接原图上传：手机截图 3–5MB，base64 后接近 7MB，请求体过大时
 * 部分网关会直接拒绝，弱网下首字节延迟也很明显；而 OCR 只需要文字清晰，
 * 长边 1280 + JPEG 75 完全够用（压缩后通常 100–200KB）。
 *
 * 失败统一返回可直接展示的中文原因，UI 只负责弹提示。
 */
object ScreenshotEncoder {

    /** 压缩后的长边上限（像素）。 */
    const val MAX_EDGE = 1280

    private const val JPEG_QUALITY = 75
    private const val DECODE_ERROR = "这张图片无法读取，请换一张截图试试"

    /** 从相册 Uri 读取并压缩；权限问题、文件损坏都转成 [Result.failure]。 */
    fun prepare(context: Context, uri: Uri): Result<ScreenshotImage> {
        val bytes = runCatching {
            context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
        }.getOrElse { error ->
            return Result.failure(
                IllegalStateException(
                    "无法读取这张图片：${error.message ?: error.javaClass.simpleName}",
                ),
            )
        } ?: return Result.failure(IllegalStateException(DECODE_ERROR))
        return prepare(bytes)
    }

    fun prepare(bytes: ByteArray): Result<ScreenshotImage> {
        if (bytes.isEmpty()) {
            return Result.failure(IllegalArgumentException("图片是空的，请换一张截图"))
        }

        // 先只读尺寸，避免把 5000×3000 的原图整张解码进内存。
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            return Result.failure(IllegalArgumentException(DECODE_ERROR))
        }

        val options = BitmapFactory.Options().apply {
            inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight)
        }
        val decoded = runCatching {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        }.getOrNull() ?: return Result.failure(IllegalArgumentException(DECODE_ERROR))

        val scaled = scaleDown(decoded)
        if (scaled !== decoded) decoded.recycle()

        val output = ByteArrayOutputStream()
        val compressed = runCatching {
            scaled.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, output)
        }.getOrDefault(false)
        scaled.recycle()
        if (!compressed) {
            return Result.failure(IllegalStateException("图片压缩失败，请换一张截图"))
        }

        return Result.success(
            ScreenshotImage(base64 = Base64.encodeToString(output.toByteArray(), Base64.NO_WRAP)),
        )
    }

    /**
     * 采样率只取 2 的幂：`BitmapFactory` 按 `1/inSampleSize` 采样，
     * 这里留到长边的 2 倍以内，剩下的交给 [scaleDown] 精确缩放。
     */
    private fun sampleSize(width: Int, height: Int): Int {
        var sample = 1
        while (max(width, height) / (sample * 2) >= MAX_EDGE) sample *= 2
        return sample
    }

    private fun scaleDown(bitmap: Bitmap): Bitmap {
        val longEdge = max(bitmap.width, bitmap.height)
        if (longEdge <= MAX_EDGE) return bitmap
        val ratio = MAX_EDGE.toFloat() / longEdge
        return Bitmap.createScaledBitmap(
            bitmap,
            (bitmap.width * ratio).toInt().coerceAtLeast(1),
            (bitmap.height * ratio).toInt().coerceAtLeast(1),
            true,
        )
    }
}
