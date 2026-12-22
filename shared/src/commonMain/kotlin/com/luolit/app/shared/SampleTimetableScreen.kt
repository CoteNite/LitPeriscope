package com.luolit.app.shared

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.luolit.app.core.model.Week

@Composable
internal fun SampleTimetableScreen(week: Week) {
    val style = timetableStyle()
    val body = style.body
    val headingStyle = body.copy(fontWeight = FontWeight.SemiBold)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(style.background)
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
        TimetableLessons(week, style)
    }
}
