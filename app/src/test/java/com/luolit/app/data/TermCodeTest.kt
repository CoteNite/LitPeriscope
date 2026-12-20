package com.luolit.app.data

import com.luolit.app.core.model.TermCode
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.plus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 学期代码的解析与反推。
 *
 * 重点是 [TermCode.ofDate]：考试的学期标注原先跟着「这次请求是为哪个学期发的」走，
 * 一次日历请求跨学期时会把 6 月的考试挂到下一个学年，测试守住这条边界。
 */
class TermCodeTest {

    @Test
    fun `六位数字与横线写法归一到同一个键`() {
        assertEquals("2026-2027-S1", TermCode.key("202601"))
        assertEquals("2026-2027-S1", TermCode.key("2026-2027-1"))
        assertEquals("2025-2026-S2", TermCode.key("202502"))
        assertEquals("2025-2026-S2", TermCode.key("2025-2026-2"))
    }

    @Test
    fun `秋季学期从八月延续到次年一月`() {
        assertEquals("202501", TermCode.ofDate(LocalDate(2025, 8, 1)))
        assertEquals("202501", TermCode.ofDate(LocalDate(2025, 12, 25)))
        assertEquals("202501", TermCode.ofDate(LocalDate(2026, 1, 22)))
        assertEquals("202501", TermCode.ofDate(LocalDate(2026, 1, 31)))
    }

    @Test
    fun `春季学期从二月到七月`() {
        assertEquals("202502", TermCode.ofDate(LocalDate(2026, 2, 1)))
        assertEquals("202502", TermCode.ofDate(LocalDate(2026, 7, 15)))
    }

    @Test
    fun `六月末的考试属于当学年第二学期而不是下一学年`() {
        // 曾经被标成 202502（2025-2026 第二学期），实际是 2024-2025 第二学期
        val code = TermCode.ofDate(LocalDate(2025, 6, 30))
        assertEquals("202402", code)
        assertEquals("2024-2025 学年第二学期", TermCode.label(code))
    }

    @Test
    fun `春季学期的起始日算在次年二月`() {
        assertEquals(LocalDate(2024, 8, 1), TermCode.startOf("202401"))
        assertEquals(LocalDate(2025, 2, 1), TermCode.startOf("202402"))
        assertEquals(LocalDate(2026, 2, 1), TermCode.startOf("202502"))
        // 成绩接口的写法要算成同一个起点
        assertEquals(TermCode.startOf("202502"), TermCode.startOf("2025-2026-2"))
    }

    @Test
    fun `筛选胶囊用极简学期标签`() {
        // 考试页与成绩页共用：一行要放下 4~6 个学期，全称会把整行撑爆
        assertEquals("25–26 秋", TermCode.chipLabel("202501"))
        assertEquals("25–26 春", TermCode.chipLabel("202502"))
        assertEquals("25–26 春", TermCode.chipLabel("2025-2026-2"))
        assertEquals("26–27 秋", TermCode.chipLabel("202601"))
        // 归一化后的键也要认得（成绩页的学期选项就是键）
        assertEquals("26–27 秋", TermCode.chipLabel("2026-2027-S1"))
        // 无法识别的原样返回，不吞掉信息
        assertEquals("未知", TermCode.chipLabel("未知"))
    }

    @Test
    fun `反推出来的学期落在自己的起止区间内`() {
        for (date in listOf(
            LocalDate(2024, 12, 19),
            LocalDate(2025, 1, 10),
            LocalDate(2025, 6, 30),
            LocalDate(2026, 1, 22),
            LocalDate(2026, 7, 1),
        )) {
            val code = TermCode.ofDate(date)
            val start = TermCode.startOf(code)!!
            val nextStart = start.plus(6, DateTimeUnit.MONTH)
            assertEquals("起始日反推应回到同一个学期", code, TermCode.ofDate(start))
            assertTrue("$date 早于 $code 的起始日 $start", date >= start)
            assertTrue("$date 超出 $code 的区间 $nextStart", date < nextStart)
        }
    }
}
