package com.luolit.app.shared.edu

import com.luolit.app.core.model.Lesson
import com.luolit.app.core.model.TimetableData
import com.luolit.app.core.model.Week
import com.luolit.app.core.model.WeekDay
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.time.Clock
import kotlin.time.Instant

@OptIn(ExperimentalCoroutinesApi::class)
class EduTimetableControllerTest {
    @get:Rule val directory = TemporaryFolder()

    @Test
    fun `会话失效后保留周课表和上次成功更新时间`() = runTest {
        val source = FixtureSource()
        val disk = FixtureDevice(directory.newFolder())
        val controller = controller(source, disk)
        assertTrue(controller.completeLogin("JSESSIONID=fixture-a"))
        runCurrent()
        assertEquals("高等数学", controller.state.value.selectedWeek?.lessons?.single()?.course)

        source.fetch = { throw TimetableFailure(TimetableFailure.Kind.Expired) }
        controller.refresh()
        runCurrent()

        val readOnly = controller.state.value
        assertEquals(EduTimetableStatus.Expired, readOnly.status)
        assertEquals("高等数学", readOnly.selectedWeek?.lessons?.single()?.course)
        assertEquals(updatedAt, readOnly.updatedAt)
        val afterRestart = controller(source, disk.reopen())
        assertEquals(EduTimetableStatus.Expired, afterRestart.state.value.status)
        assertFalse(afterRestart.state.value.isRefreshing)
        assertFalse(afterRestart.state.value.hasSession)
    }

    @Test
    fun `新会话验证前旧课表只读且不能被旧请求回写`() = runTest {
        val source = FixtureSource()
        val disk = FixtureDevice(directory.newFolder())
        val controller = controller(source, disk)
        controller.completeLogin("JSESSIONID=fixture-a")
        runCurrent()

        val oldResult = CompletableDeferred<TimetableData>()
        val newResult = CompletableDeferred<TimetableData>()
        source.fetch = { cookie ->
            if (cookie == "JSESSIONID=fixture-a") withContext(NonCancellable) { oldResult.await() }
            else newResult.await()
        }
        controller.refresh()
        runCurrent()
        controller.completeLogin("JSESSIONID=fixture-b")
        runCurrent()

        val unverified = controller.state.value
        assertTrue(unverified.isReadOnly)
        assertTrue(unverified.hasPreviousCache)
        assertEquals("高等数学", unverified.selectedWeek?.lessons?.single()?.course)

        newResult.complete(fixtureTimetable("大学英语"))
        runCurrent()
        oldResult.complete(fixtureTimetable("旧会话迟到结果"))
        runCurrent()

        val replacement = controller.state.value
        assertEquals(EduTimetableStatus.Ready, replacement.status)
        assertFalse(replacement.hasPreviousCache)
        assertEquals("大学英语", replacement.selectedWeek?.lessons?.single()?.course)
        assertEquals("大学英语", controller(source, disk.reopen()).state.value.selectedWeek?.lessons?.single()?.course)
    }

    @Test
    fun `旧验证晚于新验证返回时不覆盖新会话`() = runTest {
        val source = FixtureSource()
        val disk = FixtureDevice(directory.newFolder())
        val controller = controller(source, disk)
        source.fetch = { cookie ->
            fixtureTimetable(if (cookie == "JSESSIONID=fixture-b") "大学英语" else "高等数学")
        }
        val first = CompletableDeferred<Unit>()
        val second = CompletableDeferred<Unit>()
        source.verify = { cookie ->
            when (cookie) {
                "JSESSIONID=fixture-a" -> first.await()
                "JSESSIONID=fixture-b" -> second.await()
            }
        }

        val firstAccepted = CompletableDeferred<Boolean>()
        launch { firstAccepted.complete(controller.completeLogin("JSESSIONID=fixture-a")) }
        runCurrent()
        val secondAccepted = CompletableDeferred<Boolean>()
        launch { secondAccepted.complete(controller.completeLogin("JSESSIONID=fixture-b")) }
        runCurrent()
        second.complete(Unit)
        runCurrent()
        first.complete(Unit)
        runCurrent()

        assertFalse(firstAccepted.await())
        assertTrue(secondAccepted.await())
        assertEquals(EduTimetableStatus.Ready, controller.state.value.status)
        assertEquals("大学英语", controller.state.value.selectedWeek?.lessons?.single()?.course)
        assertEquals("大学英语", controller(source, disk.reopen()).state.value.selectedWeek?.lessons?.single()?.course)
    }

