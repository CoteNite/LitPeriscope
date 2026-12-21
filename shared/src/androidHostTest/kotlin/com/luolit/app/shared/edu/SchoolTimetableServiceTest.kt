package com.luolit.app.shared.edu

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.time.Clock
import kotlin.time.Instant

class SchoolTimetableServiceTest {
    @Test
    fun weekendInShanghaiUsesNextMondayAndKeepsEqualWeekNumbersSeparate() = runTest {
        val requests = mutableListOf<SchoolTimetableRequest>()
        val service = service { request ->
            requests += request
            when (request.path) {
                "/new/curMonthXnxq?month=2026-08" -> reply(
                    """{"data":[{"rq":"2026-08-03","xnxqdm":"202601","zc":"1"}]}""",
                )
                CALENDAR -> reply(
                    """[
                        {"lx":"kb","qsrq":"2026-07-28 09:00:00","xq":"2","zc":1,"jcdm":"03",
                         "qssj":"09:00","jssj":"09:45","kcmc":"合成课程甲","jxcdmc":"测试校区 102","xqmc":"测试校区"},
                        {"lx":"kb","qsrq":"2026-08-04 14:00:00","xq":2,"zc":"1","jcdm":"0506",
                         "qssj":"14:00:00","jssj":"15:40:00","kcmc":"合成课程乙","teaxms":"示例教师",
                         "jxcdmc":"203","xqmc":"测试校区"},
                        {"lx":"kb","qsrq":"2026-08-10","zc":2,"jcdm":"01-02",
                         "qssj":"08:00","jssj":"09:40","kcmc":"合成课程丙"},
                        {"lx":"ks","qsrq":"2026-08-05","kcmc":"不应出现的考试"}
                    ]""",
                )
                else -> error("Unexpected school path: ${request.path}")
            }
        }

        val data = service.fetchTimetable(COOKIE)
        assertEquals("2026-08-01", data.today)
        assertEquals("202601", data.term.code)
        assertEquals("2026-2027 学年第一学期", data.term.label)
        assertEquals(1, data.currentWeek)
        val previous = data.weeks.single { it.monday == "2026-07-27" }
        val current = data.weeks.single { it.monday == "2026-08-03" }
        val next = data.weeks.single { it.monday == "2026-08-10" }
        assertEquals(1, previous.no)
        assertEquals(1, current.no)
        assertEquals("合成课程甲", previous.lessons.single().course)
        assertEquals("测试校区 102", previous.lessons.single().place)
        assertEquals(1, previous.lessons.single().periods)
        assertEquals("2026-08-09", current.sunday)
        assertEquals(
            listOf("2026-08-03", "2026-08-04", "2026-08-05", "2026-08-06", "2026-08-07", "2026-08-08", "2026-08-09"),
            current.days.map { it.date },
        )
        val lesson = current.lessons.single()
        assertEquals("2026-08-04", lesson.date)
        assertEquals(2, lesson.weekday)
        assertEquals("合成课程乙", lesson.course)
        assertEquals("示例教师", lesson.teacher)
        assertEquals("测试校区 203", lesson.place)
        assertEquals("14:00", lesson.startTime)
        assertEquals("15:40", lesson.endTime)
        assertEquals(5, lesson.startSection)
        assertEquals(6, lesson.endSection)
        assertEquals(2, lesson.periods)
        assertEquals("合成课程丙", next.lessons.single().course)
        assertEquals("地点待定", next.lessons.single().place)

        assertTrue(requests.all { it.cookieHeader == COOKIE })
        assertEquals(
            listOf(
                "/new/curMonthXnxq?month=2026-08" to null,
                CALENDAR to "d1=2026-07-27+00%3A00%3A00&d2=2027-01-31+23%3A59%3A59",
            ),
            requests.map { it.path to it.formBody },
        )
    }

    @Test
    fun missingAnchorMonthMappingCanUseAdjacentMonthAndAcceptAnEmptyCalendar() = runTest {
        val service = service(at = "2026-08-29T16:00:00Z") { request ->
            when (request.path) {
                WELCOME -> authenticatedPortal()
                "/new/curMonthXnxq?month=2026-08" -> reply("[]")
                "/new/curMonthXnxq?month=2026-07" -> reply("[]")
                "/new/curMonthXnxq?month=2026-09" -> reply(
                    """[{"rq":"2026-09-08","xnxqdm":"2026-2027-1","zc":2}]""",
                )
                CALENDAR -> reply("""{"code":0,"data":[]}""")
                else -> error("Unexpected school path: ${request.path}")
            }
        }

        val data = service.fetchTimetable(COOKIE)
        assertEquals("2026-08-30", data.today)
        assertEquals("2026-2027-1", data.term.code)
        assertEquals(1, data.currentWeek)
        assertEquals(1, data.weeks.single { it.monday == "2026-08-31" }.no)
        assertTrue(data.weeks.any { it.monday < "2026-08-31" })
        assertTrue(data.weeks.any { it.monday > "2026-08-31" })
        assertTrue(data.weeks.all { it.lessons.isEmpty() })
    }

    @Test
    fun emptyMonthMapsHaveABoundedCalendarFallback() = runTest {
        val service = service { request ->
            if (request.path == CALENDAR) {
                assertEquals("d1=2026-03-30+00%3A00%3A00&d2=2026-12-06+23%3A59%3A59", request.formBody)
                reply("[]")
            } else if (request.path == WELCOME) {
                authenticatedPortal()
            } else {
                assertTrue(request.path in listOf(
                    "/new/curMonthXnxq?month=2026-07",
                    "/new/curMonthXnxq?month=2026-08",
                    "/new/curMonthXnxq?month=2026-09",
                ))
                reply("[]")
            }
        }

        val data = service.fetchTimetable(COOKIE)
        assertEquals("", data.term.code)
        assertEquals(0, data.currentWeek)
        assertTrue(data.weeks.all { it.lessons.isEmpty() })
    }

