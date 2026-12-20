package com.luolit.app.core.data.jw

import com.luolit.app.core.model.Exam
import com.luolit.app.core.model.GradeItem
import com.luolit.app.core.model.GradeStat
import com.luolit.app.core.model.GradeStats
import com.luolit.app.core.model.GradeTerm
import com.luolit.app.core.model.Grades
import com.luolit.app.core.model.Lesson
import com.luolit.app.core.model.Snapshot
import com.luolit.app.core.model.Span
import com.luolit.app.core.model.Term
import com.luolit.app.core.model.TermCode
import com.luolit.app.core.model.TimetableData
import com.luolit.app.core.model.User
import com.luolit.app.core.model.Week
import com.luolit.app.core.model.WeekDay
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.JsonObject
import com.luolit.app.core.data.net.ApiException
import com.luolit.app.core.data.net.LitApi

/**
 * 把教务接口的原始数据整理成 UI 直接可用的模型。
 *
 * 规则与旧版 DataService.java 保持一致：周次、学期区间、课表分周、成绩统计都沿用同一套算法，
 * 这样新旧两版对同一份教务数据给出的结果不会打架。
 */
object DataService {

    private val FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")

    /**
     * 并发拉考试时的上限。
     *
     * 教务是老式 JSP 站点，并发太高会被当成异常流量；6 个足够把二十多个学期压到四五轮，
     * 又不会让服务端看到一串同时到达的请求。
     */
    private const val EXAM_CONCURRENCY = 6

    /** 周一锚点：周六、周日算作下一周。实现在 [WeekAnchor]，小组件共用同一份。 */
    fun anchorMonday(today: LocalDate): LocalDate = WeekAnchor.anchorMonday(today)

    data class RefreshResult(val snapshot: Snapshot, val refreshedExamTerms: Set<String>) {
        fun withCachedExams(cached: Snapshot?): Snapshot {
            val id = snapshot.user.id
            if (cached == null || id.isBlank() || !id.equals(cached.user.id, ignoreCase = true)) {
                return snapshot
            }
            val previousExams = cached.data.exams.filter { it.term !in refreshedExamTerms }
            if (previousExams.isEmpty()) return snapshot
            val exams = (snapshot.data.exams + previousExams)
                .distinctBy { listOf(it.term, it.date, it.startTime, it.course) }
                .sortedWith(compareBy({ it.date }, { it.startMinute }, { it.course }))
            return snapshot.copy(data = snapshot.data.copy(exams = exams))
        }
    }

