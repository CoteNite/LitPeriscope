package com.luolit.app.shared.edu

import kotlinx.serialization.Serializable

@Serializable
internal sealed interface EduSession {
    // 每次确认手动登录都产生新的本机标识，不按学号猜测是否可合并缓存。
    @Serializable
    class Active(val id: EduSessionId, val cookieHeader: String) : EduSession

    @Serializable
    data object Expired : EduSession
}