    @Test
    fun `新会话首个空课表不会保留旧会话的课`() = runTest {
        val source = FixtureSource()
        val disk = FixtureDevice(directory.newFolder())
        val controller = controller(source, disk)
        controller.completeLogin("JSESSIONID=fixture-a")
        runCurrent()

        source.verify = {}
        source.fetch = { TimetableData(weeks = emptyList()) }
        assertTrue(controller.completeLogin("JSESSIONID=fixture-b"))
        runCurrent()

        assertEquals(EduTimetableStatus.Ready, controller.state.value.status)
        assertFalse(controller.state.value.hasPreviousCache)
        assertNull(controller.state.value.selectedWeek)
        assertTrue(controller.state.value.weeks.isEmpty())
        assertTrue(controller(source, disk.reopen()).state.value.weeks.isEmpty())
    }

    @Test
    fun `完全退出会使待完成的登录验证失效`() = runTest {
        val source = FixtureSource()
        val disk = FixtureDevice(directory.newFolder())
        val controller = controller(source, disk)
        val verified = CompletableDeferred<Unit>()
        source.verify = { withContext(NonCancellable) { verified.await() } }
        val loggedIn = CompletableDeferred<Boolean>()
        launch { loggedIn.complete(controller.completeLogin("JSESSIONID=fixture-a")) }
        runCurrent()
        controller.fullLogout()
        verified.complete(Unit)
        runCurrent()

        assertFalse(loggedIn.await())
        assertFalse(controller.state.value.hasSession)
        assertNull(controller.state.value.selectedWeek)
        val reopened = controller(source, disk.reopen()).state.value
        assertFalse(reopened.hasSession)
        assertTrue(reopened.weeks.isEmpty())
    }

    @Test
    fun `重新登录遇到维护页时保留原会话和课表`() = runTest {
        val transport = SchoolTimetableTransport { request ->
            val originalSession = request.cookieHeader == "JSESSIONID=fixture-a"
            val body = when (request.path) {
                SCHOOL_WELCOME_PATH -> if (originalSession) {
                    """<html><script>var desktop = {"userName": "合成用户甲"};</script></html>"""
                } else {
                    "<html>系统维护中</html>"
                }
                SCHOOL_CALENDAR_PATH -> if (originalSession) {
                    """[{"lx":"kb","qsrq":"2026-12-14","jcdm":"0102","qssj":"09:00",
                         "jssj":"10:40","kcmc":"高等数学","jxcdmc":"教一楼 101"}]"""
                } else {
                    "[]"
                }
                "/new/curMonthXnxq?month=2026-12" -> """[{"rq":"2026-12-14","xnxqdm":"202601","zc":14}]"""
                else -> error("Unexpected school path: ${request.path}")
            }
            SchoolTimetableResponse(200, body)
        }
        val source = SchoolTimetableService(transport, object : Clock {
            override fun now() = updatedAt
        })
        val disk = FixtureDevice(directory.newFolder())
        val controller = controller(source, disk)
        assertTrue(controller.completeLogin("JSESSIONID=fixture-a"))
        runCurrent()
        assertEquals("高等数学", controller.state.value.selectedWeek?.lessons?.single()?.course)

        val failure = runCatching { controller.completeLogin("JSESSIONID=fixture-b") }.exceptionOrNull()
        runCurrent()
        assertEquals(TimetableFailure.Kind.Unavailable, (failure as? TimetableFailure)?.kind)

        val nextUpdate = Instant.parse("2026-12-16T04:00:00Z")
        val reopened = controller(source, disk.reopen(), at = nextUpdate)
        val restored = reopened.state.value
        assertEquals(EduTimetableStatus.Ready, restored.status)
        assertEquals("高等数学", restored.selectedWeek?.lessons?.single()?.course)
        assertEquals(updatedAt, restored.updatedAt)

        reopened.refresh()
        runCurrent()
        assertEquals(nextUpdate, reopened.state.value.updatedAt)
        assertEquals("高等数学", reopened.state.value.selectedWeek?.lessons?.single()?.course)
    }

