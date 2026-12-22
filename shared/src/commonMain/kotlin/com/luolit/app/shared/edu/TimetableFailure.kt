package com.luolit.app.shared.edu

/** 仅携带错误分类，不包含响应内容或会话凭据。 */
internal class TimetableFailure(val kind: Kind) : Exception() {
    enum class Kind { Expired, Offline, Unavailable }
}
