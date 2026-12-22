package com.luolit.app.core.model

import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalTime
import kotlinx.datetime.isoDayNumber

/** 教务日历的 `lx=kb` 事件及其日期。字段读取由调用方提供，不依赖 JSON。 */
class SchoolLesson private constructor(val date: LocalDate, val lesson: Lesson) {
    companion object {
        /** 严格模式拒绝损坏的课表行；宽松模式保留 Android 快照的旧口径。 */
        fun parse(strict: Boolean, field: (String) -> String): SchoolLesson? {
            if (field("lx") != "kb") return null
            val day = try {
                LocalDate.parse(field("qsrq").take(10))
            } catch (_: IllegalArgumentException) {
                return null
            }
            val digits = field("jcdm").filter { it in '0'..'9' }
            if (digits.length != 2 && digits.length < 4) return null
            val start = digits.take(2).toInt()
            val end = if (digits.length == 2) start else digits.substring(2, 4).toInt()
            if (start == 0 || (strict && end < start)) return null

            val course = field("kcmc")
            if (strict && course.isEmpty()) return null
            val startTime = displayTime(field("qssj"), strict) ?: return null
            val endTime = displayTime(field("jssj"), strict) ?: return null
            val xq = field("xq")
            val weekday = if (strict) {
                xq.toIntOrNull()?.takeIf { it in 1..7 }
            } else {
                xq.takeIf(TermCode::isDigits)?.toIntOrNull()
            }
            val week = field("zc").toIntOrNull() ?: 0
            val room = field("jxcdmc")
            val campus = field("xqmc")
            val place = when {
                room.isEmpty() -> campus.ifEmpty { "地点待定" }
                campus.isNotEmpty() && campus !in room -> "$campus $room"
                else -> room
            }
            return SchoolLesson(
                date = day,
                lesson = Lesson(
                    date = day.toString(),
                    weekday = weekday ?: day.dayOfWeek.isoDayNumber,
                    startTime = startTime,
                    endTime = endTime,
                    startSection = start,
                    endSection = end,
                    periods = maxOf(1, end - start + 1),
                    course = course,
                    teacher = field("teaxms"),
                    place = place,
                    week = if (strict) week.coerceAtLeast(0) else week,
                ),
            )
        }

        private fun displayTime(text: String, strict: Boolean): String? {
            if (!strict) return if (text.length >= 5) text.take(5) else ""
            if (text.isEmpty()) return ""
            val time = try {
                LocalTime.parse(text)
            } catch (_: IllegalArgumentException) {
                return null
            }
            return "${time.hour.toString().padStart(2, '0')}:${time.minute.toString().padStart(2, '0')}"
        }
    }
}
