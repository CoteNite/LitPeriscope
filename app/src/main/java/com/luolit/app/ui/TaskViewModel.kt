package com.luolit.app.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.luolit.app.core.data.jw.AuthLog
import com.luolit.app.core.data.security.SecretStore
import com.luolit.app.data.CasSso
import com.luolit.app.core.data.sync.SyncChannel
import com.luolit.app.data.AppContainer
import com.luolit.app.data.SessionGate
import com.luolit.app.data.Store
import com.luolit.app.feature.overview.OverviewLayout
import com.luolit.app.feature.overview.OverviewSection
import com.luolit.app.feature.settings.OverviewLayoutWriter
import com.luolit.app.feature.settings.PageLayout
import com.luolit.app.feature.settings.PageLayoutWriter
import com.luolit.app.login.WebSession
import com.luolit.app.model.NavPage
import com.luolit.app.notify.CheckinReminderScheduler
import com.luolit.app.notify.ClassReminderScheduler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * 外壳 ViewModel 的界面状态。
 *
 * **定时刷新不在这里。** 它曾经有一对 `AutoRefreshUi`（开关 / 间隔 / 上次触发时刻）
 * 挂在这份状态上，但唯一的写入方是旧 Web 界面的 `WebBridge` —— Web 界面删除后
 * 那两个 `enabled` 永远是 `false`，定时刷新整整一代版本没跑过。
 * 现在开关与间隔由 `RefreshController` 直接读写偏好，到期判定在
 * `AutoRefreshScheduler` 里现场算（见 `docs/DEFECTS.md` D1）：
 * **配置只有一份，就是偏好，中间不再有第二份内存副本需要同步。**
 */
data class UiState(
    /** 外部拉起指定页面（例如小组件点击跳转到 "schedule"）。 */
    val routeHint: String? = null,
    /**
     * 概览页卡片的排布（顺序 + 显隐）。
     *
     * 这是**接通**的：`MainActivity` 把它传给概览页，页面真按它决定渲染哪些卡、什么顺序；
     * 设置页的「概览卡片」那一页通过 [OverviewLayoutWriter] 改它。
     * （对比曾经的 `nav` 排布 —— 那个模型也在、也有单测，但界面层从不读它，已删除。）
     */
    val overview: OverviewLayout = OverviewLayout.Default,
    /**
     * 底部标签栏显示哪些页面。
     *
     * 与 [overview] 一样是**接通**的：`NativeApp` 按 `visible` 生成 `MochiTabItem`，
     * 设置页的「页面设置」通过 [PageLayoutWriter] 改它。概览与课表不可关。
     */
    val pages: PageLayout = PageLayout.Default,
)

/**
 * 外壳 ViewModel：定时刷新、概览排布与各块的入口转发。
 *
 * M2 拆分后它只剩「跨页面共享的界面状态」与「退出登录这类要同时动所有块的
 * 生命周期动作」；教务数据在 `data/edu/EduController`，校园卡 / 电费 / 澡堂 /
 * 统一身份在 `data/campus`，网盘在 `data/dav`，外观 / 通知 / 更新 / 诊断在 `data/settings`。
 *
 * **这里不再有「转发方法」。** 2026-12-05 清掉了一批零调用包装
 * （DAV 十一个、卡与电费十个、成绩两个），它们各自对应的 controller 早就能被
 * 设置页直接调，留着只会让「功能到底有没有」变得不可 `grep`
 * （见 `docs/DEFECTS.md` D6）。**新功能不要再往这里加转发层。**
 *
 * **这里不再有路由状态。** 曾经有一套 `Route` 枚举 + `_route: StateFlow<Route>` +
 * `NavLayout`（顺序与显隐），但自从界面改用 `MochiTabScaffold` + `NativeDestination`
 * 之后，没有任何界面代码读它 —— 标签选中项由 Mochi 自己的 state 管，二级页由
 * `MochiNavHost` 的字符串路由管。那套东西已经删掉，别再加回来。
 * 外部拉起页面仍然走 [UiState.routeHint]（字符串），由 `NativeApp` 解析。
 */
