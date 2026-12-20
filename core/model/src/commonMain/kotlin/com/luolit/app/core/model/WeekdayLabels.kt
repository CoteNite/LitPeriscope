package com.luolit.app.core.model

private val WEEKDAYS = listOf("周一", "周二", "周三", "周四", "周五", "周六", "周日")

/** 按 0..6 下标取周几；越界返回空串，避免一条脏数据让整张课表崩掉。 */
fun weekdayLabel(index: Int): String = WEEKDAYS.getOrElse(index) { "" }

/** ISO 星期序号：1 为周一，7 为周日。 */
fun weekdayLabelOfIso(isoDay: Int): String = weekdayLabel(isoDay - 1)
