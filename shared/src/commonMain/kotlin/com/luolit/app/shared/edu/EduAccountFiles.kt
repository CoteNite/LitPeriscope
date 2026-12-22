package com.luolit.app.shared.edu

/** 应用私有的账号文件，课表写入原子替换。 */
internal interface EduAccountFiles {
    /** 完全退出的持久标记；清除账号文件时保留，直到所有清理成功。 */
    var isAccountCleanupPending: Boolean

    fun restoreTimetable(): String?
    fun writeTimetable(content: String)

    /** 清除本机账号文件和配置，保留设备偏好。 */
    fun clearAccountData()
}
