package com.luolit.app.shared

import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.luolit.app.core.model.Lesson
import com.luolit.app.core.model.Week
import com.luolit.app.core.model.weekdayLabelOfIso

@Composable
internal fun SampleTimetableScreen(week: Week) {
    val dark = isSystemInDarkTheme()
    val background = if (dark) Color(0xFF151821) else Color.White
    val surface = if (dark) Color(0xFF252A38) else Color(0xFFF1F4FA)
    val textColor = if (dark) Color(0xFFF1F4FA) else Color(0xFF182033)
    val body = TextStyle(color = textColor, fontSize = 16.sp)
    val headingStyle = body.copy(fontWeight = FontWeight.SemiBold)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(background)
            .safeDrawingPadding()
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        BasicText(
            "共享课表样例",
            modifier = Modifier.semantics { heading() },
            style = headingStyle.copy(fontSize = 28.sp),
        )
        BasicText("第 ${week.no} 周 · ${week.monday} 至 ${week.sunday}", style = body)
        for (day in week.days) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                BasicText("${weekdayLabelOfIso(day.weekday)} · ${day.date}", style = headingStyle)
                val lessons = week.lessonsOn(day.date)
                if (lessons.isEmpty()) BasicText("无课", style = body)
                for (lesson in lessons) {
                    LessonCard(lesson, surface, body)
                }
            }
        }
    }
}

@Composable
private fun LessonCard(lesson: Lesson, surface: Color, body: TextStyle) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(surface, RoundedCornerShape(16.dp))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        BasicText(lesson.course, style = body.copy(fontWeight = FontWeight.SemiBold, fontSize = 20.sp))
        BasicText("${lesson.startTime}–${lesson.endTime}", style = body)
        BasicText(lesson.place, style = body)
    }
}
