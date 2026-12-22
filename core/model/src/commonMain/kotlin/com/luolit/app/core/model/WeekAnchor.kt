package com.luolit.app.core.model

import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.isoDayNumber
import kotlinx.datetime.plus

/** 课表的自然周与默认展示周规则。 */
object WeekAnchor {

    /** 自然周的周一。 */
    fun mondayOf(day: LocalDate): LocalDate = day.plus(1 - day.dayOfWeek.isoDayNumber, DateTimeUnit.DAY)

    /** 默认展示周的周一：周六、周日算下一周。 */
    fun anchorMonday(day: LocalDate): LocalDate {
        val weekday = day.dayOfWeek.isoDayNumber
        return if (weekday >= 6) day.plus(8 - weekday, DateTimeUnit.DAY) else mondayOf(day)
    }
}
