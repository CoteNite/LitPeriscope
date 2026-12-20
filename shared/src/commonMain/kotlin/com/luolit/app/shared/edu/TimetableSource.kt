package com.luolit.app.shared.edu

import com.luolit.app.core.model.TimetableData

internal interface TimetableSource {
    suspend fun verifySession(cookieHeader: String)
    suspend fun fetchTimetable(cookieHeader: String): TimetableData
}
