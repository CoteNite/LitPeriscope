package com.luolit.app.shared

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.sp

internal data class TimetableStyle(
    val background: Color,
    val surface: Color,
    val accent: Color,
    val body: TextStyle,
)

private val lightTimetable = TimetableStyle(
    Color.White, Color(0xFFF1F4FA), Color(0xFF234FBB), TextStyle(color = Color(0xFF182033), fontSize = 16.sp),
)
private val darkTimetable = TimetableStyle(
    Color(0xFF151821), Color(0xFF252A38), Color(0xFFB2C7FF), TextStyle(color = Color(0xFFF1F4FA), fontSize = 16.sp),
)

@Composable
internal fun timetableStyle(): TimetableStyle = if (isSystemInDarkTheme()) darkTimetable else lightTimetable
