package com.uconomy.notification

import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId

/**
 * 每日提醒的时间计算（纯函数，方便单测）。
 *
 * 为什么要自己算而不是用 `setRepeating`：`AlarmManager.setRepeating` 的间隔是固定 24h，
 * 遇到夏令时切换或时区变更会让提醒漂移到 19:00/21:00；这里每次都按「本地时区的 hh:mm」重算，
 * 每次都只排**下一次**，触发后再排下一天。
 *
 * 提醒时间已过（含正好等于当前毫秒）时排到明天：
 * 触发瞬间会立刻重新调度，若用 `>=` 判断今天，就会同一天连发两次。
 */
object ReminderPlan {

    /** 返回严格大于 [now] 的下一个 [hour]:[minute] 的毫秒时间戳。 */
    fun nextTriggerAt(
        now: Long,
        hour: Int,
        minute: Int,
        zone: ZoneId = ZoneId.systemDefault(),
    ): Long {
        require(hour in 0..23) { "小时必须在 0–23 之间，实际为 $hour" }
        require(minute in 0..59) { "分钟必须在 0–59 之间，实际为 $minute" }

        val zonedNow = Instant.ofEpochMilli(now).atZone(zone)
        val target = LocalTime.of(hour, minute)
        val today = zonedNow.toLocalDate().atTime(target).atZone(zone)

        val next = if (today.toInstant().toEpochMilli() > now) {
            today
        } else {
            // 夏令时跳变当天可能不存在该本地时间（如 02:30 被跳过），
            // ZonedDateTime 会自动顺延到跳变后的有效时刻，这里无需额外处理。
            zonedNow.toLocalDate().plusDays(1).atTime(target).atZone(zone)
        }
        return next.toInstant().toEpochMilli()
    }

    /**
     * 当天是否应该发提醒。
     *
     * 闹钟每天只响一次，但用户在 20:00 前反复改设置会重复调度，
     * 用「上次提醒的日期」挡住同一天的第二次触发。
     *
     * @param lastRemindDate 上次提醒的本地日期，格式 `yyyy-MM-dd`，从未提醒过为 null。
     */
    fun shouldNotifyToday(lastRemindDate: String?, todayDate: String): Boolean =
        lastRemindDate != todayDate

    /** 用于持久化的本地日期键（跟随系统时区）。 */
    fun localDateKey(epochMillis: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        Instant.ofEpochMilli(epochMillis).atZone(zone).toLocalDate().toString()
}
