package com.luolit.app.ui

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.luolit.app.core.data.sync.WebDav
import com.luolit.app.core.model.Exam
import com.luolit.app.core.model.Snapshot
import com.luolit.app.core.model.TimetableData
import com.luolit.app.core.model.User
import com.luolit.app.data.AppContainer
import com.luolit.app.data.Store
import com.luolit.app.model.Phase
import com.luolit.app.model.PowerUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 「退出并清除教务账户」保留缓存、手动考试与网盘配置。
 * 「完全退出」清除本机账号数据及网盘配置，保留设备偏好。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LogoutScopeTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val store by lazy { Store(context) }

    /** 与 ViewModel 共用同一个容器：校园卡/电费状态已经搬进容器里的 Controller。 */
    private lateinit var container: AppContainer

    @Before
    fun clear() {
        context.getSharedPreferences("litkb", Context.MODE_PRIVATE).edit().clear().commit()
    }

    private fun seeded(): TaskViewModel {
        store.session.cookie = "JSESSIONID=JW"
        store.session.cardCookie = "JSESSIONID=CARD"
        store.session.zhydCookie = "JSESSIONID=POWER"
        // 此用例只验证退出范围，不让冷启动补刷校外服务并改写会话。
        val now = System.currentTimeMillis()
        store.cardAt = now
        store.powerAt = now
        store.checkinLastAt = now
        store.powerBuilding = "子衿公寓"
        store.powerRoom = "子衿楼-220"
        store.powerKwh = "116.07"
        store.powerMoney = "65.00"
        store.writeSnapshot(Snapshot(data = TimetableData(), user = User("李小明", "B24000001")))
        store.writeManualExams(
            listOf(Exam("2026-12-21", "09:00", "10:40", "手动考试夹具", "待定", manual = true, id = "fixture")),
        )
        store.preference.dynamicColor = false
        store.preference.davServer = "https://dav.example.invalid/account/"
        store.preference.davDirectory = "/private-account"
        store.preference.davUser = "me@example.com"
        context.getSharedPreferences("litkb", Context.MODE_PRIVATE).edit()
            .putString("davPassword", "fixture-encrypted-password").commit()
        store.preference.davAutoUpload = true
        container = AppContainer(store)
        return TaskViewModel(container)
    }

    @Test
    fun `分别退出教务和统一身份仍保留教务缓存与网盘配置`() {
        val vm = seeded()
        vm.logoutEdu()
        vm.logoutSso()

        // 登录态清了（含校园卡与寝室电费）
        assertTrue(store.session.cookie.isBlank())
        assertTrue(store.session.cardCookie.isBlank())
        assertTrue(store.session.zhydCookie.isBlank())
        assertTrue(store.powerRoom.isBlank())
        assertTrue(store.powerKwh.isBlank())
        assertEquals(PowerUiState(), container.power.ui.value)
        // 缓存还在
        assertNotNullSnapshot(store.readSnapshot())
        // WebDAV 配置还在（密码走 Keystore 加密，Robolectric 下不可靠，只验明文项）
        assertEquals("me@example.com", store.preference.davUser)
        assertEquals("https://dav.example.invalid/account/", store.preference.davServer)
        assertEquals("/private-account", store.preference.davDirectory)
        assertEquals("me@example.com", container.dav.ui.value.user)
        assertEquals("https://dav.example.invalid/account/", container.dav.ui.value.server)
        assertEquals("/private-account", container.dav.ui.value.directory)
        assertTrue(container.dav.ui.value.hasPassword)
        assertTrue(container.dav.ui.value.autoUpload)
        val reopened = Store(context)
        assertEquals("me@example.com", reopened.preference.davUser)
        assertEquals("https://dav.example.invalid/account/", reopened.preference.davServer)
        assertEquals("/private-account", reopened.preference.davDirectory)
        assertTrue(reopened.preference.davHasPassword)
        assertTrue(reopened.preference.davAutoUpload)
        // **不回初始登录页**
        assertFalse("退出登录不该回初始页", container.edu.ui.value.phase == Phase.NeedLogin)
        assertTrue("退出后应进只读浏览", container.edu.ui.value.readOnly)
    }

    @Test
    fun `退出并清除教务账户保留手动考试且停止自动刷新`() {
        val vm = seeded()
        store.preference.autoEduRefreshOn = true

        vm.logoutEdu()

        val reopened = Store(context)
        assertFalse(reopened.preference.autoEduRefreshOn)
        assertEquals("手动考试夹具", reopened.readManualExams().single().course)
        assertTrue(reopened.readSnapshot() != null)
        assertTrue(reopened.session.cardBound)
    }

    @Test
    fun `退出登录会关掉依赖账号的提醒开关`() {
        val vm = seeded()
        store.preference.checkinReminderOn = true
        store.preference.classReminderOn = true
        store.preference.keepAliveOn = true

        vm.logoutEdu()

        assertFalse("查寝提醒要关掉，否则每晚还会响", store.preference.checkinReminderOn)
        assertFalse("课前提醒依赖课表账号", store.preference.classReminderOn)
        assertFalse("保活依赖已清掉的凭证", store.preference.keepAliveOn)
    }

    @Test
    fun `完全退出清除网盘配置并回到初始登录页`() {
        val vm = seeded()
        val davBeforeLogout = container.dav.ui.value
        assertTrue("必须检查已初始化的 DAV 控制器", container.dav.ui.value.server.isNotBlank())
        assertEquals("me@example.com", davBeforeLogout.user)
        assertEquals("https://dav.example.invalid/account/", davBeforeLogout.server)
        assertEquals("/private-account", davBeforeLogout.directory)
        assertTrue(davBeforeLogout.hasPassword)
        assertTrue(davBeforeLogout.autoUpload)
        vm.fullLogout()

        val davAfterLogout = container.dav.ui.value
        assertTrue("内存状态不应保留 DAV 用户", davAfterLogout.user.isBlank())
        assertFalse("内存状态不应保留 DAV 密码状态", davAfterLogout.hasPassword)
        assertFalse("完全退出后不应继续自动上传", davAfterLogout.autoUpload)
        assertEquals(WebDav.JIANGUOYUN_URL, davAfterLogout.server)
        assertEquals("/luolit", davAfterLogout.directory)
        val reopened = Store(context)
        assertTrue("重建的 Store 不应保留 DAV 用户", reopened.preference.davUser.isBlank())
        assertFalse("重建的 Store 不应保留 DAV 密码", reopened.preference.davHasPassword)
        assertFalse("重新构造后也不应继续自动上传", reopened.preference.davAutoUpload)
        assertEquals(WebDav.JIANGUOYUN_URL, reopened.preference.davServer)
        assertEquals("/luolit", reopened.preference.davDirectory)
        assertEquals("", reopened.preference.davUser)
        val rawPrefs = context.getSharedPreferences("litkb", Context.MODE_PRIVATE)
        assertFalse(rawPrefs.contains("davServer"))
        assertFalse(rawPrefs.contains("davDirectory"))
        assertFalse(rawPrefs.contains("davPassword"))

        assertTrue(store.session.cookie.isBlank())
        assertTrue(store.preference.davUser.isBlank())
        assertFalse(store.preference.davHasPassword)
        assertEquals(Phase.NeedLogin, container.edu.ui.value.phase)
        assertEquals(null, store.readSnapshot())
        assertTrue(store.readManualExams().isEmpty())
        assertFalse(store.preference.dynamicColor)
    }

    private fun assertNotNullSnapshot(s: Snapshot?) {
        assertTrue("缓存应保留", s != null)
    }
}
