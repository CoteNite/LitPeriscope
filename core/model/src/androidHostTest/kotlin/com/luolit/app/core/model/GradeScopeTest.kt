package com.luolit.app.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 成绩页「当前显示范围」的逻辑测试。
 *
 * 页面只有一排胶囊：最左「全部」，其余是各学期，外加一个搜索框。这几条规则容易写错
 * 又不容易一眼看出来，所以单独立测：
 *  - 空串必须等价于「全部」，不能变成「一个学期都没选中」；
 *  - 存下来的学期被新数据淘汰后不能显示空白页；
 *  - 统计口径要跟着显示范围走，别出现四宫格写累计、下面写单学期。
 */
class GradeScopeTest {

    private fun term(name: String, vararg courses: String): GradeTerm {
        val items = courses.map { GradeItem(course = it, credit = 2.0, score = 85.0, gp = 3.5) }
        return GradeTerm(name = name, label = name, items = items, stat = GradeStats.statOf(items))
    }

    private val terms = listOf(
        term("2025-2026-2", "高等数学", "大学英语"),
        term("2025-2026-1", "线性代数"),
    )

    private val keys = listOf("2025-2026-S2", "2025-2026-S1")

    // --- 生效学期 ---------------------------------------------------------

    @Test
    fun `选中的学期存在时原样生效`() {
        assertEquals("2025-2026-S1", activeGradeTerm(keys, "2025-2026-S1"))
    }

    @Test
    fun `没选过时回到全部学期`() {
        assertEquals("", activeGradeTerm(keys, ""))
    }

    @Test
    fun `存下的学期已不存在时回到全部而不是最近学期`() {
        // 换账号、教务撤了学期：默认视图应是全貌，不该悄悄缩成某一个学期
        assertEquals("", activeGradeTerm(keys, "2020-2021-S1"))
    }

    @Test
    fun `学期列表为空时回到全部学期`() {
        assertEquals("", activeGradeTerm(emptyList(), "2025-2026-S1"))
    }

    // --- 过滤 -------------------------------------------------------------

    @Test
    fun `全部学期返回所有学期`() {
        val shown = visibleGradeTerms(terms, activeTerm = "", query = "")
        assertEquals(2, shown.size)
    }

    @Test
    fun `选中学期时只返回该学期`() {
        val shown = visibleGradeTerms(terms, activeTerm = "2025-2026-S1", query = "")
        assertEquals(1, shown.size)
        assertEquals("2025-2026-1", shown.first().name)
    }

    @Test
    fun `成绩接口的写法与归一后的键能对上`() {
        // 成绩接口给的是 2025-2026-2 这种写法，比较前必须归一化
        val shown = visibleGradeTerms(terms, activeTerm = "2025-2026-S2", query = "")
        assertEquals("2025-2026-2", shown.single().name)
    }

    @Test
    fun `选中学期里搜索只在该学期内生效`() {
        val shown = visibleGradeTerms(terms, activeTerm = "2025-2026-S2", query = "线性")
        assertTrue(shown.isEmpty())
    }

    @Test
    fun `搜索命中时只留命中的课程而不是整个学期`() {
        val shown = visibleGradeTerms(terms, activeTerm = "", query = "英语")
        assertEquals(1, shown.size)
        assertEquals(1, shown.first().items.size)
        assertEquals("大学英语", shown.first().items.first().course)
    }

    @Test
    fun `一门都没命中的学期整块不显示`() {
        val shown = visibleGradeTerms(terms, activeTerm = "", query = "不存在的课")
        assertTrue(shown.isEmpty())
    }

    // --- 统计口径 ---------------------------------------------------------

    private val overall = GradeStat(courses = 99, credit = 108.5, excellent = 42)

    private fun statOf(query: String = "", activeTerm: String = ""): GradeStat? {
        val visible = visibleGradeTerms(terms, activeTerm, query)
        return gradeStatFor(visible, activeTerm, query, overall)
    }

    @Test
    fun `全部学期用累计口径`() {
        assertEquals(overall, statOf())
    }

    @Test
    fun `选了学期就用该学期口径`() {
        // 曾经这里仍显示累计的 108.5 学分 / 53 门，和下面「13 门 · 28 学分」自相矛盾
        val stat = statOf(activeTerm = "2025-2026-S1")
        assertEquals(1, stat?.courses)
        assertEquals(2.0, stat!!.credit, 0.001)
    }

    @Test
    fun `学期不存在时统计为空而不是退回累计`() {
        assertNull(statOf(activeTerm = "2020-2021-S1"))
    }

    @Test
    fun `搜索时统计只算命中课程`() {
        // 副标题写「按当前显示范围统计」，就不能列表 1 门、上面写 99 门
        val stat = statOf(query = "英语")
        assertEquals(1, stat?.courses)
        assertEquals(2.0, stat!!.credit, 0.001)
        assertEquals(85.0, stat.avg!!, 0.001)
    }

    @Test
    fun `搜索无结果时统计为空`() {
        assertNull(statOf(query = "不存在的课"))
    }

    // --- 显示名 -----------------------------------------------------------

    @Test
    fun `通识选修的 m x 前缀只在显示时去掉`() {
        assertEquals("《论语》精读", GradeStats.displayCourse("m《论语》精读"))
        assertEquals("摄影基础与鉴赏（线下）", GradeStats.displayCourse("x摄影基础与鉴赏（线下）"))
    }

    @Test
    fun `以字母开头的正常课名不受影响`() {
        // 前缀判定要求紧跟非 ASCII 字符，Math / Java 这类课不能被截掉首字母
        assertEquals("Math Analysis", GradeStats.displayCourse("Math Analysis"))
        assertEquals("Java程序设计", GradeStats.displayCourse("Java程序设计"))
        assertEquals("m", GradeStats.displayCourse("m"))
    }
}
