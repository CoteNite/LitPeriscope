package com.luolit.app.core.model

/**
 * 绩点口径与优秀课程判定。
 *
 * ## GPA（教务口径）
 * 算式：`Σ(学分 × 课程绩点) / Σ学分`，但**分母不含通识选修课**（线上慕课、线下公选）。
 * 这些课成绩普遍偏高，混进去会把 GPA 抬高 0.05~0.23，与教务页面对不上。
 *
 * 成绩接口不返回课程类别，只能按本校教务的命名约定从前缀识别：
 *  - `m…` 线上慕课（如 `m《论语》精读`）
 *  - `x…` 线下公选（如 `x摄影基础与鉴赏（线下）`）
 *
 * 判定要求前缀后紧跟非 ASCII 字符（中文/书名号），避免误伤 `Math…`；
 * 0 学分课程（入学教育）本来就不参与加权。
 *
 * ## 优秀课程
 * **百分制 ≥ 90 算优秀**；只有绩点（gp）没分数时按 `gp >= 4.0` 兜底（4.0 通常对应 90 分）。
 * 优/良/合格这类非百分制不算 —— 把「优」折算成 90 是在编数据。
 */
object GradeStats {

    /** 优秀线：百分制成绩 ≥ 90。 */
    const val EXCELLENT_LINE = 90.0

    /** 绩点兜底线：4.0 通常对应百分制 90 分。 */
    const val EXCELLENT_GP_LINE = 4.0

    /** 是否为不计入 GPA 的通识选修课。 */
    fun isGeneralElective(course: String): Boolean {
        if (course.length < 2) return false
        val head = course[0]
        if (head != 'm' && head != 'x') return false
        return course[1].code > 0x7F
    }

    /** 该课程是否计入 GPA：有学分、有绩点、不是通识选修。 */
    fun counted(item: GradeItem): Boolean =
        item.credit > 0 && item.gp != null && !isGeneralElective(item.course)

    /**
     * 界面展示用的课名：去掉通识选修的 `m`/`x` 前缀。
     *
     * 前缀只对统计有意义（区分是否计入 GPA），对用户是噪音 —— 列表里出现「m《论语》精读」
     * 会被当成数据错误。判定与 [isGeneralElective] 同源，避免两套规则各走各的。
     */
    fun displayCourse(course: String): String =
        if (isGeneralElective(course)) course.substring(1) else course

    /** 教务口径的加权平均绩点；没有可计入的课程时返回 null。 */
    fun gpa(items: List<GradeItem>): Double? {
        var credit = 0.0
        var sum = 0.0
        for (item in items) {
            if (!counted(item)) continue
            credit += item.credit
            sum += item.credit * (item.gp ?: 0.0)
        }
        return if (credit > 0) sum / credit else null
    }

    /** 加权均分：只算有百分制成绩的课。 */
    fun average(items: List<GradeItem>): Double? {
        var credit = 0.0
        var sum = 0.0
        for (item in items) {
            val s = item.score ?: continue
            credit += item.credit
            sum += item.credit * s
        }
        return if (credit > 0) sum / credit else null
    }

    /** 这门课是否达到优秀。优先看分数，没分数看绩点。 */
    fun isExcellent(item: GradeItem): Boolean {
        val score = item.score
        if (score != null) return score >= EXCELLENT_LINE
        val gp = item.gp ?: return false
        return gp >= EXCELLENT_GP_LINE
    }

    /** 一组课程里的优秀门数。 */
    fun excellentCount(items: List<GradeItem>): Int = items.count { isExcellent(it) }

    /**
     * 一组课程的汇总统计。
     *
     * 学期统计、全部统计、搜索后的统计都走这里，避免三处各算一遍、口径悄悄分叉。
     */
    fun statOf(items: List<GradeItem>): GradeStat {
        var credit = 0.0
        for (item in items) credit += item.credit
        return GradeStat(
            courses = items.size,
            credit = round2(credit),
            avg = average(items)?.let(::round2),
            gpa = gpa(items)?.let(::round2),
            excellent = excellentCount(items),
        )
    }

    private fun round2(value: Double): Double = Math.round(value * 100.0) / 100.0
}
