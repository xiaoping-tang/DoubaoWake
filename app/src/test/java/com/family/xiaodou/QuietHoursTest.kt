package com.family.xiaodou

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.LocalTime

class QuietHoursTest {
    private val start = LocalTime.of(23, 0)
    private val end = LocalTime.of(7, 0)

    @Test
    fun overnightWindow() {
        assertTrue(QuietHours.isQuiet(LocalTime.of(23, 0), start, end))
        assertTrue(QuietHours.isQuiet(LocalTime.of(2, 30), start, end))
        assertTrue(QuietHours.isQuiet(LocalTime.of(6, 59), start, end))
        assertFalse(QuietHours.isQuiet(LocalTime.of(7, 0), start, end))
        assertFalse(QuietHours.isQuiet(LocalTime.of(12, 0), start, end))
        assertFalse(QuietHours.isQuiet(LocalTime.of(22, 59), start, end))
    }

    @Test
    fun sameDayWindowAndDisabled() {
        assertTrue(QuietHours.isQuiet(LocalTime.of(13, 30), LocalTime.of(13, 0), LocalTime.of(14, 0)))
        assertFalse(QuietHours.isQuiet(LocalTime.of(14, 0), LocalTime.of(13, 0), LocalTime.of(14, 0)))
        assertFalse(QuietHours.isQuiet(LocalTime.of(3, 0), start, start))
    }

    @Test
    fun nextOccurrence() {
        val night = LocalDateTime.of(2026, 11, 30, 23, 30)
        assertEquals(LocalDateTime.of(2026, 12, 1, 7, 0), QuietHours.next(night, end))
        val morning = LocalDateTime.of(2026, 11, 30, 6, 0)
        assertEquals(LocalDateTime.of(2026, 11, 30, 7, 0), QuietHours.next(morning, end))
        assertEquals(LocalDateTime.of(2026, 11, 30, 23, 0), QuietHours.next(morning, start))
    }

    @Test
    fun parsing() {
        assertEquals(LocalTime.of(7, 0), QuietHours.parse("7:00"))
        assertEquals(LocalTime.of(23, 0), QuietHours.parse(" 23：00 "))
        assertNull(QuietHours.parse("25:00"))
        assertNull(QuietHours.parse("abc"))
    }
}