    @Test
    fun `取消正在确认的重新登录保留旧会话和课表`() = runTest {
        val source = FixtureSource()
        val disk = FixtureDevice(directory.newFolder())
        val controller = controller(source, disk)
        controller.completeLogin("JSESSIONID=fixture-a")
        runCurrent()

        val confirmation = CompletableDeferred<Unit>()
        source.verify = { withContext(NonCancellable) { confirmation.await() } }
        val login = launch { controller.completeLogin("JSESSIONID=fixture-b") }
        runCurrent()
        login.cancel()
        confirmation.complete(Unit)
        runCurrent()

        val reopened = controller(source, disk.reopen())
        source.fetch = { cookie ->
            val course = if (cookie == "JSESSIONID=fixture-a") "高等数学" else "错误的账号"
            fixtureTimetable(course)
        }
        reopened.refresh()
        runCurrent()
        assertEquals("高等数学", reopened.state.value.selectedWeek?.lessons?.single()?.course)
        assertEquals(EduTimetableStatus.Ready, reopened.state.value.status)
    }

    @Test
    fun `离线冷启动可切换缓存周并保留数据时间 自动刷新关闭时回前台不联网`() = runTest {
        val source = FixtureSource()
        val disk = FixtureDevice(directory.newFolder())
        controller(source, disk).completeLogin("JSESSIONID=fixture-a")
        runCurrent()

        source.fetch = { error("Automatic refresh is disabled with a cache") }
        val reopened = controller(source, disk.reopen(), at = Instant.parse("2026-12-16T04:00:00Z"))
        reopened.onConnectivityChanged(false)
        reopened.onForeground()
        runCurrent()

        reopened.selectWeek("2026-12-07")
        assertEquals(13, reopened.state.value.selectedWeek?.no)
        assertEquals(EduTimetableStatus.Offline, reopened.state.value.status)
        assertTrue(reopened.state.value.isReadOnly)
        assertEquals(updatedAt, reopened.state.value.updatedAt)
        reopened.jumpToCurrentWeek()
        assertEquals("高等数学", reopened.state.value.selectedWeek?.lessons?.single()?.course)
        reopened.onConnectivityChanged(true)
        reopened.onForeground()
        runCurrent()
    }

    @Test
    fun `有登录态无缓存时自动刷新关闭仍会首次加载`() = runTest {
        val source = FixtureSource()
        val disk = FixtureDevice(directory.newFolder())
        disk.write(EduSession.Active(EduSessionId("fixture-local-id"), "JSESSIONID=fixture-a"))

        val reopened = controller(source, disk.reopen())
        reopened.onForeground()
        runCurrent()
        assertEquals("高等数学", reopened.state.value.selectedWeek?.lessons?.single()?.course)
    }

    @Test
    fun `退出并清除教务账户保留可重读的课表 完全退出则清除`() = runTest {
        val source = FixtureSource()
        val disk = FixtureDevice(directory.newFolder())
        val controller = controller(source, disk)
        controller.setAutoRefreshEnabled(true)
        controller.completeLogin("JSESSIONID=fixture-a")
        runCurrent()

        controller.clearEduAccount()
        val reopened = controller(source, disk.reopen())
        assertEquals(EduTimetableStatus.SignedOut, reopened.state.value.status)
        assertEquals("高等数学", reopened.state.value.selectedWeek?.lessons?.single()?.course)
        assertFalse(reopened.state.value.isAutoRefreshEnabled)
        assertTrue(reopened.state.value.isReadOnly)

        reopened.fullLogout()
        val initial = controller(source, disk.reopen()).state.value
        assertEquals(EduTimetableStatus.SignedOut, initial.status)
        assertNull(initial.selectedWeek)
        assertNull(initial.updatedAt)
    }

    @Test
    fun `完全退出删除失败后冷启动不恢复旧课表且可继续清理`() = runTest {
        val source = FixtureSource()
        val disk = FixtureDevice(directory.newFolder())
        val controller = controller(source, disk)
        assertTrue(controller.completeLogin("JSESSIONID=fixture-a"))
        runCurrent()
        assertEquals("高等数学", controller.state.value.selectedWeek?.lessons?.single()?.course)

        disk.setAccountFileDeletionBlocked(true)
        controller.fullLogout()
        val failedLogout = controller.state.value
        assertEquals(EduTimetableStatus.StorageUnavailable, failedLogout.status)
        assertFalse(failedLogout.hasSession)
        assertTrue(failedLogout.weeks.isEmpty())
        assertFalse(controller.completeLogin("JSESSIONID=fixture-b"))

        val restartedDisk = disk.reopen().apply { setAccountFileDeletionBlocked(true) }
        val reopened = controller(source, restartedDisk)
        val pending = reopened.state.value
        assertEquals(EduTimetableStatus.StorageUnavailable, pending.status)
        assertFalse(pending.hasSession)
        assertTrue(pending.weeks.isEmpty())
        assertNull(pending.updatedAt)
        assertFalse(reopened.completeLogin("JSESSIONID=fixture-b"))

        restartedDisk.setAccountFileDeletionBlocked(false)
        reopened.onForeground()
        val recovered = reopened.state.value
        assertTrue(recovered.isAccountStorageReady)
        assertEquals(EduTimetableStatus.SignedOut, recovered.status)
        assertTrue(recovered.weeks.isEmpty())
        assertNull(recovered.updatedAt)
        assertEquals(recovered, controller(source, disk.reopen()).state.value)
    }

