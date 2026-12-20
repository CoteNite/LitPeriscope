package com.luolit.app.shared.edu

/** 平台层不跟随重定向，并把网络错误转换成 [TimetableFailure]。 */
internal fun interface SchoolTimetableTransport {
    suspend fun execute(request: SchoolTimetableRequest): SchoolTimetableResponse
}
