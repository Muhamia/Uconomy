package com.uconomy.data.settings

import android.content.Context
import android.content.SharedPreferences

/**
 * 「功能未开启」弹窗是否已被用户永久关闭。
 *
 * 单独一个偏好文件而不是塞进 [AutoRecordSettings] / `AiSettings`：
 * 那两份是**功能配置**（服务与 Worker 要同步读），这里只是「别再提醒我」这类
 * 一次性界面决策，混进去会让设置页多出一个与功能无关的开关。
 *
 * 语义是**永久生效**：点过「不再显示」后不再弹出，直到用户清除应用数据。
 */
class NoticeGate(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE)

    /** 用户点过「不再显示」后为 true。只在冷启动组合时读一次即可。 */
    val suppressed: Boolean get() = prefs.getBoolean(KEY_SUPPRESSED, false)

    fun suppress() {
        prefs.edit().putBoolean(KEY_SUPPRESSED, true).apply()
    }

    private companion object {
        const val FILE_NAME = "feature_notice"
        const val KEY_SUPPRESSED = "suppressed"
    }
}