    @Test
    fun `完全退出暂不能记录清理标记时暂停教务工作并在回前台后重试`() = runTest {
        val source = FixtureSource()
        val disk = FixtureDevice(directory.newFolder())
        val controller = controller(source, disk)
        controller.setAutoRefreshEnabled(true)
        assertTrue(controller.completeLogin("JSESSIONID=fixture-a"))
        runCurrent()

        disk.setCleanupMarkerWriteBlocked(true)
        controller.fullLogout()
        controller.onForeground()
        controller.refresh()
        runCurrent()

        val failedLogout = controller.state.value
        assertEquals(EduTimetableStatus.StorageUnavailable, failedLogout.status)
        assertFalse(failedLogout.hasSession)
        assertTrue(failedLogout.weeks.isEmpty())
        assertFalse(controller.completeLogin("JSESSIONID=fixture-b"))

        disk.setCleanupMarkerWriteBlocked(false)
        controller.onForeground()
        val recovered = controller.state.value
        assertEquals(EduTimetableStatus.SignedOut, recovered.status)
        assertFalse(recovered.isAutoRefreshEnabled)
        assertEquals(recovered, controller(source, disk.reopen()).state.value)
    }

    @Test
    fun `完全退出在清凭据前中断 冷启动也不恢复会话或课表`() = runTest {
        val source = FixtureSource()
        val disk = FixtureDevice(directory.newFolder())
        val controller = controller(source, disk)
        controller.setAutoRefreshEnabled(true)
        assertTrue(controller.completeLogin("JSESSIONID=fixture-a"))
        runCurrent()

        val interrupted = AssertionError("Fixture process terminated during logout")
        disk.interruptSessionDeletionWith(interrupted)
        assertTrue(runCatching { controller.fullLogout() }.exceptionOrNull() === interrupted)

        val reopened = controller(source, disk.reopen())
        val initial = reopened.state.value
        assertEquals(EduTimetableStatus.SignedOut, initial.status)
        assertFalse(initial.hasSession)
        assertFalse(initial.isAutoRefreshEnabled)
        assertTrue(initial.weeks.isEmpty())
        assertNull(initial.updatedAt)

        source.fetch = { fixtureTimetable("大学英语") }
        assertTrue(reopened.completeLogin("JSESSIONID=fixture-b"))
        runCurrent()
        val replacement = controller(source, disk.reopen()).state.value
        assertEquals(EduTimetableStatus.Ready, replacement.status)
        assertEquals("大学英语", replacement.selectedWeek?.lessons?.single()?.course)
    }

    @Test
    fun `同一会话刷新保留查询范围外的缓存周`() = runTest {
        val source = FixtureSource()
        val disk = FixtureDevice(directory.newFolder())
        val controller = controller(source, disk)
        controller.completeLogin("JSESSIONID=fixture-a")
        runCurrent()

        val refreshed = fixtureTimetable("大学英语")
        val nextUpdate = Instant.parse("2026-12-16T04:00:00Z")
        val reopened = controller(source, disk.reopen(), at = nextUpdate)
        source.fetch = { refreshed.copy(weeks = refreshed.weeks.filter { it.no == 14 }) }
        reopened.refresh()
        runCurrent()

        assertEquals("大学英语", reopened.state.value.selectedWeek?.lessons?.single()?.course)
        assertEquals(nextUpdate, reopened.state.value.selectedWeekUpdatedAt)
        reopened.selectWeek("2026-12-07")
        assertEquals(13, reopened.state.value.selectedWeek?.no)
        assertEquals(updatedAt, reopened.state.value.selectedWeekUpdatedAt)
    }

