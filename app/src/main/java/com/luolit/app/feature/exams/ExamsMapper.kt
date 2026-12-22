package com.luolit.app.feature.exams

import com.luolit.app.core.data.jw.ManualExam
import com.luolit.app.core.model.Exam
import com.luolit.app.core.model.TermCode
import com.luolit.app.core.model.Week
import com.luolit.app.core.model.weekdayLabelOfIso
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlinx.datetime.toKotlinLocalDate

private val TERM_KEY = Regex("(\\d{4})-(\\d{4})-S([12])")

/**
 * 教务考次 + 手动记录 + 页面选择 → 考试页 UI 状态。
 *
 * 合并规则只有一处：[ManualExam.merge]。同一场考试手动那条会被教务覆盖，
 * 手动与手动之间互不吞掉 —— 页面自己再排一遍或再查一次重，都会和概览页的
 * 「下一场考试」、同步包导出的顺序对不上。
 *
 * @param today 抽成参数是为了单测能固定「今天」，否则倒计时文案没法断言。
 */
fun examsUiStateOf(
    fetched: List<Exam>,
    manual: List<Exam>,
    selectedTerm: String,
    isLoading: Boolean = false,
    isRefreshing: Boolean = false,
    readOnly: Boolean = false,
    error: String? = null,
    today: LocalDate = LocalDate.now(),
    weeks: List<Week> = emptyList(),
): ExamsUiState {
    val merged = ManualExam.merge(fetched, manual)
    // 学期键统一归一化：`202601` 与 `2026-2027-S1` 在教务里并存，不归一会分到两组
    val keys = TermCode.merge(merged.map { it.term }, emptyList())
    val active = if (selectedTerm.isNotBlank() && keys.contains(selectedTerm)) selectedTerm else ""
    val visible = if (active.isBlank()) merged else merged.filter { TermCode.key(it.term) == active }
    val byTerm = visible.groupBy { TermCode.key(it.term) }
    // 学期按时间倒序（[TermCode.merge] 已经排好），没填学期的垫底
    val ordered = keys.filter { byTerm.containsKey(it) } + listOf("").filter { byTerm.containsKey("") }

    return ExamsUiState(
        isLoading = isLoading,
        isRefreshing = isRefreshing,
        readOnly = readOnly,
        selectedTerm = active,
        termOptions = keys.map { key ->
            ExamTermOptionUi(
                key = key,
                title = TermCode.chipLabel(key),
                count = merged.count { TermCode.key(it.term) == key },
            )
        },
        groups = ordered.map { key ->
            ExamTermUi(
                key = key,
                title = if (key.isBlank()) "未填学期" else termTitle(key),
                exams = byTerm.getValue(key).map { it.toItem(today) },
            )
        },
        total = merged.size,
        currentTerm = TermCode.key(TermCode.ofDate(today.toKotlinLocalDate())),
        weeks = weeks.map { week ->
            val monday = runCatching { LocalDate.parse(week.monday) }.getOrNull()
            ExamWeekUi(
                no = week.no,
                label = if (monday == null) {
                    "第 ${week.no} 周"
                } else {
                    "第 ${week.no} 周 · ${monday.monthValue}/${monday.dayOfMonth}"
                },
                monday = week.monday,
            )
        },
        error = error,
    )
}

/**
 * 分组标题。
 *
 * 不用 `TermCode.label`：它只认 `202601` 与 `2026-2027-1` 两种写法，
 * 而分组键已经被 [TermCode.key] 归一成 `2026-2027-S1`，喂回去会拿不到标签。
 */
private fun termTitle(key: String): String {
    val match = TERM_KEY.matchEntire(key) ?: return key
    val (start, end, half) = match.destructured
    return "$start-$end 学年${if (half == "1") "第一" else "第二"}学期"
}

/**
 * 表单里的学期胶囊：已有学期 + 当前学期 + 正在编辑的那个（它可能还没有任何考试）。
 *
 * 顺序必须和列表一致（[TermCode.merge] 的时间倒序）。这条在真机上踩过：
 * 早先是把额外学期**追加**到末尾，新建时默认选中的当前学期就排到了屏幕外，
 * 用户看到一排都没高亮的胶囊，以为学期没填。
 */
fun termChoicesOf(
    options: List<ExamTermOptionUi>,
    currentTerm: String,
    selected: String,
): List<ExamTermOptionUi> {
    val byKey = options.associateBy { it.key }
    val keys = TermCode.merge(options.map { it.key } + listOf(currentTerm, selected), emptyList())
    return keys.map { key -> byKey[key] ?: ExamTermOptionUi(key = key, title = TermCode.chipLabel(key), count = 0) }
}

/** 副标题：筛选态要说清「筛出来几场 / 一共几场」，否则和列表内容打架。 */
fun examsSubtitleOf(state: ExamsUiState): String = when {
    state.total == 0 -> "教务只发布公共课，专业课可以自己记"
    state.selectedTerm.isBlank() -> "共 ${state.total} 场"
    else -> {
        // 选了历史学期还写「本学期」会让人以为筛选没生效
        val scope = if (state.selectedTerm == state.currentTerm) "本学期" else "该学期"
        "$scope ${state.groups.sumOf { it.exams.size }} 场 · 全部 ${state.total} 场"
    }
}

private fun Exam.toItem(today: LocalDate): ExamItemUi {
    // 脏数据（日期空、格式不对）不能让整页崩掉：解析不了就只丢倒计时
    val date = runCatching { LocalDate.parse(this.date) }.getOrNull()
    val days = date?.let { ChronoUnit.DAYS.between(today, it).toInt() }
    return ExamItemUi(
        id = id,
        course = course,
        dateLabel = date?.let { "${it.monthValue}月${it.dayOfMonth}日 ${weekdayLabelOfIso(it.dayOfWeek.value)}" }
            ?: this.date.ifBlank { "日期未定" },
        timeLabel = when {
            startTime.isBlank() && endTime.isBlank() -> "时间待定"
            else -> listOf(startTime, endTime).joinToString("-") { it.ifBlank { "待定" } }
        },
        place = place,
        seat = seat,
        note = note,
        relative = when {
            days == null -> ""
            days < 0 -> "已结束"
            days == 0 -> "今天"
            days == 1 -> "明天"
            else -> "$days 天后"
        },
        manual = manual,
        isPast = days != null && days < 0,
        rawDate = this.date,
        rawStartTime = startTime,
        rawEndTime = endTime,
        rawTerm = TermCode.key(term),
    )
}