    @Test
    fun expiredRepliesAndInvalidOrOutageRepliesDontBecomeEmptyCalendars() = runTest {
        val expired = TimetableFailure.Kind.Expired
        val unavailable = TimetableFailure.Kind.Unavailable
        val cases = listOf(
            SchoolTimetableResponse(302, "", "https://ids.lit.edu.cn/authserver/login?service=redacted") to expired,
            SchoolTimetableResponse(303, "", "/new/ssoLogin?service=redacted") to expired,
            SchoolTimetableResponse(302, "", "/") to expired,
            SchoolTimetableResponse(401, "") to expired,
            reply("<!DOCTYPE html><html><input name='L_account'></html>") to expired,
            reply("""{"code":-1,"message":"示例"}""") to unavailable,
            reply("""{"code":-1,"message":"学生已在别处登录"}""") to expired,
            reply("""{"code":-20,"message":"登录服务维护中"}""") to unavailable,
            reply("""{"code":-20,"message":"请重新登录"}""") to expired,
            SchoolTimetableResponse(302, "", "/maintenance") to unavailable,
            SchoolTimetableResponse(502, "<html>维护中</html>") to unavailable,
            reply("""{"code":-2,"message":"服务不可用","data":[]}""") to unavailable,
            reply("""{"code":500,"data":[]}""") to unavailable,
            reply("""{"data":{}}""") to unavailable,
            reply("{") to unavailable,
            reply("[null]") to unavailable,
            reply("""[{"lx":"kb","qsrq":"2026-08-04","jcdm":"bogus","kcmc":"合成课程"}]""") to unavailable,
        )

        for ((response, expected) in cases) {
            val service = service {
                if (it.path == CALENDAR) response else reply(
                    """[{"rq":"2026-08-03","xnxqdm":"202601","zc":1}]""",
                )
            }
            val failure = runCatching { service.fetchTimetable(COOKIE) }.exceptionOrNull()
            assertEquals(expected, (failure as? TimetableFailure)?.kind)
        }
    }

    @Test
    fun emptyCalendarCannotConfirmAnAnonymousSession() = runTest {
        val service = service { request ->
            when (request.path) {
                WELCOME -> SchoolTimetableResponse(302, "", "/")
                CALENDAR -> reply("[]")
                else -> reply("""[{"rq":"2026-08-03","xnxqdm":"202601","zc":1}]""")
            }
        }
        val failure = runCatching { service.fetchTimetable(COOKIE) }.exceptionOrNull()
        assertEquals(TimetableFailure.Kind.Expired, (failure as? TimetableFailure)?.kind)
    }

    @Test
    fun emptyCalendarIsUnavailableWhenThePortalDoesNotConfirmTheUser() = runTest {
        val unknownPages = listOf(
            "<html>系统维护中</html>",
            "<html><title>教务系统</title><main>教学日历</main></html>",
            "<html><script>var desktop = {userName: ' '};</script></html>",
            "<html><!-- <script>var desktop = {userName: '示例'};</script> --></html>",
            "<html><script>/* var example = {userName: '示例'}; */</script></html>",
            "<html><script>// var example = {userName: '示例'};\n</script></html>",
            """<html><script>var example = "{userName: '示例'}";</script></html>""",
        )
        for (page in unknownPages) {
            val service = service { request ->
                when (request.path) {
                    WELCOME -> reply(page)
                    CALENDAR -> reply("[]")
                    else -> reply("""[{"rq":"2026-08-03","xnxqdm":"202601","zc":1}]""")
                }
            }
            val failure = runCatching { service.fetchTimetable(COOKIE) }.exceptionOrNull()
            assertEquals(TimetableFailure.Kind.Unavailable, (failure as? TimetableFailure)?.kind)
        }
    }

    @Test
    fun malformedMonthMappingStopsBeforeTheCalendarRequest() = runTest {
        val service = service { request ->
            assertEquals("/new/curMonthXnxq?month=2026-08", request.path)
            reply("""{"data":[{"zc":1,"xnxqdm":"202601"}]}""")
        }
        val failure = runCatching { service.fetchTimetable(COOKIE) }.exceptionOrNull()
        assertEquals(TimetableFailure.Kind.Unavailable, (failure as? TimetableFailure)?.kind)
    }

    @Test
    fun transportOfflineAndCancellationRemainDistinct() = runTest {
        val offline = TimetableFailure(TimetableFailure.Kind.Offline)
        val cancelled = CancellationException()
        for (failure in listOf(offline, cancelled)) {
            val service = service { throw failure }
            assertTrue(runCatching { service.fetchTimetable(COOKIE) }.exceptionOrNull() === failure)
        }
    }

    private fun service(
        at: String = "2026-07-31T16:30:00Z",
        transport: SchoolTimetableTransport,
    ): SchoolTimetableService = SchoolTimetableService(transport, object : Clock {
        override fun now(): Instant = Instant.parse(at)
    })

    private fun reply(body: String) = SchoolTimetableResponse(200, body)

    private fun authenticatedPortal() = reply("<html><script>var desktop = {userName: '合成用户'};</script></html>")

    private companion object {
        const val COOKIE = "SESSION=fixture-only"
        const val WELCOME = "/new/welcome.page"
        const val CALENDAR = "/new/desktop/getCalendar"
    }
}
