package com.luolit.app.shared.edu

import com.luolit.app.core.model.Lesson
import com.luolit.app.core.model.SchoolLesson
import com.luolit.app.core.model.Span
import com.luolit.app.core.model.Term
import com.luolit.app.core.model.TermCode
import com.luolit.app.core.model.TimetableData
import com.luolit.app.core.model.Week
import com.luolit.app.core.model.WeekAnchor
import com.luolit.app.core.model.WeekDay
import kotlin.math.abs
import kotlin.time.Clock
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.daysUntil
import kotlinx.datetime.minus
import kotlinx.datetime.plus
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

internal const val SCHOOL_TIMETABLE_HOST = "lljw.lit.edu.cn"
internal const val SCHOOL_TIMETABLE_ORIGIN = "https://$SCHOOL_TIMETABLE_HOST"
internal const val SCHOOL_MONTH_PATH = "/new/curMonthXnxq"
internal const val SCHOOL_CALENDAR_PATH = "/new/desktop/getCalendar"
internal const val SCHOOL_WELCOME_PATH = "/new/welcome.page"

/** 只读访问教务日历；教务会话决定数据归属，不从课表推断账号身份。 */
internal class SchoolTimetableService(
    private val transport: SchoolTimetableTransport,
    private val clock: Clock = Clock.System,
) : TimetableSource {

    /** 学校对未认证的 welcome.page 请求跳转到登录页；会话验证不需要成绩接口。 */
    override suspend fun verifySession(cookieHeader: String) {
        val page = responseBody(SchoolTimetableRequest(SCHOOL_WELCOME_PATH, cookieHeader))
        if (!page.contains("<html", ignoreCase = true)) unavailable()
    }

    override suspend fun fetchTimetable(cookieHeader: String): TimetableData {
        val today = clock.now().toLocalDateTime(SCHOOL_TIME_ZONE).date
        val anchor = WeekAnchor.anchorMonday(today)
        val mapping = mutableMapOf<LocalDate, TeachingDay>()
        loadMonth(anchor, cookieHeader, mapping)
        if ((0..6).none { mapping[anchor.shift(it)]?.let { day -> day.term.isNotEmpty() && day.week > 0 } == true }) {
            loadMonth(anchor.minus(1, DateTimeUnit.MONTH), cookieHeader, mapping)
            loadMonth(anchor.plus(1, DateTimeUnit.MONTH), cookieHeader, mapping)
        }

        val nearestDay = compareBy<TeachingDay>({ abs(anchor.daysUntil(it.date)) }, { it.date < anchor })
        val termCode = mapping[anchor]?.term?.takeIf(String::isNotEmpty)
            ?: mapping.values.asSequence()
                .filter { it.term.isNotEmpty() && abs(anchor.daysUntil(it.date)) <= 31 }
                .minWithOrNull(nearestDay)
                ?.term.orEmpty()
        // 教务未给出可用学期时，只拉锚点前后有限的日历，不把旧学期外推到今天。
        val termStart = TermCode.startOf(termCode)?.takeIf {
            anchor >= it.shift(-31) && anchor <= it.plus(6, DateTimeUnit.MONTH).shift(31)
        }
        val termEnd = termStart?.plus(6, DateTimeUnit.MONTH)?.shift(-1)
        var first = termStart ?: anchor.shift(-120)
        var last = termEnd ?: anchor.shift(120)
        if (termStart != null) {
            for (day in mapping.values) {
                if (day.term != termCode || abs(anchor.daysUntil(day.date)) > 62) continue
                first = minOf(first, day.date)
                last = maxOf(last, day.date)
            }
        }
        // 周末跳到下周一时，也能翻回含今天的自然周；学期边界两侧都保留。
        first = minOf(WeekAnchor.mondayOf(first), anchor.shift(-7))
        last = maxOf(WeekAnchor.mondayOf(last).shift(6), anchor.shift(13))
        val calendar = rows(
            SchoolTimetableRequest(
                path = SCHOOL_CALENDAR_PATH,
                cookieHeader = cookieHeader,
                formBody = "d1=${first}+00%3A00%3A00&d2=${last}+23%3A59%3A59",
            ),
        )
        val byMonday = mutableMapOf<LocalDate, MutableList<Lesson>>()
        for (element in calendar) {
            val row = element as? JsonObject ?: unavailable()
            val type = row.text("lx").ifEmpty { unavailable() }
            if (type != "kb") continue
            val parsed = SchoolLesson.parse(strict = true) { row.text(it) } ?: unavailable()
            if (parsed.date < first || parsed.date > last) unavailable()
            byMonday.getOrPut(WeekAnchor.mondayOf(parsed.date)) { mutableListOf() }.add(parsed.lesson)
        }
        // 空日历既可能来自无课的学生，也可能来自未认证的会话。
        if (byMonday.isEmpty()) verifySession(cookieHeader)

        val reference = mapping.values.asSequence()
            .filter { it.term == termCode && it.week > 0 && abs(anchor.daysUntil(it.date)) <= 31 }
            .minWithOrNull(nearestDay)
        val weeks = buildList {
            var monday = first
            while (monday <= last) {
                val sunday = monday.shift(6)
                val lessons = byMonday[monday]
                lessons?.sortWith(lessonOrder)
                val calendarWeek = lessons?.firstOrNull { it.week > 0 }?.week
                val mappedWeek = (0..6).firstNotNullOfOrNull { offset ->
                    mapping[monday.shift(offset)]?.week?.takeIf { it > 0 }
                }
                val inTerm = termStart != null && termEnd != null && sunday >= termStart && monday <= termEnd
                val number = mappedWeek ?: calendarWeek ?: if (reference != null && inTerm) {
                    (reference.week + WeekAnchor.mondayOf(reference.date).daysUntil(monday) / 7).coerceAtLeast(0)
                } else {
                    0
                }
                add(
                    Week(
                        no = number,
                        monday = monday.toString(),
                        sunday = sunday.toString(),
                        days = List(7) { WeekDay(monday.shift(it).toString(), it + 1) },
                        lessons = lessons.orEmpty(),
                    ),
                )
                monday = monday.shift(7)
            }
        }
        return TimetableData(
            term = Term(termCode, TermCode.label(termCode)),
            currentWeek = weeks[first.daysUntil(anchor) / 7].no,
            today = today.toString(),
            span = Span(first.toString(), last.toString()),
            weeks = weeks,
            fetchedAt = clock.now().toLocalDateTime(SCHOOL_TIME_ZONE).toString().replace('T', ' ').substringBefore('.'),
            source = "app",
        )
    }

    private suspend fun loadMonth(
        month: LocalDate,
        cookieHeader: String,
        mapping: MutableMap<LocalDate, TeachingDay>,
    ) {
        val request = SchoolTimetableRequest("$SCHOOL_MONTH_PATH?month=${month.toString().take(7)}", cookieHeader)
        for (element in rows(request)) {
            val row = element as? JsonObject ?: unavailable()
            val date = parseSchoolDate(row.text("rq"))
            mapping[date] = TeachingDay(date, row.text("xnxqdm"), row.weekNumber())
        }
    }

    private suspend fun responseBody(request: SchoolTimetableRequest): String {
        val response = transport.execute(request)
        val status = response.status
        if (status == 401) expired()
        if (status >= 500) unavailable()
        if (status in 300..399) {
            val location = response.location.orEmpty().substringBefore('?').substringBefore('#')
            if (location == "/" || location.trimEnd('/') == SCHOOL_TIMETABLE_ORIGIN || location.isLoginLocation()) {
                expired()
            }
            unavailable()
        }

        val body = response.body.trimStart().removePrefix("\uFEFF").trimStart()
        if (body.startsWith('<') && body.isLoginPage()) expired()
        if (status !in 200..299) unavailable()
        return body
    }

    private suspend fun rows(request: SchoolTimetableRequest): JsonArray {
        val body = responseBody(request)
        if (body.startsWith('<')) unavailable()
        val parsed = try {
            Json.parseToJsonElement(body)
        } catch (_: IllegalArgumentException) {
            unavailable()
        }
        if (parsed is JsonObject && "code" in parsed) {
            val code = parsed.text("code").toIntOrNull() ?: unavailable()
            if (code == -401 || code == -302 || code == 401) expired()
            if (code != 0 && code != 200) {
                val message = parsed.text("message")
                if (sessionMessages.any { it in message }) expired()
                unavailable()
            }
        }
        return when (parsed) {
            is JsonArray -> parsed
            is JsonObject -> parsed["data"] as? JsonArray ?: unavailable()
            else -> unavailable()
        }
    }

    private data class TeachingDay(val date: LocalDate, val term: String, val week: Int)

    private companion object {
        val lessonOrder = compareBy(Lesson::date, Lesson::startSection, Lesson::course)
        val loginLocations = listOf("ids.lit.edu.cn", "/new/login", "/new/ssoLogin")
        val loginPageMarkers = listOf("L_account", "id=\"login-form\"", "id=\"casLoginForm\"")
        val sessionMessages = listOf("重新登录", "登录已失效", "登录超时", "未登录", "在别处登录")

        fun LocalDate.shift(days: Int): LocalDate = plus(days, DateTimeUnit.DAY)

        fun JsonObject.text(key: String): String = (this[key] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        fun JsonObject.weekNumber(): Int = text("zc").toIntOrNull()?.takeIf { it > 0 } ?: 0

        fun parseSchoolDate(text: String): LocalDate = try {
            LocalDate.parse(text)
        } catch (_: IllegalArgumentException) {
            unavailable()
        }

        fun String.isLoginPage(): Boolean = loginPageMarkers.any { contains(it, ignoreCase = true) }
        fun String.isLoginLocation(): Boolean = loginLocations.any { contains(it, ignoreCase = true) }

        fun expired(): Nothing = throw TimetableFailure(TimetableFailure.Kind.Expired)
        fun unavailable(): Nothing = throw TimetableFailure(TimetableFailure.Kind.Unavailable)
    }
}
