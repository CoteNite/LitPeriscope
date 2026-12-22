package com.luolit.app.shared.edu

import platform.Foundation.NSUserDefaults

internal class IosEduTimetablePreferences : EduTimetablePreferences {
    private val defaults = NSUserDefaults.standardUserDefaults

    override var isAutoRefreshEnabled: Boolean
        get() = defaults.boolForKey(AUTO_REFRESH_KEY)
        set(value) = defaults.setBool(value, forKey = AUTO_REFRESH_KEY)

    private companion object {
        const val AUTO_REFRESH_KEY = "eduTimetable.autoRefresh"
    }
}
