package com.luolit.app.core.model

import kotlinx.datetime.LocalDate
import kotlinx.datetime.number

/** 教务学期代码的解析、归一化、标签与日期推算。 */
object TermCode {
    fun isDigits(value: String): Boolean = value.isNotEmpty() && value.all { it.isDigit() }

    private data class Parts(val startYear: Int, val half: Int)

    private fun parts(code: String): Parts? {
        val text = code.trim()
        if (text.isEmpty()) return null
        val chunks = text.split("-")
        if (chunks.size == 3) {
            if (!isDigits(chunks[0]) || (chunks[2] != "1" && chunks[2] != "2")) return null
            return Parts(chunks[0].toIntOrNull() ?: return null, chunks[2].toInt())
        }
        if (chunks.size == 1 && text.length == 6 && isDigits(text)) {
            val year = text.substring(0, 4).toIntOrNull() ?: return null
            val half = text[5].digitToIntOrNull() ?: return null
            if (half != 1 && half != 2) return null
            return Parts(year, half)
        }
        return null
    }

    /** 归一化为 YYYY-YYYY-S1/S2；无法识别时原样返回。 */
    fun key(code: String): String {
        val text = code.trim()
        val p = parts(text) ?: return text
        return "${p.startYear}-${p.startYear + 1}-S${p.half}"
    }

    fun label(code: String): String {
        val p = parts(code) ?: return ""
        return "${p.startYear}-${p.startYear + 1} 学年${if (p.half == 1) "第一" else "第二"}学期"
    }

    /**
     * 筛选胶囊上的极简标签，如 `26–27 秋`；无法识别则原样返回归一化后的键。
     *
     * 顶部筛选条一行要放下 4~6 个学期，`2026-2027 学年第一学期` 这种全称会把整行撑爆；
     * 缩成「学年 + 秋/春」既够辨认，又不会挤。考试页与成绩页共用这一份，
     * 否则同一个学期在两个页面是两种写法。
     */
    fun chipLabel(code: String): String {
        val key = key(code)
        // parts() 只认原始写法（`2026-2027-1` / `202601`），归一化后的键带 `S` 前缀，
        // 所以这里按归一化格式再解一次
        val match = Regex("(\\d{4})-(\\d{4})-S([12])").matchEntire(key) ?: return key
        val (start, _, half) = match.destructured
        val short = start.toInt() % 100
        val next = (start.toInt() + 1) % 100
        val season = if (half == "1") "秋" else "春"
        return "${short.toString().padStart(2, '0')}–${next.toString().padStart(2, '0')} $season"
    }

    fun labelFrom(name: String): String {
        val p = parts(name)
        if (p != null) return label(name)
        return name.ifBlank { "未知学期" }
    }

    fun ofDate(date: LocalDate): String {
        val month = date.month.number
        val startYear = if (month >= 8) date.year else date.year - 1
        val half = if (month >= 8 || month <= 1) 1 else 2
        return "${startYear.toString().padStart(4, '0')}0$half"
    }

    fun startOf(code: String): LocalDate? {
        val p = parts(code) ?: return null
        val year = if (p.half == 1) p.startYear else p.startYear + 1
        return runCatching { LocalDate(year, if (p.half == 1) 8 else 2, 1) }.getOrNull()
    }

    private fun order(key: String): Long {
        val match = Regex("(\\d{4})-(\\d{4})-S([12])").matchEntire(key) ?: return Long.MIN_VALUE
        val (year, _, half) = match.destructured
        return year.toLong() * 10 + half.toLong()
    }

    fun merge(primary: List<String>, secondary: List<String>): List<String> =
        (primary + secondary)
            .map { key(it) }
            .filter { it.isNotBlank() }
            .distinct()
            .sortedWith(compareByDescending<String> { order(it) }.thenBy { it })
}
