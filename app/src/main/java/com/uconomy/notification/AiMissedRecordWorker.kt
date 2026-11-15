package com.uconomy.notification

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.uconomy.UconomyApplication
import com.uconomy.data.ai.AiConfig
import com.uconomy.data.ai.ChatMessage
import com.uconomy.data.ai.ChatRequest
import com.uconomy.data.ai.ChatStreamAccumulator
import com.uconomy.data.ai.ChatStreamEvent
import com.uconomy.data.ai.HabitAnalyzer
import com.uconomy.data.ai.MissedCandidate
import com.uconomy.data.ai.MissedRecordPlanner
import com.uconomy.data.model.AiMessage
import com.uconomy.data.model.dayOf
import com.uconomy.data.model.pastDays
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Instant
import java.time.ZoneId

/**
 * 漏记提醒的后台任务。
 *
 * 为什么是 WorkManager 而不是在闹钟广播里直接跑网络：`BroadcastReceiver` 的
 * `goAsync()` 只有约 10 秒预算，模型调用很容易超时；WorkManager 能在进程被杀后继续，
 * 也能声明「需要网络」这个约束。
 *
 * 行为约束（与产品约定一致）：
 * 1. AI 总开关 / 漏记开关 / 隐私同意 / API Key 任一不满足 → 直接退出，零请求；
 * 2. 习惯不足 7 天或今天该分类已有记录 → 静默退出；
 * 3. 模型超时或报错 → **用本地模板文案照常提醒**，不让用户漏掉提醒；
 * 4. 一天最多一次（`lastMissedRemindDate` 去重）。
 */
class AiMissedRecordWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val container = (applicationContext as UconomyApplication).container
        val config = container.aiSettings.current
        if (!config.enabled || !config.missedReminderEnabled || !config.privacyAccepted) {
            return Result.success()
        }
        if (container.secretStore.load().isNullOrBlank()) return Result.success()

        val zone = ZoneId.systemDefault()
        val now = System.currentTimeMillis()
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val todayKey = today.toString()
        if (container.aiSettings.lastMissedRemindDate == todayKey) return Result.success()

        val ledger = container.ledgerRepository
        val profile = HabitAnalyzer(zone).analyze(
            bills = ledger.billsBetween(
                pastDays(HabitAnalyzer.DEFAULT_WINDOW_DAYS, now),
            ).first(),
            today = today,
            windowDays = HabitAnalyzer.DEFAULT_WINDOW_DAYS,
        )
        val todayBills = ledger.billsBetween(dayOf(now, zone)).first()
        val candidate = MissedRecordPlanner(zone).pick(profile, todayBills, today)
            ?: return Result.success()

        val text = generateText(container, config, candidate, profile.windowDays)
        val posted = container.reminderNotifier.notifyMissedRecord(candidate.category, text)
        if (posted) container.aiSettings.lastMissedRemindDate = todayKey
        return Result.success()
    }

    /**
     * 让模型写一句「人话」文案；任何失败都退回模板。
     *
     * 模板不是兜底缺陷，而是刻意的设计：提醒本身是确定性的，模型只负责措辞。
     */
    private suspend fun generateText(
        container: com.uconomy.di.AppContainer,
        config: AiConfig,
        candidate: MissedCandidate,
        windowDays: Int,
    ): String {
        val habit = candidate.habit
        val prompt = buildString {
            appendLine(
                "用户最近 $windowDays 天里有 ${habit.daysPresent} 天都记了「${candidate.category}」支出，" +
                    "共 ${habit.totalCount} 笔；今天还没有这一类记录。",
            )
            appendLine("请写一句不超过 40 字的提醒，像朋友随口一提，不要指责，不要编造金额，只输出这句话。")
        }

        val generated = withTimeoutOrNull(TIMEOUT_MILLIS) {
            val accumulator = ChatStreamAccumulator()
            var failed = false
            container.chatClient.stream(
                ChatRequest(
                    model = config.model,
                    messages = listOf(
                        ChatMessage(role = AiMessage.ROLE_USER, content = prompt),
                    ),
                    stream = true,
                    temperature = 0.4,
                ),
            ).collect { event ->
                when (event) {
                    is ChatStreamEvent.Failed -> failed = true
                    else -> accumulator.accept(event)
                }
            }
            if (failed) null else accumulator.content().trim().takeIf { it.isNotBlank() }
        }

        return generated?.take(MAX_TEXT_LENGTH) ?: template(candidate.category)
    }

    private fun template(category: String): String = "今天好像还没记「$category」，是漏记了吗？"

    companion object {
        /** 后台不追求长回答，20 秒拿不到文案就用模板。 */
        private const val TIMEOUT_MILLIS = 20_000L
        private const val MAX_TEXT_LENGTH = 80

        /** 与待归类提醒共用 20:00 触发点；唯一任务名避免重复排队。 */
        fun enqueue(context: Context) {
            val request = OneTimeWorkRequestBuilder<AiMissedRecordWorker>()
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .build(),
                )
                .build()
            WorkManager.getInstance(context)
                .enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.KEEP, request)
        }

        private const val WORK_NAME = "ai_missed_record"
    }
}