    suspend fun build(cookie: String): RefreshResult {
        val api = LitApi(cookie)
        if (!api.alive()) throw ApiException(true, "登录态已失效，请重新登录")

        val today = LocalDate.now()
        val monday0 = anchorMonday(today)

        var weekNo = 0
        var termCode = ""
        val map = api.monthWeekMap(monday0)
        val row = map[monday0.toString()]
        if (row != null) {
            weekNo = LitApi.int(row, "zc")
            termCode = LitApi.str(row, "xnxqdm")
        } else {
            var off = 1
            while (off < 32 && weekNo == 0) {
                for (probe in listOf(monday0.plusDays(off.toLong()), monday0.minusDays(off.toLong()))) {
                    val hit = map[probe.toString()] ?: continue
                    val zc = LitApi.str(hit, "zc")
                    if (TermCode.isDigits(zc)) {
                        val delta = Math.floorDiv(ChronoUnit.DAYS.between(probe, monday0), 7L).toInt()
                        weekNo = LitApi.int(hit, "zc") + delta
                        termCode = LitApi.str(hit, "xnxqdm")
                        break
                    }
                }
                off++
            }
        }
        if (termCode.isEmpty()) termCode = guessTerm(api, today)

        val span = termSpan(api, termCode, today)
        val spanStart = if (span[0].isBefore(monday0)) span[0] else monday0
        val spanEnd = if (span[1].isAfter(monday0.plusDays(6))) span[1] else monday0.plusDays(6)

        // 课表、成绩、学期列表互不依赖，一起发出去。以前是三次串行等待。
        val (lessons, gradeRows, historyTerms) = coroutineScope {
            val lessonsAsync = async {
                api.calendar(spanStart, spanEnd).mapNotNull { toLesson(it) }.sortedWith(
                    compareBy({ it.date }, { it.startSection }, { it.course })
                )
            }
            val gradesAsync = async { api.grades() }
            val termsAsync = async {
                runCatching { api.terms(24) }
                    .onFailure { if (it.isAuthOrCancel()) throw it }
                    .getOrNull()
                    .orEmpty()
            }
            Triple(lessonsAsync.await(), gradesAsync.await(), termsAsync.await())
        }

        val weeks = buildWeeks(lessons, monday0, weekNo)

        // 考试：当前学期 + 历史学期一起拉，支持「考试」页按学期切换。
        // 每个学期用它自己的起止区间调日历接口，筛 lx=ks 事件。
        //
        // 这里是整个刷新里请求数最多的一段（历史学期能有二十多个），所以并发拉、限流 6。
        // 串行的话光这一段就要二十多个往返，冷启动的等待感基本都来自它。
        val termCodes = LinkedHashSet<String>().apply {
            add(termCode)
            addAll(historyTerms)
        }
        val examsByTerm = coroutineScope {
            val gate = Semaphore(EXAM_CONCURRENCY)
            termCodes.map { code ->
                async {
                    if (code.isBlank()) return@async null
                    val start = termStart(code) ?: return@async null
                    gate.withPermit {
                        runCatching { api.examEvents(start, start.plusMonths(6)) }
                            .onFailure { if (it.isAuthOrCancel()) throw it }
                            .getOrNull()
                            ?.let { events -> code to events.map { toExam(it, code) } }
                    }
                }
            }.awaitAll().filterNotNull().toMap()
        }

        val data = TimetableData(
            term = Term(termCode, termLabel(termCode)),
            currentWeek = weekNo,
            today = today.toString(),
            span = Span(spanStart.toString(), spanEnd.toString()),
            weeks = weeks,
            grades = buildGrades(gradeRows),
            exams = examsByTerm.values.flatten().distinctBy { listOf(it.date, it.startTime, it.course) }.sortedWith(
                compareBy({ it.date }, { it.startMinute }, { it.course })
            ),
            fetchedAt = LocalDateTime.now().format(FMT),
            source = "app",
        )

        val first = gradeRows.firstOrNull()
        val user = if (first != null) {
            User(LitApi.str(first, "xsxm"), LitApi.str(first, "xsbh"))
        } else {
            User()
        }
        return RefreshResult(Snapshot(data, user), examsByTerm.keys)
    }

    // -- 周次 / 学期 ------------------------------------------------------ //

    private suspend fun guessTerm(api: LitApi, today: LocalDate): String {
        val counts = HashMap<String, Int>()
        var month = today.minusDays(100).withDayOfMonth(1)
        repeat(4) {
            runCatching { api.monthWeekMap(month) }
                .onFailure { if (it.isAuthOrCancel()) throw it }
                .getOrNull()
                ?.values
                ?.forEach { row ->
                    val code = LitApi.str(row, "xnxqdm")
                    if (code.isNotEmpty()) counts[code] = (counts[code] ?: 0) + 1
                }
            month = month.plusMonths(1)
        }
        return counts.maxByOrNull { it.value }?.key.orEmpty()
    }

