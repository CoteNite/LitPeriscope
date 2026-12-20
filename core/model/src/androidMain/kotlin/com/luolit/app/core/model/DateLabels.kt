package com.luolit.app.core.model

import java.time.LocalDate
import java.time.format.DateTimeFormatter

private val MONTH_DAY: DateTimeFormatter = DateTimeFormatter.ofPattern("M月d日")

/** 「9月7日」 */
fun LocalDate.mdLabel(): String = format(MONTH_DAY)