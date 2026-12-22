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
import com.luolit.app.model.DavUiState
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

    private fun seeded(davAutoUpload: Boolean = true): TaskViewModel {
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
        store.preference.davAutoUpload = davAutoUpload
        container = AppContainer(store)
        return TaskViewModel(container)
    }

    private fun seedSsoAutoLoginBlock(autoLoginOn: Boolean) {
        store.preference.apply {
            ssoAutoLoginOn = autoLoginOn
            ssoAutoBlockedReason = "dynamic_code"
            ssoAutoLastFailAt = 456L
            ssoAutoLastOkAt = 123L
            ssoAutoLoginDay = "2026-12-21"
            ssoAutoLoginCount = 3
        }
    }

    @Test
    fun `只退出统一身份认证保留教务会话与网盘配置`() {
        val vm = seeded(davAutoUpload = false)
        seedSsoAutoLoginBlock(autoLoginOn = true)
        val davUiFlow = container.dav.ui

        vm.logoutSso()

        val reopened = Store(context)
        assertEquals("JSESSIONID=JW", reopened.session.cookie)
        assertTrue(reopened.session.cardCookie.isBlank())
        assertTrue(reopened.session.zhydCookie.isBlank())
        assertTrue(store.powerRoom.isBlank())
        assertTrue(store.powerKwh.isBlank())
        assertEquals(PowerUiState(), container.power.ui.value)
        assertNotNullSnapshot(reopened.readSnapshot())
        assertDavConfigurationRetained(davUiFlow.value, reopened)
        with(reopened.preference) {
            assertFalse(ssoAutoLoginOn)
            assertEquals("", ssoAutoBlockedReason)
            assertEquals(0L, ssoAutoLastFailAt)
            assertEquals(0L, ssoAutoLastOkAt)
            assertEquals(0, ssoAutoLoginCount)
        }
        assertFalse("只退统一身份不应回到初始入口", container.edu.ui.value.phase == Phase.NeedLogin)
    }

    @Test
    fun `退出并清除教务账户停止教务刷新且保留统一身份重登状态`() {
        val vm = seeded(davAutoUpload = false)
        store.preference.autoEduRefreshOn = true
        store.preference.eduAutoLoginOn = true
        seedSsoAutoLoginBlock(autoLoginOn = false)
        val davUiFlow = container.dav.ui

        vm.logoutEdu()

        val reopened = Store(context)
        assertTrue("只退教务后不应保留教务 Cookie", reopened.session.cookie.isBlank())
        assertFalse(reopened.preference.autoEduRefreshOn)
        assertFalse(reopened.preference.eduAutoLoginOn)
        assertEquals("手动考试夹具", reopened.readManualExams().single().course)
        assertNotNullSnapshot(reopened.readSnapshot())
        assertTrue("只退教务后仍可浏览缓存", container.edu.ui.value.readOnly)
        assertFalse("有缓存时不应回到初始入口", container.edu.ui.value.phase == Phase.NeedLogin)
        assertTrue(reopened.session.cardBound)
        assertDavConfigurationRetained(davUiFlow.value, reopened)
        with(reopened.preference) {
            assertFalse(ssoAutoLoginOn)
            assertEquals("dynamic_code", ssoAutoBlockedReason)
            assertEquals(456L, ssoAutoLastFailAt)
            assertEquals(123L, ssoAutoLastOkAt)
            assertEquals("2026-12-21", ssoAutoLoginDay)
            assertEquals(3, ssoAutoLoginCount)
        }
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
        seedSsoAutoLoginBlock(autoLoginOn = false)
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
        with(reopened.preference) {
            assertTrue("完全退出后不应继承旧账号的自动登录设置", ssoAutoLoginOn)
            assertEquals("", ssoAutoBlockedReason)
            assertEquals(0L, ssoAutoLastFailAt)
            assertEquals(0L, ssoAutoLastOkAt)
            assertEquals("", ssoAutoLoginDay)
            assertEquals(0, ssoAutoLoginCount)
        }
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

    private fun assertDavConfigurationRetained(live: DavUiState, reopened: Store) {
        with(live) {
            assertEquals("me@example.com", user)
            assertEquals("https://dav.example.invalid/account/", server)
            assertEquals("/private-account", directory)
            assertTrue(hasPassword)
            assertFalse(autoUpload)
        }
        // 密码只检查保存状态，不解密夹具。
        with(reopened.preference) {
            assertEquals("me@example.com", davUser)
            assertEquals("https://dav.example.invalid/account/", davServer)
            assertEquals("/private-account", davDirectory)
            assertTrue(davHasPassword)
            // 默认开启；删除已关闭的设置也必须让测试失败。
            assertFalse(davAutoUpload)
        }
    }

    private fun assertNotNullSnapshot(s: Snapshot?) {
        assertTrue("缓存应保留", s != null)
    }
}
