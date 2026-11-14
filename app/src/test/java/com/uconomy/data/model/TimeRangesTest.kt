package com.uconomy.data.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.OffsetDateTime
import java.time.ZoneId

/**
 * 区间构造的边界测试（设计书 3.2）。
 *
 * 统一用固定时区 Asia/Shanghai，避免测试结果随运行环境时区漂移。
 */
class TimeRangesTest {

    private val zone: ZoneId = ZoneId.of("Asia/Shanghai")

    private fun at(isoText: String): Long =
        OffsetDateTime.parse(isoText).toInstant().toEpochMilli()

    @Test
    fun `dayOf 返回包含该时刻的自然日`() {
        val range = dayOf(at("2026-11-12T23:59:59+08:00"), zone)

        assertEquals(at("2026-11-12T00:00:00+08:00"), range.start)
        assertEquals(at("2026-11-13T00:00:00+08:00"), range.end)
    }

    @Test
    fun `公开的 dayOf 使用系统时区并返回自然日`() {
        val now = System.currentTimeMillis()
        val range = dayOf(now)

        assertTrue(range.contains(now))
        assertTrue(range.start <= now && now < range.end)
    }

    @Test
    fun `weekOf 从周期中间的任意时刻返回完整自然周`() {
        // 2026-11-12 是周四
        val range = weekOf(at("2026-11-12T15:30:00+08:00"), zone)

        assertEquals(at("2026-11-09T00:00:00+08:00"), range.start)
        assertEquals(at("2026-11-16T00:00:00+08:00"), range.end)
    }

    @Test
    fun `weekOf 对周一零点本身返回当周`() {
        val range = weekOf(at("2026-11-09T00:00:00+08:00"), zone)

        assertEquals(at("2026-11-09T00:00:00+08:00"), range.start)
        assertEquals(at("2026-11-16T00:00:00+08:00"), range.end)
    }

    @Test
    fun `weekOf 对周日返回上一周的周一`() {
        val range = weekOf(at("2026-11-15T23:59:59+08:00"), zone)

        assertEquals(at("2026-11-09T00:00:00+08:00"), range.start)
        assertEquals(at("2026-11-16T00:00:00+08:00"), range.end)
    }

    @Test
    fun `monthOf 返回自然月`() {
        val range = monthOf(at("2026-11-30T23:59:59+08:00"), zone)

        assertEquals(at("2026-11-01T00:00:00+08:00"), range.start)
        assertEquals(at("2026-12-01T00:00:00+08:00"), range.end)
    }

    @Test
    fun `monthOf 处理二月与闰年`() {
        val leap = monthOf(at("2028-02-15T08:00:00+08:00"), zone)
        assertEquals(at("2028-02-01T00:00:00+08:00"), leap.start)
        assertEquals(at("2028-03-01T00:00:00+08:00"), leap.end)

        val common = monthOf(at("2026-02-15T08:00:00+08:00"), zone)
        assertEquals(at("2026-03-01T00:00:00+08:00"), common.end)
    }

    @Test
    fun `yearOf 返回自然年`() {
        val range = yearOf(at("2026-12-31T23:59:59+08:00"), zone)

        assertEquals(at("2026-01-01T00:00:00+08:00"), range.start)
        assertEquals(at("2027-01-01T00:00:00+08:00"), range.end)
    }

    @Test
    fun `pastDays 1 表示今天这一天`() {
        val range = pastDays(1, at("2026-11-12T15:30:00+08:00"), zone)

        assertEquals(at("2026-11-12T00:00:00+08:00"), range.start)
        assertEquals(at("2026-11-13T00:00:00+08:00"), range.end)
    }

    @Test
    fun `pastDays 7 包含今天在内的最近七天`() {
        val range = pastDays(7, at("2026-11-12T00:00:00+08:00"), zone)

        assertEquals(at("2026-11-06T00:00:00+08:00"), range.start)
        assertEquals(at("2026-11-13T00:00:00+08:00"), range.end)
        assertEquals(7L, (range.end - range.start) / 86_400_000L)
    }

    @Test
    fun `pastDays 的 n 必须大于 0`() {
        assertThrows(IllegalArgumentException::class.java) {
            pastDays(0, at("2026-11-12T00:00:00+08:00"), zone)
        }
        assertThrows(IllegalArgumentException::class.java) {
            pastDays(-3, at("2026-11-12T00:00:00+08:00"), zone)
        }
    }

    @Test
    fun `dayOf 返回当天左闭右开区间`() {
        val range = dayOf(at("2026-11-12T23:59:59.999+08:00"), zone)

        assertEquals(at("2026-11-12T00:00:00+08:00"), range.start)
        assertEquals(at("2026-11-13T00:00:00+08:00"), range.end)
    }

    @Test
    fun `Range 要求 start 小于 end`() {
        assertThrows(IllegalArgumentException::class.java) { Range(100L, 100L) }
        assertThrows(IllegalArgumentException::class.java) { Range(200L, 100L) }
    }

    @Test
    fun `Range contains 为左闭右开`() {
        val range = Range(100L, 200L)

        assertEquals(false, range.contains(99L))
        assertEquals(true, range.contains(100L))
        assertEquals(true, range.contains(199L))
        assertEquals(false, range.contains(200L))
    }

    @Test
    fun `有夏令时的时区里周起点仍然是当地周一的零点`() {
        // 纽约 2026-03-08 02:00 进入夏令时，当天只有 23 小时
        val newYork = ZoneId.of("America/New_York")
        val range = weekOf(at("2026-03-08T12:00:00-04:00"), newYork)

        val startLocal = java.time.Instant.ofEpochMilli(range.start)
            .atZone(newYork)
            .toLocalDateTime()
        assertEquals(java.time.LocalDate.of(2026, 3, 2), startLocal.toLocalDate())
        assertEquals(0, startLocal.hour)
        assertEquals(0, startLocal.minute)
    }
}