    @Test
    fun `新会话首次读取失败后重启会重试但不把旧课表当成自己的`() = runTest {
        val source = FixtureSource()
        val disk = FixtureDevice(directory.newFolder())
        controller(source, disk).completeLogin("JSESSIONID=fixture-a")
        runCurrent()

        source.fetch = { throw TimetableFailure(TimetableFailure.Kind.Unavailable) }
        val controller = controller(source, disk)
        controller.completeLogin("JSESSIONID=fixture-b")
        runCurrent()
        assertEquals(EduTimetableStatus.Unavailable, controller.state.value.status)
        assertTrue(controller.state.value.hasPreviousCache)

        source.fetch = { fixtureTimetable("大学英语") }
        val restart = controller(source, disk.reopen())
        restart.onForeground()
        runCurrent()
        val afterRestart = restart.state.value
        assertEquals(EduTimetableStatus.Ready, afterRestart.status)
        assertFalse(afterRestart.hasPreviousCache)
        assertEquals("大学英语", afterRestart.selectedWeek?.lessons?.single()?.course)
    }

    private fun TestScope.controller(
        source: TimetableSource,
        disk: FixtureDevice,
        at: Instant = updatedAt,
    ) = EduTimetableController(source, disk, disk, disk, backgroundScope, object : Clock {
        override fun now() = at
    })

    private class FixtureSource : TimetableSource {
        var verify: suspend (String) -> Unit = {}
        override suspend fun verifySession(cookieHeader: String) = verify(cookieHeader)

        var fetch: suspend (String) -> TimetableData = { fixtureTimetable("高等数学") }
        override suspend fun fetchTimetable(cookieHeader: String) = fetch(cookieHeader)
    }

    private class FixtureDevice(private val root: File) :
        EduAccountFiles, EduSessionStorage, EduTimetablePreferences {
        private val timetable = root.resolve("timetable.json")
        private val testSession = root.resolve("test-session.json")
        private val prefs = root.resolve("auto-refresh")
        private val cleanupMarker = root.resolve("cleanup-pending")

        private var isAccountFileDeletionBlocked = false
        private var isCleanupMarkerWriteBlocked = false
        private var sessionDeletionInterruption: Error? = null

        fun reopen() = FixtureDevice(root)

        fun setAccountFileDeletionBlocked(isBlocked: Boolean) { isAccountFileDeletionBlocked = isBlocked }

        fun setCleanupMarkerWriteBlocked(isBlocked: Boolean) { isCleanupMarkerWriteBlocked = isBlocked }

        fun interruptSessionDeletionWith(error: Error) { sessionDeletionInterruption = error }

        override var isAccountCleanupPending: Boolean
            get() = cleanupMarker.isFile
            set(value) {
                if (value) {
                    check(!isCleanupMarkerWriteBlocked) { "Fixture marker cannot be written" }
                    cleanupMarker.writeText("1")
                } else {
                    check(!cleanupMarker.exists() || cleanupMarker.delete())
                }
            }

        override var isAutoRefreshEnabled: Boolean
            get() = prefs.isFile && prefs.readText() == "on"
            set(value) { prefs.writeText(if (value) "on" else "off") }

        override fun restoreTimetable() = if (timetable.isFile) timetable.readText() else null

        override fun writeTimetable(content: String) {
            assertFalse("会话不会写入课表文件", "JSESSIONID" in content || "fixture-a" in content || "fixture-b" in content)
            timetable.writeText(content)
        }

        override fun clearAccountData() {
            check(!isAccountFileDeletionBlocked) { "Fixture account files are temporarily inaccessible" }
            check(!timetable.exists() || timetable.delete())
        }

        override fun restore(): EduSession? =
            if (testSession.isFile) Json.decodeFromString(testSession.readText()) else null

        override fun write(session: EduSession?) {
            if (session == null) {
                sessionDeletionInterruption?.let { throw it }
                check(!testSession.exists() || testSession.delete())
            } else {
                testSession.writeText(Json.encodeToString(session))
            }
        }
    }

    companion object {
        private val updatedAt = Instant.parse("2026-12-16T03:00:00Z")

        private fun fixtureTimetable(course: String) = TimetableData(
            currentWeek = 14,
            weeks = listOf(
                Week(13, "2026-12-07", "2026-12-13", listOf(WeekDay("2026-12-07", 1)), emptyList()),
                Week(
                    14, "2026-12-14", "2026-12-20", listOf(WeekDay("2026-12-14", 1)),
                    listOf(Lesson("2026-12-14", 1, "09:00", "10:40", 1, 2, 2, course, "", "教一楼 101", 14)),
                ),
                Week(15, "2026-12-21", "2026-12-27", listOf(WeekDay("2026-12-21", 1)), emptyList()),
            ),
        )
    }
}
