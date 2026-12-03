package com.family.xiaodou

import java.time.LocalDateTime
import java.time.LocalTime

/** 夜间休息时段（例如 23:00～07:00，可以跨午夜）。 */
object QuietHours {

    /** "7:00" / "07:00" → LocalTime；格式不对返回 null */
    fun parse(s: String): LocalTime? {
        val m = Regex("""^\s*(\d{1,2})[:：](\d{2})\s*$""").find(s) ?: return null
        val h = m.groupValues[1].toInt()
        val min = m.groupValues[2].toInt()
        return if (h in 0..23 && min in 0..59) LocalTime.of(h, min) else null
    }

    /** now 是否在 [start, end) 之内；start == end 表示不休息 */
    fun isQuiet(now: LocalTime, start: LocalTime, end: LocalTime): Boolean = when {
        start == end -> false
        start < end -> now >= start && now < end           // 例如 13:00～14:00
        else -> now >= start || now < end                   // 跨午夜，例如 23:00～07:00
    }

    /** now 之后下一次到达 time 的时刻 */
    fun next(now: LocalDateTime, time: LocalTime): LocalDateTime {
        val today = now.toLocalDate().atTime(time)
        return if (today.isAfter(now)) today else today.plusDays(1)
    }
}
