package com.uconomy.notification

import java.time.Instant
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReminderPlanTest {

    private val shanghai = ZoneId.of("Asia/Shanghai")

    private fun millis(dateTime: String, zone: ZoneId = shanghai): Long =
        LocalDateTime.parse(dateTime).atZone(zone).toInstant().toEpochMilli()

    private fun localDateTimeOf(epochMillis: Long, zone: ZoneId = shanghai): LocalDateTime =
        Instant.ofEpochMilli(epochMillis).atZone(zone).toLocalDateTime()

    @Test
    fun `今天还没到点时排在今天的 hh mm`() {
        val now = millis("2026-11-14T10:00")
        val next = ReminderPlan.nextTriggerAt(now, 20, 0, shanghai)

        assertEquals(millis("2026-11-14T20:00"), next)
    }

    @Test
    fun `今天已经过点后排到明天`() {
        val now = millis("2026-11-14T21:30")
        val next = ReminderPlan.nextTriggerAt(now, 20, 0, shanghai)

        assertEquals(millis("2026-11-15T20:00"), next)
    }

    @Test
    fun `正好等于提醒时刻时排到明天避免同日重复触发`() {
        val now = millis("2026-11-14T20:00")
        val next = ReminderPlan.nextTriggerAt(now, 20, 0, shanghai)

        assertEquals(millis("2026-11-15T20:00"), next)
    }

    @Test
    fun `只差一毫秒仍算今天`() {
        val now = millis("2026-11-14T20:00") - 1
        val next = ReminderPlan.nextTriggerAt(now, 20, 0, shanghai)

        assertEquals(millis("2026-11-14T20:00"), next)
    }

    @Test
    fun `跨月时进入下个月第一天`() {
        val now = millis("2026-01-31T21:00")
        val next = ReminderPlan.nextTriggerAt(now, 20, 0, shanghai)

        assertEquals(millis("2026-02-01T20:00"), next)
    }

    @Test
    fun `跨年时进入下一年`() {
        val now = millis("2026-12-31T22:00")
        val next = ReminderPlan.nextTriggerAt(now, 20, 0, shanghai)

        assertEquals(millis("2027-01-01T20:00"), next)
    }

    @Test
    fun `零点提醒在当天最后一刻排到次日零点`() {
        val now = millis("2026-11-14T23:59")
        val next = ReminderPlan.nextTriggerAt(now, 0, 0, shanghai)

        assertEquals(millis("2026-11-15T00:00"), next)
    }

    @Test
    fun `夏令时跳变当天不存在的本地时间顺延到跳变后`() {
        // 纽约 2024-03-10 02:00 直接跳到 03:00，02:30 这个本地时间不存在。
        val newYork = ZoneId.of("America/New_York")
        val now = millis("2024-03-10T01:00", newYork)

        val next = ReminderPlan.nextTriggerAt(now, 2, 30, newYork)

        val actualLocalTime = Instant.ofEpochMilli(next).atZone(newYork).toLocalTime()
        assertEquals(LocalTime.of(3, 30), actualLocalTime)
        assertTrue(next > now)
    }

    @Test
    fun `返回时刻始终严格大于当前时刻`() {
        val now = millis("2026-11-14T20:00")
        val next = ReminderPlan.nextTriggerAt(now, 20, 0, shanghai)

        assertTrue(next > now)
        assertTrue(localDateTimeOf(next).isAfter(localDateTimeOf(now)))
    }

    @Test
    fun `小时越界直接拒绝`() {
        val now = millis("2026-11-14T20:00")

        val error = runCatching { ReminderPlan.nextTriggerAt(now, 24, 0, shanghai) }.exceptionOrNull()

        assertTrue(error is IllegalArgumentException)
    }

    @Test
    fun `分钟越界直接拒绝`() {
        val now = millis("2026-11-14T20:00")

        val error = runCatching { ReminderPlan.nextTriggerAt(now, 20, 60, shanghai) }.exceptionOrNull()

        assertTrue(error is IllegalArgumentException)
    }

    @Test
    fun `同一天已经提醒过则不再提醒`() {
        assertFalse(ReminderPlan.shouldNotifyToday("2026-11-14", "2026-11-14"))
    }

    @Test
    fun `换了一天或从未提醒过则应该提醒`() {
        assertTrue(ReminderPlan.shouldNotifyToday("2026-11-13", "2026-11-14"))
        assertTrue(ReminderPlan.shouldNotifyToday(null, "2026-11-14"))
    }

    @Test
    fun `本地日期键跟随系统时区`() {
        val epoch = millis("2026-11-14T23:30")

        // 上海 23:30 时，UTC 仍是同一天 15:30；用东京(+9) 则已是 15 日 00:30。
        assertEquals("2026-11-14", ReminderPlan.localDateKey(epoch, shanghai))
        assertEquals("2026-11-15", ReminderPlan.localDateKey(epoch, ZoneId.of("Asia/Tokyo")))
    }
}