    private suspend fun termSpan(api: LitApi, termCode: String, today: LocalDate): Array<LocalDate> {
        var start = termStart(termCode) ?: today.withDayOfMonth(1).minusDays(60)
        val days = ArrayList<LocalDate>()
        var seen = false
        var misses = 0
        var month = start.withDayOfMonth(1)
        for (i in 0 until 10) {
            val table = runCatching { api.monthWeekMap(month) }
                .onFailure { if (it.isAuthOrCancel()) throw it }
                .getOrNull()
                ?: break
            val hits = table.entries.mapNotNull { entry ->
                if (LitApi.str(entry.value, "xnxqdm") == termCode) {
                    runCatching { LocalDate.parse(entry.key) }.getOrNull()
                } else {
                    null
                }
            }
            if (hits.isNotEmpty()) {
                seen = true
                misses = 0
                days.addAll(hits)
            } else if (seen) {
                misses++
                if (misses >= 2) break
            }
            month = month.plusMonths(1)
        }
        if (days.isEmpty()) {
            return arrayOf(today.minusDays(120), today.plusDays(120))
        }
        return arrayOf(days.min(), days.max())
    }

    private fun termStart(termCode: String): LocalDate? = TermCode.startOf(termCode)

    fun termLabel(code: String): String = TermCode.label(code)

    fun termLabelFromName(name: String): String = TermCode.labelFrom(name)

    // -- 课表 -------------------------------------------------------------- //

    private fun buildWeeks(lessons: List<Lesson>, monday0: LocalDate, weekNo: Int): List<Week> {
        val byWeek = sortedMapOf<Int, MutableList<Lesson>>()
        for (lesson in lessons) {
            if (lesson.weekNumber <= 0) continue
            byWeek.getOrPut(lesson.weekNumber) { mutableListOf() }.add(lesson)
        }
        if (byWeek.isEmpty()) return emptyList()

        val mondays = HashMap<Int, LocalDate>()
        for ((week, list) in byWeek) {
            val counts = HashMap<LocalDate, Int>()
            for (lesson in list) {
                val lessonDate = LocalDate.parse(lesson.date)
                val monday = lessonDate.minusDays((lessonDate.dayOfWeek.value - 1).toLong())
                counts[monday] = (counts[monday] ?: 0) + 1
            }
            // 一周里同一天可能有多节课，取开课最多的那天当这周的周一。
            // 兜底 monday0：counts 由 list 派生，list 必非空，但这里不靠「必非空」的
            // 推理保证不崩 —— 以后上面改了过滤条件，这里也不会变成 NPE。
            mondays[week] = counts.maxByOrNull { it.value }?.key ?: monday0
        }

        val base = if (weekNo > 0) weekNo else 1
        val low = byWeek.firstKey()
        val high = byWeek.lastKey()
        val out = ArrayList<Week>()
        for (w in low..high) {
            val monday = mondays[w] ?: monday0.plusWeeks((w - base).toLong())
            val days = (0 until 7).map { i ->
                val date = monday.plusDays(i.toLong())
                WeekDay(date.toString(), i + 1)
            }
            val items = byWeek[w].orEmpty()
                .sortedWith(compareBy({ it.date }, { it.startSection }, { it.course }))
            out.add(Week(w, monday.toString(), monday.plusDays(6).toString(), days, items))
        }
        return out
    }

    /** 日历 lx=ks 事件 → 考试模型。 */
    private fun toExam(row: JsonObject, termCode: String): Exam {
        val date = LitApi.str(row, "qsrq").take(10).ifBlank { LitApi.str(row, "jsrq").take(10) }
        // 学期看这条记录自己的日期，不看「这一批是为哪个学期拉的」：
        // 一次日历请求的区间可能跨学期，沿用循环变量会把 2025 年 6 月的考试
        // 标成 2025-2026 第二学期，用户按学期筛选时就找不到它。
        val term = runCatching { LocalDate.parse(date) }.getOrNull()
            ?.let { TermCode.ofDate(it) }
            ?: termCode
        return Exam(
            date = date,
            startTime = shorten(LitApi.str(row, "qssj")),
            endTime = shorten(LitApi.str(row, "jssj")),
            course = LitApi.str(row, "kcmc").ifBlank { "-" },
            place = LitApi.str(row, "jxcdmc").ifBlank { "待定" },
            seat = LitApi.str(row, "zwh").takeIf { it != "0" && it.isNotBlank() }?.let { "座位 $it" }.orEmpty(),
            week = LitApi.str(row, "zc").takeIf { it.isNotBlank() }?.let { "第 $it 周" }.orEmpty(),
            teacher = LitApi.str(row, "teaxms"),
            term = term,
        )
    }