open class TaskViewModel(
    private val container: AppContainer,
) : ViewModel(), OverviewLayoutWriter, PageLayoutWriter {

    private val store: Store = container.store

    /** 账号代际在容器里，和所有 Controller 共用同一个数。 */
    private val gate: SessionGate = container.gate

    private val _state = MutableStateFlow(
        UiState(
            overview = OverviewLayout.parse(store.preference.overviewOrder, store.preference.overviewHidden),
            pages = PageLayout.parse(store.preference.navHidden),
        ),
    )
    val state: StateFlow<UiState> = _state.asStateFlow()

    /** 概览卡片排布的唯一状态流，由首页与设置页共用，避免 Activity 重建重复起流。 */
    val overviewLayout: StateFlow<OverviewLayout> = _state
        .map { it.overview }
        .distinctUntilChanged()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.Eagerly,
            initialValue = _state.value.overview,
        )

    /** 标签栏页面显隐的唯一状态流，`NativeApp` 与设置页共用。 */
    val pageLayout: StateFlow<PageLayout> = _state
        .map { it.pages }
        .distinctUntilChanged()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.Eagerly,
            initialValue = _state.value.pages,
        )

    private val autoRefreshScheduler = AutoRefreshScheduler(
        store = store,
        scope = viewModelScope,
        // 定时刷新也是「教务刷新」：刷完之后课表可能变了，同步课表那一路。
        // 用户拨的是「自动刷新」，不是「自动同步」，所以这里只同步课表 ——
        // 考试与设置不会因为一次定时刷新而改变。
        onRefreshEdu = {
            container.edu.refresh(
                silent = true,
                withCard = false,
                onFinished = { changed ->
                    if (changed) container.dav.autoSync(setOf(SyncChannel.Timetable))
                },
            )
        },
        onRefreshCard = { container.card.refresh() },
        onRefreshPower = {
            if (store.session.zhydBound || store.session.cardEverBound || CasSso.hasTgc(CasSso.readIdsCookie())) {
                container.power.fetch()
            }
        },
        onRefreshCheckin = { container.checkin.refreshStatus() },
        canAutoLoginEdu = container.eduAuth::canAutoLogin,
        // 调度器改了偏好里的「上次刷新时刻」，设置页那几行要跟着重读
        onTick = container.refresh::refresh,
    )

    init {
        // 网盘导入把磁盘数据换掉了：教务、考试、校园卡、外观、排布全部重读
        container.dav.onImported = ::reloadAfterDavImport
        // 教务恢复：定登录阶段 + 顺手补一次错过的刷新（校园卡 / 电费 / 网盘由容器回调接线）
        container.edu.restore()
        // 提醒的定时任务都排一遍；`refreshHealth()` 内部会同步保活任务并重读系统权限。
        // 定时刷新只在进程活着时跑（没有 WorkManager），所以开机这次要手动排。
        runCatching { ClassReminderScheduler.sync(store.appContext, store) }
        runCatching { CheckinReminderScheduler.sync(store.appContext, store) }
        container.notify.refreshHealth()
        autoRefreshScheduler.start()
    }

    // ------------------------------------------------------------------ 生命周期：登录与退出

    /*
     * 「拉起登录页」这件事**只由 `GradesViewModel.loginRequest` 一个计数器表达**。
     *
     * 这里原来还有一份 `TaskViewModel.requestLogin` / `consumeLoginRequest` 和
     * `UiState.loginRequest`。M2 把成绩页拆出独立 ViewModel 之后，界面侧改成只监听
     * `GradesViewModel` 那个计数器，外壳这份就没人读了 —— 但设置页的「重新登录」
     * 还在往里写。结果是一个只在部分入口生效的按钮：从成绩页点能弹登录页，
     * 从设置页点毫无反应，而且两条路都不报错。
     *
     * 教训已经写进 MEMORY：**同一个事件不许有两个计数器**。要新增入口，
     * 就往 `GradesViewModel.requestLogin()` 上接，不要另起一个。
     */

    /** 登录页把 Cookie 交回来：教务块换账号重刷。 */
    open fun onLoginResult(cookie: String?) = container.edu.onLoginResult(cookie)

    /**
     * 「退出教务账户」：**只退教务**，统一身份与校园卡不动，也不回初始登录页。
     *
     * 课表、成绩缓存留着（退出后仍可只读浏览，与 [fullLogout] 的差别就在这里），
     * WebDAV 配置留着。这个入口是「退出并清除教务账户」：已存密码一并抹掉，
     * 自动登录开关关掉，否则下一次刷新会拿着存下的密码静默登回去，「退出」等于没退。
     * （只拨开关不删密码是设置页「自动登录」那一组的事，两者不能合成一个动作。）
     *
     * 要连本地数据一起清空、回到初始登录页，用 [fullLogout]；要退统一身份用 [logoutSso]。
     */
    open fun logoutEdu() {
        AuthLog.record("Lifecycle", "logoutEdu")
        store.session.clearCookie()
        // 姓名/学号是账号信息：留着就还能在盘上看到「上一个登录的人是谁」
        store.session.userName = ""
        store.session.userId = ""
        store.session.sessionExpired = false
        // 账号都退了，定时刷新与提醒也一并停掉；凭证已清，不会再有静默登录。
        // resetSessionScoped() 覆盖自动刷新、课前 / 电费 / 查寝提醒与保活开关；
        // 随后同步调度器，把已经排好的闹钟真正取消（只清偏好会留下旧 PendingIntent）。
        store.preference.resetSessionScoped()
        runCatching { ClassReminderScheduler.sync(store.appContext, store) }
        runCatching { CheckinReminderScheduler.sync(store.appContext, store) }
        // resetSessionScoped() 只是删掉键，而 autoLogin 的默认值是「开」——
        // 必须显式写 false，否则退出后下一次刷新会拿存下的密码静默登回去。
        store.preference.eduAutoLoginOn = false
        // 退出 = 这个账号从这台设备上离开：密码也抹掉，下次要重新输。
        // （只是拨「自动登录」开关时不清密码 —— 那是两件事。）
        viewModelScope.launch(Dispatchers.IO) {
            store.session.secrets.forget(SecretStore.Scope.Edu)
        }
        // refreshHealth() 顺带同步保活任务，并让设置页重读开关与系统权限
        container.notify.refreshHealth()
        // **WebView 的 cookie 罐是另外一份会话**：不清它，下次点「登录」WebView 会带着
        // 旧 JSESSIONID 直接跳回内网，用户根本没机会输密码，看起来像「退出没生效」。
        WebSession.clear()
        // 正在飞的刷新结果一律作废（见 [SessionGate]）
        gate.bump()
        container.eduAuth.reset()
        // 阶段与只读态由教务块收尾（有缓存就留在只读浏览）
        container.edu.onLoggedOut()
        container.refresh.refresh()
    }

    /**
     * 「退出统一身份账户」：清统一身份登录态与密码，卡、电费、澡堂、查寝一起清。
     *
     * 重活都在 [CampusCoordinator.unbind]：那几块数字都挂在这个会话上，会话没了
     * 还留在盘上，换个人登录就会看到上一个人的余额与房号。教务账号不受影响。
     */
    open fun logoutSso() {
        AuthLog.record("Lifecycle", "logoutSso")
        container.campus.unbind("已退出统一身份账户")
        // 查寝的页面态不在 `CampusCoordinator` 手里，单独清一次
        container.checkin.reset()
        // 退出 = 不再自动重登。密码已随会话一起清掉（没有会话，那些数字就是别人的）
        store.preference.ssoAutoLoginOn = false
        gate.bump()
        container.refresh.refresh()
    }

    /**
     * 「完全退出」：清登录信息 + 本地数据 + WebDAV 配置，回到初始登录页。
     *
     * 与 [logout] 的区别：这个会把网盘配置一并抹掉（含 Keystore 加密的应用密码），
     * 并丢弃缓存，让 App 回到刚安装时的状态。设备偏好（主题、字号、页面排布）仍保留
     * —— 那是设备设置，不是账号数据。
     */
    open fun fullLogout() {
        AuthLog.record("Lifecycle", "fullLogout")
        gate.bump()
        val overview = _state.value.overview
        container.dav.resetForFullLogout()
        store.clearAll()
        container.checkin.reset()
        container.exams.reload()
        // 这几块的状态在自己手里，`store.clearAll()` 只清磁盘，不清内存里的 StateFlow；
        // 不重置的话「完全退出」之后旧余额还挂在进程里
        container.card.reset()
        container.power.reset()
        container.bath.reset()
        container.sso.reset()
        container.eduAuth.reset()
        // 连 WebView 的会话一起清：完全退出之后点「登录」必须重新输密码
        WebSession.clear()
        runCatching { ClassReminderScheduler.sync(store.appContext, store) }
        runCatching { CheckinReminderScheduler.sync(store.appContext, store) }
        container.notify.refreshHealth()
        container.edu.resetToLogin()
        // 这条提示以前写进 `UiState.toast`，而那个字段**没有任何消费方** ——
        // 于是「完全退出」之后屏幕上一句话都没有，用户不知道刚才发生了什么。
        // 一次性事件走 AppEvents，那是唯一在收的通道（`MainActivity` 订阅）。
        container.events.toast("已完全退出，本地数据与网盘配置已清除")
        _state.update { UiState(overview = overview) }
    }

    // ------------------------------------------------------------------ 教务入口转发

    /** 成绩 Repository 等其他数据源写入快照后，重新同步只读状态。 */
    open fun reloadSnapshotFromStore() = container.edu.reloadFromStore()

    // ------------------------------------------------------------------ 校园卡 & 寝室电费

    /*
     * 这一整块转发（绑卡、换 cookie、刷新、充值、支付回调、解绑）都删了。
     *
     * 真实的消费方一直是界面直连：绑卡走 `container.card::requestBind` +
     * `MainActivity` 的 launcher，充值走 `AppEvent.OpenPay`，刷新走
     * `AutoRefreshScheduler` 与概览页。这一层转发从来没有被点过，
     * 而它让「解绑到底有没有入口」这种问题查不出来 —— 看起来有 `unbindCard`，
     * 实际零调用（见 `docs/DEFECTS.md` D4 / D6）。
     *
     * 现在解绑由设置页直接调 `container.campus.unbind()`。
     */

    // ------------------------------------------------------------------ 自动登录凭证转发

    // 教务与统一身份这两套动作都由设置页通过 `SettingsViewModel.actions` 直接调
    // `container.eduAuth` / `container.sso` / `container.campus`。这里不再留中间包装 ——
    // 它们曾经存在、零调用，于是看起来「功能做好了，只差接线」，实际是整条链路不存在。
    // 诊断用的 `simulateSsoOffline` / `testSsoAutoLogin` 也一并删除：
    // 后台路径上没有弹窗能力，这两个动作给用户点只会把人踢下线，
    // 真正该给的入口是设置页那个「立即重试自动登录」。

    // ------------------------------------------------------------------ 定时刷新

    // 开关与间隔现在由设置页通过 `SettingsViewModel.actions` 直接调
    // `container.refresh`，调度器自己每 60 秒读一次偏好。
    // 这里曾经有 `setAutoRefresh` / `setAutoRefreshMinutes` 两个转发方法，
    // 唯一的调用方是旧 Web 界面的 `WebBridge`；Web 界面删除后它们成了孤儿，
    // 于是定时刷新整整一代版本没有跑过（见 `docs/DEFECTS.md` D1）。
    // **不要再加回来**：配置的唯一事实来源是偏好，不需要中间层。

    // ------------------------------------------------------------------ 路由与页面排布

    /** 外部拉起指定页面（小组件点击、通知点击）。 */
    open fun setRouteHint(routeId: String?) {
        val clean = routeId?.trim()?.takeIf { it.isNotEmpty() } ?: return
        _state.update { it.copy(routeHint = clean) }
    }

    /** 外壳跳完页之后把提示清掉，避免重建时又跳一次。 */
    open fun consumeRouteHint() {
        if (_state.value.routeHint != null) {
            _state.update { it.copy(routeHint = null) }
        }
    }

    /* ---- 概览卡片排布（`OverviewLayoutWriter` 的实现） ---------------- */

    /** 把某张卡上移 / 下移一格。 */
    override fun moveOverviewSection(section: OverviewSection, up: Boolean) =
        updateOverview { it.moved(section, up) }

    /** 显示 / 隐藏某张卡。最后一张关不掉，调用会被 [OverviewLayout.withVisible] 挡回。 */
    override fun setOverviewSectionVisible(section: OverviewSection, visible: Boolean) =
        updateOverview { it.withVisible(section, visible) }

    /** 恢复默认顺序，并把藏起来的卡全部放出来。 */
    override fun resetOverview() = updateOverview { OverviewLayout.Default }

    /**
     * 卡片排布变更的统一出口：先落盘再改状态。
     *
     * 与路由无关 —— 卡片排布不影响当前页，
     * 概览页就地重组，用户拖上去的那张卡立刻出现在新位置。
     */
    private fun updateOverview(block: (OverviewLayout) -> OverviewLayout) {
        val next = block(_state.value.overview)
        if (next == _state.value.overview) return
        store.preference.saveOverviewLayout(
            order = next.encodeOrder(),
            hidden = next.encodeHidden(),
            at = System.currentTimeMillis(),
        )
        _state.update { it.copy(overview = next) }
        container.dav.autoSync(setOf(SyncChannel.Prefs))
    }

    /* ---- 标签栏页面显隐（`PageLayoutWriter` 的实现） ---------------- */

    /**
     * 显示 / 隐藏某个标签页。概览与课表的关闭请求会被 [PageLayout.withVisible] 挡回。
     *
     * 落盘后立刻更新状态，`NativeApp` 的标签列表跟着重组 —— 用户拨完开关就看见
     * 底部少了一个按钮，不需要重启。
     */
    override fun setPageVisible(page: NavPage, visible: Boolean) = updatePages { it.withVisible(page, visible) }

    /** 恢复默认：五页全显示。 */
    override fun resetPages() = updatePages { PageLayout.Default }

    private fun updatePages(block: (PageLayout) -> PageLayout) {
        val next = block(_state.value.pages)
        if (next == _state.value.pages) return
        store.preference.navHidden = next.encode()
        _state.update { it.copy(pages = next) }
        container.dav.autoSync(setOf(SyncChannel.Prefs))
    }

    // ------------------------------------------------------------------ 网盘导入后的界面重读
    /**
     * 网盘导入完成：磁盘上的快照、手动考试、校园卡、电费、澡堂、查寝、偏好全换了，整份重读。
     */
    private fun reloadAfterDavImport() {
        container.edu.onDavImported()
        container.exams.reload()
        container.card.reload()
        container.power.reload()
        container.bath.reload()
        container.checkin.reload()
        container.appearance.reload()
        container.refresh.refresh()
        container.notify.reload()
        container.reloadScheduleViewMode()
        applyStoredLayout()
    }

    /**
     * 从磁盘把**排布**还原进 [UiState]。
     *
     * 只剩概览卡片一件：外观与称呼在 `AppearanceController` 里，那边有自己的
     * `reload()`；教务内容在 `EduController` 里，走 `onDavImported`。
     * （导航排布曾经也在这里，随 `NavLayout` 一起删了。）
     */
    private fun applyStoredLayout() = _state.update {
        it.copy(
            overview = OverviewLayout.parse(store.preference.overviewOrder, store.preference.overviewHidden),
            pages = PageLayout.parse(store.preference.navHidden),
        )
    }

    companion object {

        fun factory(container: AppContainer) = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                TaskViewModel(container) as T
        }
    }
}
