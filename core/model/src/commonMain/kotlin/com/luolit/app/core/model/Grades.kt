package com.luolit.app.core.model

import kotlinx.serialization.Serializable

/** 一门课程的成绩。scoreText 用于等级制等非百分制成绩。 */
@Serializable
data class GradeItem(
    val course: String,
    val credit: Double,
    val score: Double? = null,
    val scoreText: String = "",
    val gp: Double? = null,
)

/** 一个范围（全部学期或单个学期）的成绩统计。 */
@Serializable
data class GradeStat(
    val courses: Int = 0,
    val credit: Double = 0.0,
    val avg: Double? = null,
    val gpa: Double? = null,
    val excellent: Int = 0,
)

@Serializable
data class GradeTerm(
    val name: String,
    val label: String,
    val items: List<GradeItem>,
    val stat: GradeStat,
)

@Serializable
data class Grades(
    val terms: List<GradeTerm> = emptyList(),
    val stat: GradeStat = GradeStat(),
)
