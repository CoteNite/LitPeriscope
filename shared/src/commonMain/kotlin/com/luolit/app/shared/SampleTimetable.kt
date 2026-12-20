package com.luolit.app.shared

import androidx.compose.runtime.Composable
import com.luolit.app.core.model.Lesson
import com.luolit.app.core.model.Week
import com.luolit.app.core.model.WeekDay

/** 两个宿主共用的离线样例入口。 */
@Composable
fun SampleTimetable() {
    SampleTimetableScreen(sampleWeek)
}

private val sampleWeek = run {
    val monday = WeekDay("2026-12-21", 1)
    val tuesday = WeekDay("2026-12-22", 2)
    val thursday = WeekDay("2026-12-24", 4)
    val sunday = WeekDay("2026-12-27", 7)

    Week(
        no = 10,
        monday = monday.date,
        sunday = sunday.date,
        days = listOf(
            monday,
            tuesday,
            WeekDay("2026-12-23", 3),
            thursday,
            WeekDay("2026-12-25", 5),
            WeekDay("2026-12-26", 6),
            sunday,
        ),
        lessons = listOf(
            Lesson(
                date = monday.date,
                weekday = monday.weekday,
                startTime = "09:00",
                endTime = "10:40",
                startSection = 1,
                endSection = 2,
                periods = 2,
                course = "高等数学",
                teacher = "李老师",
                place = "教一楼 101",
            ),
            Lesson(
                date = tuesday.date,
                weekday = tuesday.weekday,
                startTime = "14:00",
                endTime = "15:40",
                startSection = 5,
                endSection = 6,
                periods = 2,
                course = "大学英语",
                teacher = "王老师",
                place = "教二楼 204",
            ),
            Lesson(
                date = thursday.date,
                weekday = thursday.weekday,
                startTime = "10:50",
                endTime = "12:30",
                startSection = 3,
                endSection = 4,
                periods = 2,
                course = "程序设计",
                teacher = "张老师",
                place = "实验楼 302",
            ),
        ),
    )
}
