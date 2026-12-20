package com.luolit.app.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.luolit.app.core.model.Exam
import com.luolit.app.core.model.Grades
import com.luolit.app.core.model.Snapshot
import com.luolit.app.core.model.TimetableData
import java.io.File
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 偏好的容错读取。
 *
 * 这一组用例守的是一个真实会崩的路径：`Store` 在 `TaskViewModel` 构造里同步读偏好，
 * 只要有一项在磁盘上的类型和读取时声明的类型对不上，`getInt` / `getString` 就抛
 * ClassCastException —— 启动即崩、进不去设置页自救。真机上就是被手写迁移的偏好
 * （`<string name="snapSchema">2</string>`）打崩过一次。
 *
 * 期望行为：类型不符当「没设置过」处理，回落缺省值。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class StoreTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val prefs by lazy { context.getSharedPreferences("litkb", Context.MODE_PRIVATE) }

    @Test
    fun `整数偏好被写成字符串时不崩且回落缺省`() {
        prefs.edit()
            .putString("snapSchema", "2")
            .putString("dataAt", "1794313598108")
            .commit()

        val store = Store(context)
        // 走 readSnapshot 而不是直接读私有字段：这就是崩溃现场那条调用链
        assertNull(store.readSnapshot())
        assertEquals(0L, store.dataAt)
    }

    @Test
    fun `缺失的偏好一律回落缺省值`() {
        prefs.edit().clear().commit()

        val store = Store(context)
        assertEquals("", store.session.cookie)
        assertEquals("", store.preference.overviewOrder)
        assertEquals(0L, store.dataAt)
        assertTrue(!store.session.loggedIn)
        // 动态取色是默认体验：没设置过（升级上来的老用户）应当是开，而不是悄悄关掉
        assertTrue(store.preference.dynamicColor)
    }

    /**
     * 设备偏好：关掉能存住、退出登录不受影响。
     *
     * 它是设备偏好而不是账号偏好——退出登录只该清账号数据，把「不要震动」重新打开
     * 属于误伤；这条也顺带守住 `clearAll` 里那句「只清账号相关」的约定。
     */
    @Test
    fun `动态取色默认开且关掉后退登仍保留`() {
        prefs.edit().clear().commit()
        val store = Store(context)
        assertTrue(store.preference.dynamicColor)

        store.preference.dynamicColor = false
        assertTrue(!Store(context).preference.dynamicColor)

        store.clearAll()
        assertTrue(!Store(context).preference.dynamicColor)
    }

    /**
     * 概览卡片排布属于设备偏好：存名字、退出登录不清。
     *
     * 存名字而不是下标，是为了删区块 / 调枚举顺序之后老数据不会错位到别的卡上；
     * 这里只守住「原样存取 + 退登保留」两条，解析容错在 OverviewLayoutTest 里。
     */
    @Test
    fun `概览排布原样存取且退登后仍保留`() {
        prefs.edit().clear().commit()
        val store = Store(context)
        assertEquals("", store.preference.overviewOrder)

        store.preference.overviewOrder = "Semester,Timeline,Exams,Card,ThisWeek,Power"
        store.preference.overviewHidden = "Card"
        store.clearAll()

        val fresh = Store(context)
        assertEquals("Semester,Timeline,Exams,Card,ThisWeek,Power", fresh.preference.overviewOrder)
        assertEquals("Card", fresh.preference.overviewHidden)
    }

    @Test
    fun `正常写入的类型可以原样读回`() {
        prefs.edit().clear().commit()
        val store = Store(context)
        store.session.cookie = "JSESSIONID=ABC"
        store.preference.overviewOrder = "Semester,Timeline"
        store.dataAt = 1794313598108L

        val reopened = Store(context)
        assertEquals("JSESSIONID=ABC", reopened.session.cookie)
        assertTrue(reopened.session.loggedIn)
        assertEquals("Semester,Timeline", reopened.preference.overviewOrder)
        assertEquals(1794313598108L, reopened.dataAt)
    }

    @Test
    fun `已安装版本的课表缓存和手动考试仍可读取`() {
        val snapshot = File(context.filesDir, "snapshot.json")
        val exams = File(context.filesDir, "manual-exams.json")
        prefs.edit().clear().putInt("snapSchema", 2).putLong("dataAt", 1797394800000L).commit()
        try {
            snapshot.writeText(
                """{"data":{"weeks":[{"no":14,"monday":"2026-12-14","sunday":"2026-12-20",
                    "days":[{"date":"2026-12-14","weekday":1}],"lessons":[{"date":"2026-12-14","weekday":1,
                    "startTime":"09:00","endTime":"10:40","startSection":1,"endSection":2,"periods":2,
                    "course":"旧版课表夹具","teacher":"","place":"教一楼 101"}]}]}}""",
            )
            exams.writeText(
                """[{"id":"legacy-exam","date":"2026-12-21","startTime":"09:00","endTime":"10:40",
                    "course":"旧版手动考试夹具","place":"待定","manual":true}]""",
            )

            val reopened = Store(context)
            val lesson = reopened.readSnapshot()?.data?.weeks?.single()?.lessonsOn("2026-12-14")?.single()
            assertEquals("旧版课表夹具", lesson?.course)
            assertEquals("教一楼 101", lesson?.place)
            assertEquals("旧版手动考试夹具", reopened.readManualExams().single().course)
            assertEquals(1797394800000L, reopened.dataAt)
        } finally {
            snapshot.delete()
            exams.delete()
            prefs.edit().clear().commit()
        }
    }

    @Test
    fun `快照写入失败不推进刷新时间或缓存版本`() {
        prefs.edit().clear().commit()
        val store = Store(context)
        store.clearData()
        val blockedTarget = File(context.filesDir, "snapshot.json")
        assertTrue(blockedTarget.mkdir())
        try {
            assertThrows(IOException::class.java) { store.writeSnapshot(Snapshot(TimetableData())) }
            assertEquals(0L, store.dataAt)
            assertTrue(!prefs.contains("snapSchema"))
        } finally {
            blockedTarget.delete()
        }
    }

    /**
     * 手动添加的考试必须独立于快照存活。
     *
     * 快照每次刷新都被整份覆盖，退出登录也会清；手敲的考次混在快照里就会被冲掉。
     * 这里守两件事：刷新保留、退出才清。
     */
    @Test
    fun `手动考试存文件后能读回且刷新不清除`() {
        prefs.edit().clear().commit()
        val store = Store(context)
        store.writeManualExams(emptyList())

        store.writeManualExams(
            listOf(
                Exam(
                    date = "2026-01-08",
                    startTime = "09:00",
                    endTime = "11:00",
                    course = "数据结构",
                    place = "待定",
                    manual = true,
                    id = "m-test",
                ),
            ),
        )

        val read = Store(context).readManualExams()
        assertEquals(1, read.size)
        assertEquals("数据结构", read.single().course)
        assertTrue("读回时必须仍标记为手动", read.single().manual)

        // 刷新流程会清快照缓存，手敲的记录不能在这一步被带走
        store.clearData()
        assertEquals(1, Store(context).readManualExams().size)

        // 退出登录才清账号数据
        store.clearAll()
        assertTrue(Store(context).readManualExams().isEmpty())
    }

    @Test
    fun `手动考试文件损坏时按空处理`() {
        val file = java.io.File(context.filesDir, "manual-exams.json")
        file.writeText("{ 这不是 JSON 数组")
        assertTrue(Store(context).readManualExams().isEmpty())
        file.delete()
    }

    /**
     * 校园卡和教务是两套登录态，必须各存各的。
     *
     * 混用同一把 key 的后果很具体：教务 401 清 cookie 时会把校园卡登录态一起抹掉，
     * 反过来解绑校园卡也会把课表弄成「未登录」。
     */
    @Test
    fun `校园卡凭证与教务cookie分开存`() {
        prefs.edit().clear().commit()
        val store = Store(context)
        store.session.cookie = "JSESSIONID=JW"
        store.session.cardCookie = "JSESSIONID=CARD"
        store.cardBalance = "10.62"
        store.cardNo = "B24000001"
        store.cardName = "李小明"
        store.cardDept = "B240416"
        store.cardValid = "2028-07-31"
        store.cardAt = 1794313598108L

        // 教务失效只清教务
        store.session.clearCookie()
        val afterJw = Store(context)
        assertEquals(0, afterJw.session.cookie.length)
        assertTrue(afterJw.session.cardBound)
        assertEquals("10.62", afterJw.cardBalance)

        // 解绑校园卡只清校园卡，不碰教务登录态
        afterJw.session.cookie = "JSESSIONID=JW"
        afterJw.clearCard()
        val afterCard = Store(context)
        assertEquals("JSESSIONID=JW", afterCard.session.cookie)
        assertTrue(!afterCard.session.cardBound)
        assertEquals("", afterCard.cardBalance)
        assertEquals(0L, afterCard.cardAt)
    }

    @Test
    fun `退出登录连校园卡一起清`() {
        prefs.edit().clear().commit()
        val store = Store(context)
        store.session.cookie = "JSESSIONID=JW"
        store.session.cardCookie = "JSESSIONID=CARD"
        store.cardBalance = "10.62"

        store.clearAll()
        val reopened = Store(context)
        assertTrue(!reopened.session.cardBound)
        assertEquals("", reopened.cardBalance)
        assertEquals("", reopened.session.cookie)
    }

    @Test
    fun `旧版每日电费缓存读取时一次性迁移为上一天且不重复偏移`() {
        prefs.edit().clear().commit()
        val dailyFile = java.io.File(context.filesDir, "power-daily.json")
        dailyFile.writeText("""[{"date":"2026-11-26","kwh":4.22},{"date":"2026-11-01","kwh":3.88}]""")

        val store = Store(context)
        val firstRead = store.readPowerDaily()
        assertEquals(2, firstRead.size)
        assertEquals("2026-11-25", firstRead[0].date)
        assertEquals("2026-10-31", firstRead[1].date)

        val secondRead = Store(context).readPowerDaily()
        assertEquals("2026-11-25", secondRead[0].date)
        assertEquals("2026-10-31", secondRead[1].date)
        dailyFile.delete()
    }
}