    private fun toLesson(row: JsonObject): Lesson? {
        if (LitApi.str(row, "lx") != "kb") return null
        val rawDay = LitApi.str(row, "qsrq")
        val code = LitApi.str(row, "jcdm")
        if (rawDay.length < 10 || code.isEmpty()) return null
        val day = runCatching { LocalDate.parse(rawDay.substring(0, 10)) }.getOrNull() ?: return null
        val se = parseSections(code)
        if (se[0] == 0) return null

        val xq = LitApi.str(row, "xq")
        return Lesson(
            date = day.toString(),
            weekday = if (TermCode.isDigits(xq)) xq.toInt() else day.dayOfWeek.value,
            startTime = shorten(LitApi.str(row, "qssj")),
            endTime = shorten(LitApi.str(row, "jssj")),
            startSection = se[0],
            endSection = se[1],
            periods = maxOf(1, se[1] - se[0] + 1),
            course = LitApi.str(row, "kcmc"),
            teacher = LitApi.str(row, "teaxms"),
            place = placeOf(LitApi.str(row, "jxcdmc"), LitApi.str(row, "xqmc")),
            week = LitApi.int(row, "zc"),
        )
    }

    private fun placeOf(room: String, campus: String): String = when {
        campus.isNotEmpty() && room.isNotEmpty() && !room.contains(campus) -> "$campus $room"
        room.isNotEmpty() -> room
        else -> if (campus.isEmpty()) "地点待定" else campus
    }

    private fun parseSections(code: String): IntArray {
        val digits = TermCode.digits(code)
        return when {
            digits.length >= 4 -> intArrayOf(
                digits.substring(0, 2).toIntOrNull() ?: 0,
                digits.substring(2, 4).toIntOrNull() ?: 0,
            )
            digits.length == 2 -> {
                val n = digits.toIntOrNull() ?: 0
                intArrayOf(n, n)
            }
            else -> intArrayOf(0, 0)
        }
    }

    // -- 成绩 -------------------------------------------------------------- //

    /** 解析成绩接口原始行；成绩 Repository 也复用同一套口径。 */
    fun buildGrades(rows: List<JsonObject>): Grades {
        val terms = sortedMapOf<String, MutableList<JsonObject>>(compareByDescending { it })
        for (row in rows) {
            val name = LitApi.str(row, "xnxqmc").ifBlank { "未知学期" }
            terms.getOrPut(name) { mutableListOf() }.add(row)
        }

        val termList = terms.map { (name, list) ->
            val items = list.sortedBy { LitApi.str(it, "kcmc") }.map { r ->
                val score = LitApi.num(r, "zcjfs")
                GradeItem(
                    course = LitApi.str(r, "kcmc").ifBlank { "-" },
                    credit = round2(LitApi.num(r, "xf") ?: 0.0),
                    score = score,
                    scoreText = if (score == null) LitApi.str(r, "cjfsmc") else "",
                    gp = LitApi.num(r, "cjjd"),
                )
            }
            GradeTerm(name, termLabelFromName(name), items, statOf(items))
        }

        val all = termList.flatMap { it.items }
        return Grades(termList, statOf(all))
    }

    /**
     * 一组课程的汇总：门数、学分、优秀门数。
     *
     * 口径见 [GradeStats]：优秀只看百分制成绩 ≥ 90，优/良/合格这类非百分制不算 ——
     * 把「优」折算成 90 是在编数据，不如不统计。
     */
    private fun statOf(items: List<GradeItem>): GradeStat = GradeStats.statOf(items)

    // -- 小工具 ------------------------------------------------------------ //

    private fun Throwable.isAuthOrCancel(): Boolean =
        this is CancellationException || (this is ApiException && auth)

    fun round2(v: Double): Double = Math.round(v * 100.0) / 100.0

    private fun shorten(time: String): String = if (time.length >= 5) time.substring(0, 5) else ""
}
