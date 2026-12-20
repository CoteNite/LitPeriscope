package com.luolit.app.shared

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.luolit.app.core.model.Lesson
import com.luolit.app.core.model.Week
import com.luolit.app.core.model.weekdayLabelOfIso

@Composable
internal fun TimetableLessons(week: Week, style: TimetableStyle) {
    val body = style.body
    for (day in week.days) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            BasicText(
                "${weekdayLabelOfIso(day.weekday)} · ${day.date}",
                style = body.copy(fontWeight = FontWeight.SemiBold),
            )
            val lessons = week.lessonsOn(day.date)
            if (lessons.isEmpty()) BasicText("无课", style = body)
            for (lesson in lessons) {
                LessonCard(lesson, style.surface, body)
            }
        }
    }
}

@Composable
private fun LessonCard(lesson: Lesson, surface: Color, body: TextStyle) {
    Column(
        modifier = Modifier.fillMaxWidth().background(surface, RoundedCornerShape(16.dp)).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        BasicText(lesson.course, style = body.copy(fontWeight = FontWeight.SemiBold, fontSize = 20.sp))
        val sections = if (lesson.startSection == lesson.endSection) {
            "第 ${lesson.startSection} 节"
        } else {
            "第 ${lesson.startSection}–${lesson.endSection} 节"
        }
        BasicText(sections, style = body)
        if (lesson.startTime.isNotBlank() && lesson.endTime.isNotBlank()) {
            BasicText("${lesson.startTime}–${lesson.endTime}", style = body)
        }
        BasicText(lesson.place, style = body)
    }
}
