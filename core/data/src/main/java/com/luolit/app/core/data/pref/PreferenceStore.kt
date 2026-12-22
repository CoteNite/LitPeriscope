package com.luolit.app.core.data.pref

import android.content.Context
import android.content.SharedPreferences
import java.io.IOException
import androidx.core.content.edit
import com.luolit.app.core.data.security.SyncSecret
import com.luolit.app.core.data.sync.SyncPrefs
import com.luolit.app.core.data.sync.RecordSync
import com.luolit.app.core.data.sync.SyncRecord
import com.luolit.app.core.data.sync.SyncRecords
import com.luolit.app.core.data.sync.WebDav
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

/**
 * 用户偏好：主题、卡片排布、提醒开关、WebDAV 配置。
 *
 * 与 [com.luolit.app.core.data.session.SessionStore] 的分界很简单：
 * **卸载重装后仍然希望保留的、且不涉及账号的**，归这里；登录凭据归那边；
 * 从服务器拉回来的余额、电费、课表归各自的缓存/仓库。
 *
 * 所有读取都走 [str] / [num] 的「看磁盘实际类型」策略，不用 `getString` / `getInt`
 * 直接强转 —— 那是启动路径上的类崩溃源：刷机迁移、降级安装、手工导入偏好都可能把
 * 同一个 key 写成另一种类型，强转会抛 ClassCastException，用户连设置页都进不去。
 */
class PreferenceStore(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences(FILE, Context.MODE_PRIVATE)

    private fun str(key: String, def: String = ""): String = prefs.all[key] as? String ?: def

    private fun num(key: String, def: Long): Long = (prefs.all[key] as? Number)?.toLong() ?: def

    fun readPrefRecords(): SyncRecords = synchronized(prefSyncLock) {
        val stored = RecordSync.decode(str(KEY_PREF_RECORDS)).orEmpty()
        val current = prefs.all
        val legacyAt = prefAt.coerceAtLeast(0)
        SyncablePrefs.mapNotNull { key ->
            val value = when (val raw = current[key]) {
                is String -> JsonPrimitive(raw)
                is Number -> JsonPrimitive(raw.toLong())
                else -> null
            }
            val old = stored[key]
            when {
                old != null && old.value == value -> key to old
                value != null -> key to SyncRecord(legacyAt, value)
                else -> null
            }
        }.toMap()
    }

    private fun writeSyncPref(key: String, value: JsonPrimitive) = synchronized(prefSyncLock) {
        val before = readPrefRecords()
        val after = RecordSync.update(before, RecordSync.values(before) + (key to value), System.currentTimeMillis())
        if (before != after) writePrefRecords(after, setOf(key))
    }

    fun mergePrefRecords(incoming: SyncRecords): Boolean = synchronized(prefSyncLock) {
        val valid = incoming.filter { (key, record) -> key in SyncablePrefs && validSyncValue(key, record) }
        val before = readPrefRecords()
        val after = RecordSync.merge(before, valid)
        val changed = after.keys.filter { before[it]?.value != after[it]?.value }.toSet()
        if (before != after) writePrefRecords(after, changed)
        changed.isNotEmpty()
    }

    private fun validSyncValue(key: String, record: SyncRecord): Boolean {
        if (record.value == null) return true
        val value = record.value as? JsonPrimitive ?: return false
        return when (key) {
            KEY_THEME_SEED -> !value.isString && value.longOrNull != null
            KEY_AUTO_EDU_MIN, KEY_AUTO_CARD_MIN -> !value.isString && value.intOrNull?.let { it in 15..1440 } == true
            KEY_DYNAMIC_COLOR, KEY_GLASS_EFFECT, KEY_AUTO_EDU_ON, KEY_AUTO_CARD_ON,
            KEY_CLASS_REMINDER_ON, KEY_POWER_LOW_ALERT_ON, KEY_CHECKIN_REMINDER_ON, KEY_KEEP_ALIVE_ON ->
                value.isString && value.content in setOf("on", "off")
            KEY_SCHEDULE_VIEW_MODE -> value.isString && value.content in setOf("week", "day")
            else -> value.isString
        }
    }

    private fun writePrefRecords(records: SyncRecords, keys: Set<String>) {
        val edit = prefs.edit()
        keys.forEach { key -> edit.putSyncValue(key, records[key]?.value as? JsonPrimitive) }
        edit.putString(KEY_PREF_RECORDS, RecordSync.encode(records))
        if (keys.isNotEmpty()) edit.putLong(KEY_PREF_AT, System.currentTimeMillis())
        if (!edit.commit()) throw IOException("无法保存设置同步记录")
    }

    private fun SharedPreferences.Editor.putSyncValue(key: String, value: JsonPrimitive?) {
        when {
            value == null -> remove(key)
            key == KEY_THEME_SEED -> putLong(key, requireNotNull(value.longOrNull))
            key == KEY_AUTO_EDU_MIN || key == KEY_AUTO_CARD_MIN -> putInt(key, requireNotNull(value.intOrNull))
            else -> putString(key, value.content)
        }
    }

    /* ---- 外观 --------------------------------------------------------- */

    /** `system` / `light` / `dark`。空串表示还没迁移过，由界面用 [legacyTheme] 翻译一次后写回。 */
    var themeMode: String
        get() = str(KEY_THEME_MODE)
        set(value) = writeSyncPref(KEY_THEME_MODE, JsonPrimitive(value))

    /**
     * 界面**已经算好**的深浅结果，给桌面小组件用。
     *
     * 为什么不叫小组件自己去判断：小组件跑在主进程之外的后台渲染路径上，
     * `applicationContext.resources.configuration` 那份 `uiMode` 在这里不可靠 ——
     * 实测「跟随系统 + 系统深色」时它读到的是浅色，于是桌面卡片一直是白的，
     * 而显式选「深色」时又正常。差别只在「谁来判断系统深不深」这一句。
     *
     * 界面每次确定深浅（启动首帧、用户切模式、系统深浅变化）都会写一次，
     * 小组件只做一个 `== "dark"` 的判断，不再有自己的系统深浅逻辑。
     */
    var resolvedDark: Boolean
        get() = resolvedDarkOrNull ?: false
        set(value) = prefs.edit { putString(KEY_RESOLVED_DARK, if (value) "dark" else "light") }

    /**
     * 和 [resolvedDark] 同源，但没有值时返回 `null` 而不是 `false`。
     *
     * 小组件要能区分「界面说过是浅色」和「界面还没写过」：前者照办，后者得自己
     * 兜底算一次（比如进程只为渲染卡片而被拉起，界面根本没跑起来）。
     */
    val resolvedDarkOrNull: Boolean?
        get() = when (str(KEY_RESOLVED_DARK).trim().lowercase()) {
            "dark" -> true
            "light" -> false
            else -> null
        }

    /** 旧版唯一的 `theme` 字段，只用于一次性迁移。 */
    val legacyTheme: String?
        get() = prefs.all[KEY_THEME_LEGACY] as? String

    fun clearLegacyTheme() = prefs.edit { remove(KEY_THEME_LEGACY) }

    /** 只翻译老设备已有的主题，不把首次启动的缺省值记成一次用户编辑。 */
    fun migrateLegacyTheme(value: String) = prefs.edit {
        putString(KEY_THEME_MODE, value)
        remove(KEY_THEME_LEGACY)
    }

    /**
     * 是否跟随壁纸动态取色，默认开。
     *
     * ## 这里为什么只剩一个键
     *
     * 曾经这一带有 `fontScale` / `dockStyle` / `amoled` / `haptics` / `scheduleViewMode` /
     * `hideEmptyWeekend` / `scheduleDays` 七个偏好。它们全部满足同一个特征：**读写正常、
     * 还进同步包，但渲染层一次都没读过** —— 也就是「存着但拨了不会变」。
     *
     * 2026-12-04 按「没有消费方的偏好不许做成开关」的约定一次清完。
     * `themeLight` / `themeDark`（浅色/深色分别用哪套主题）漏到了 2026-12-05 才清掉 ——
     * 同一特征、同一结局：README 写着这个功能，而 `ThemeMode` 只有三档，渲染层从没读过。
     *
     * 旧设备上残留的键**不主动清理**：没人读就无害，主动 `remove` 反而会让回滚到旧版本的
     * 用户丢设置。老同步包里的这些字段由 `SyncPrefs` 的 `ignoreUnknownKeys` 跳过。
     */
    var dynamicColor: Boolean
        get() = str(KEY_DYNAMIC_COLOR, "on") != "off"
        set(value) = writeSyncPref(KEY_DYNAMIC_COLOR, JsonPrimitive(if (value) "on" else "off"))

    /** 不跟壁纸取色时的主题色（ARGB）。0 = 还没选过，用默认洛理蓝。 */
    var themeSeed: Long
        get() = num(KEY_THEME_SEED, 0L)
        set(value) = writeSyncPref(KEY_THEME_SEED, JsonPrimitive(value))

    /**
     * 液态玻璃（栏、控件、菜单、面板的模糊与折射）。
     *
     * 默认开着 —— 这是 Mochi 的默认外观，也是设计上想要的样子。给开关是因为它在
     * 高分屏上确实有代价：本机 1440×3200 / 120Hz 实测，滚动时 p50 从 9ms 涨到
     * 14ms（概览页），关掉能明显更跟手。**不是每个用户都需要**，所以交给用户。
     *
     * 与 `MochiGraphics.level` 的分工：那个管「这台设备画不画得起」（Android 13
     * 以下没有 AGSL，自动降级），这个管「用户想不想要」。两者是「与」，不是「或」。
     */
    var glassEffect: Boolean
        get() = str(KEY_GLASS_EFFECT, "on") != "off"
        set(value) = writeSyncPref(KEY_GLASS_EFFECT, JsonPrimitive(if (value) "on" else "off"))

    /** 课表视图模式：`week` = 整周课表网格，`day` = 单日长条时间轴。由课表页分段切换器直接消费。 */
    var scheduleViewMode: String
        get() = str(KEY_SCHEDULE_VIEW_MODE, "week")
        set(value) = writeSyncPref(KEY_SCHEDULE_VIEW_MODE, JsonPrimitive(value))

    /* ---- 卡片排布 ----------------------------------------------------- */

    /**
     * 概览卡片的顺序与隐藏项，各存一行逗号分隔的名字。
     *
     * 存名字而不是下标：名字是对外语义，删掉某个区块、调整枚举顺序都不会让老数据错位；
     * 下标会在任何一次枚举改动后把「考试」读到「成绩」上去。
     *
     * （导航页的 `navOrder` 曾经也在这里，随 `NavLayout` 一起删了 —— 标签顺序固定，
     * 界面层从来没读过它。**显隐**在 2026-12-09 以 `navHidden` 重新加回来，这一次
     * `NativeApp` 真的按它生成标签栏，设置里的「页面设置」就是它的开关。）
     */
    var overviewOrder: String
        get() = str(KEY_OVERVIEW_ORDER)
        set(value) = writeSyncPref(KEY_OVERVIEW_ORDER, JsonPrimitive(value))

    var overviewHidden: String
        get() = str(KEY_OVERVIEW_HIDDEN)
        set(value) = writeSyncPref(KEY_OVERVIEW_HIDDEN, JsonPrimitive(value))

    /**
     * 原子同步落盘概览卡片顺序、隐藏项与偏好时间戳。
     *
     * 用 `commit = true` 而非三次独立异步 `apply()`：用户改完卡片顺序立刻划掉进程时，
     * 异步写盘可能还没刷完，重进就会退回旧顺序。
     */
    fun saveOverviewLayout(order: String, hidden: String, at: Long) {
        prefs.edit(commit = true) {
            putString(KEY_OVERVIEW_ORDER, order)
            putString(KEY_OVERVIEW_HIDDEN, hidden)
            putLong(KEY_PREF_AT, at)
        }
    }

    /* ---- 页面显隐 ----------------------------------------------------- */

    /**
     * 底部标签栏里被关掉的页面，逗号分隔的页面 key（`exams,grades,campus`）。
     *
     * 空串 = 全部显示，老用户没有这个键，升级后与以前完全一致。
     * 存 key 而不是下标：调整枚举顺序不会把「考试」的开关读到「成绩」上去。
     * 概览与课表不可关，解析时会强制放出来（见 `PageLayout.parse`）。
     */
    var navHidden: String
        get() = str(KEY_NAV_HIDDEN)
        set(value) = writeSyncPref(KEY_NAV_HIDDEN, JsonPrimitive(value))

    /** 概览首行称呼：`real` = 真实姓名，`nick` = 昵称。 */
    var nameMode: String
        get() = str(KEY_NAME_MODE, "real")
        set(value) = writeSyncPref(KEY_NAME_MODE, JsonPrimitive(value))

    /** 昵称。空串 = 没设过，界面回落成「同学」。 */
    var nickname: String
        get() = str(KEY_NICKNAME)
        set(value) = writeSyncPref(KEY_NICKNAME, JsonPrimitive(value))

    /**
     * 桌面图标样式（`LauncherIcon.name`）。
     *
     * 只影响本机桌面上显示哪个图标，不进同步包：换台设备可能喜欢另一个，
     * 而且图标别名是随 APK 安装的，同步过来也没意义。
     */
    var launcherIcon: String
        get() = str(KEY_LAUNCHER_ICON, "Default")
        set(value) = prefs.edit { putString(KEY_LAUNCHER_ICON, value) }

    /**
     * 是否每天自动检查一次更新，默认关。
     *
     * 只是「查 + 通知」，不静默安装；下载仍走系统浏览器。
     */
    var autoUpdateCheck: Boolean
        get() = str(KEY_AUTO_UPDATE_CHECK, "off") == "on"
        set(value) = prefs.edit { putString(KEY_AUTO_UPDATE_CHECK, if (value) "on" else "off") }

    /** 上次自动检查更新的日期（`yyyy-MM-dd`）。空串 = 从没查过。 */
    var updateLastCheckDate: String
        get() = str(KEY_UPDATE_LAST_CHECK_DATE)
        set(value) = prefs.edit { putString(KEY_UPDATE_LAST_CHECK_DATE, value) }

    /** 上次已经通知过的版本号，避免同一个版本每天弹一次。 */
    var updateNotifiedVersion: String
        get() = str(KEY_UPDATE_NOTIFIED_VERSION)
        set(value) = prefs.edit { putString(KEY_UPDATE_NOTIFIED_VERSION, value) }

    /*
     * 分通道基线：三类数据分开存、分开判断，所以各自记一份「上次同步完成时的云端内容哈希」。
     *
     * 为什么不能共用一个：改主题只该影响设置那一路。共用时设置一变，考试的基线也跟着失效，
     * 于是每次改外观都会把考试判成「云端变过」，走一遍没必要的合并。
     */
    var davExamsHash: String
        get() = str(KEY_DAV_EXAMS_HASH)
        set(value) = prefs.edit { putString(KEY_DAV_EXAMS_HASH, value) }

    var davPrefsHash: String
        get() = str(KEY_DAV_PREFS_HASH)
        set(value) = prefs.edit { putString(KEY_DAV_PREFS_HASH, value) }

    var davTimetableHash: String
        get() = str(KEY_DAV_TIMETABLE_HASH)
        set(value) = prefs.edit { putString(KEY_DAV_TIMETABLE_HASH, value) }

    /*
     * 已执行过的一次性覆盖指令编号（见 `CoverNext`）。
     *
     * 两个作用，缺一不可：
     *  1. 上传方点「上传本机」后立刻把编号记成自己的 —— 否则它下次同步会看到
     *     自己写的标记，执行一遍、再清掉，另一台设备永远看不到这条指令；
     *  2. 接收方执行完记下编号 —— 清标记要上传，上传失败时标记还挂着，
     *     没有这个记录就会每同步一次覆盖一遍本机，把用户新加的东西抹掉。
     */
    var davExamsCoverDone: String
        get() = str(KEY_DAV_EXAMS_COVER)
        set(value) = prefs.edit { putString(KEY_DAV_EXAMS_COVER, value) }

    var davPrefsCoverDone: String
        get() = str(KEY_DAV_PREFS_COVER)
        set(value) = prefs.edit { putString(KEY_DAV_PREFS_COVER, value) }

    var davTimetableCoverDone: String
        get() = str(KEY_DAV_TIMETABLE_COVER)
        set(value) = prefs.edit { putString(KEY_DAV_TIMETABLE_COVER, value) }

    /** 某一路已执行过的覆盖指令编号；[channelKey] 见 `SyncChannel.key`。 */
    fun davCoverDone(channelKey: String): String = when (channelKey) {
        "exams" -> davExamsCoverDone
        "prefs" -> davPrefsCoverDone
        "timetable" -> davTimetableCoverDone
        else -> ""
    }

    fun setDavCoverDone(channelKey: String, coverId: String) {
        when (channelKey) {
            "exams" -> davExamsCoverDone = coverId
            "prefs" -> davPrefsCoverDone = coverId
            "timetable" -> davTimetableCoverDone = coverId
        }
    }

    /** 某一路的基线；[channelKey] 见 `SyncChannel.key`。 */
    fun davBaseline(channelKey: String): String = when (channelKey) {
        "exams" -> davExamsHash
        "prefs" -> davPrefsHash
        "timetable" -> davTimetableHash
        else -> ""
    }

    fun setDavBaseline(channelKey: String, hash: String) {
        when (channelKey) {
            "exams" -> davExamsHash = hash
            "prefs" -> davPrefsHash = hash
            "timetable" -> davTimetableHash = hash
        }
    }

    /* ---- 定时刷新与提醒 ----------------------------------------------- */

    var autoEduRefreshOn: Boolean
        get() = str(KEY_AUTO_EDU_ON) == "on"
        set(value) = writeSyncPref(KEY_AUTO_EDU_ON, JsonPrimitive(if (value) "on" else "off"))

    /** 间隔（分钟），限制在 15 分钟到 24 小时之间。 */
    var autoEduRefreshMinutes: Int
        get() = num(KEY_AUTO_EDU_MIN, 60L).toInt().coerceIn(15, 1440)
        set(value) = writeSyncPref(KEY_AUTO_EDU_MIN, JsonPrimitive(value.coerceIn(15, 1440)))

    var autoEduRefreshAt: Long
        get() = num(KEY_AUTO_EDU_AT, 0L)
        set(value) = prefs.edit { putLong(KEY_AUTO_EDU_AT, value) }

    var autoCardRefreshOn: Boolean
        get() = str(KEY_AUTO_CARD_ON) == "on"
        set(value) = writeSyncPref(KEY_AUTO_CARD_ON, JsonPrimitive(if (value) "on" else "off"))

    var autoCardRefreshMinutes: Int
        get() = num(KEY_AUTO_CARD_MIN, 60L).toInt().coerceIn(15, 1440)
        set(value) = writeSyncPref(KEY_AUTO_CARD_MIN, JsonPrimitive(value.coerceIn(15, 1440)))

    var autoCardRefreshAt: Long
        get() = num(KEY_AUTO_CARD_AT, 0L)
        set(value) = prefs.edit { putLong(KEY_AUTO_CARD_AT, value) }

    var classReminderOn: Boolean
        get() = str(KEY_CLASS_REMINDER_ON) == "on"
        set(value) = writeSyncPref(KEY_CLASS_REMINDER_ON, JsonPrimitive(if (value) "on" else "off"))

    /** 已提醒过的那节课，避免同节课重复通知。 */
    var lastClassReminderKey: String
        get() = str(KEY_CLASS_REMINDER_LAST_KEY)
        set(value) = prefs.edit { putString(KEY_CLASS_REMINDER_LAST_KEY, value) }

    var powerLowAlertOn: Boolean
        get() = str(KEY_POWER_LOW_ALERT_ON) == "on"
        set(value) = writeSyncPref(KEY_POWER_LOW_ALERT_ON, JsonPrimitive(if (value) "on" else "off"))

    var powerLowAlertAt: Long
        get() = num(KEY_POWER_LOW_ALERT_AT, 0L)
        set(value) = prefs.edit { putLong(KEY_POWER_LOW_ALERT_AT, value) }

    var keepAliveOn: Boolean
        get() = str(KEY_KEEP_ALIVE_ON) == "on"
        set(value) = writeSyncPref(KEY_KEEP_ALIVE_ON, JsonPrimitive(if (value) "on" else "off"))

    var keepAliveLastAt: Long
        get() = num(KEY_KEEP_ALIVE_LAST_AT, 0L)
        set(value) = prefs.edit { putLong(KEY_KEEP_ALIVE_LAST_AT, value) }

    var keepAliveNextAt: Long
        get() = num(KEY_KEEP_ALIVE_NEXT_AT, 0L)
        set(value) = prefs.edit { putLong(KEY_KEEP_ALIVE_NEXT_AT, value) }

    var keepAliveLastSummary: String
        get() = str(KEY_KEEP_ALIVE_LAST_SUMMARY)
        set(value) = prefs.edit { putString(KEY_KEEP_ALIVE_LAST_SUMMARY, value) }

    var checkinReminderOn: Boolean
        get() = str(KEY_CHECKIN_REMINDER_ON) == "on"
        set(value) = writeSyncPref(KEY_CHECKIN_REMINDER_ON, JsonPrimitive(if (value) "on" else "off"))

    var checkinReminderLastDate: String
        get() = str(KEY_CHECKIN_REMINDER_LAST_DATE)
        set(value) = prefs.edit { putString(KEY_CHECKIN_REMINDER_LAST_DATE, value) }

    var checkinReminderNextAt: Long
        get() = num(KEY_CHECKIN_REMINDER_NEXT_AT, 0L)
        set(value) = prefs.edit { putLong(KEY_CHECKIN_REMINDER_NEXT_AT, value) }

    /**
     * 教务自动重登开关。
     *
     * 默认 `on`：第一次登录时登录页默认勾选「记住账号密码」，存下来就应该能自己续上；
     * 用户明确关掉才不再用存下的密码重登。旧的 `"on"/"off"` 字符串格式沿用。
     */
    var eduAutoLoginOn: Boolean
        get() = str(KEY_EDU_AUTO_LOGIN_ON, "on") == "on"
        set(value) = prefs.edit { putString(KEY_EDU_AUTO_LOGIN_ON, if (value) "on" else "off") }

    /** 统一身份自动重登开关，语义同 [eduAutoLoginOn]。 */
    var ssoAutoLoginOn: Boolean
        get() = str(KEY_SSO_AUTO_LOGIN_ON, "on") == "on"
        set(value) = prefs.edit { putString(KEY_SSO_AUTO_LOGIN_ON, if (value) "on" else "off") }

    /** 最近一次自动重登被熔断的原因（`dynamic_code` / `bad_credentials`）。 */
    var ssoAutoBlockedReason: String
        get() = str(KEY_SSO_AUTO_BLOCKED)
        set(value) = prefs.edit { putString(KEY_SSO_AUTO_BLOCKED, value) }

    var ssoAutoLastFailAt: Long
        get() = num(KEY_SSO_AUTO_FAIL_AT, 0L)
        set(value) = prefs.edit { putLong(KEY_SSO_AUTO_FAIL_AT, value) }

    /**
     * 最近一次**成功**自动重登的时刻。
     *
     * 和 [ssoAutoLastFailAt] 分开是因为两者语义相反：失败要冷却，成功反而说明
     * 「凭证是对的」，但**成功不等于会话粘住了** —— 如果学校那边登完立刻把会话踢掉，
     * 每 15 分钟的探针就会各登一次，一天 96 次。所以成功也要有一个最小间隔。
     */
    var ssoAutoLastOkAt: Long
        get() = num(KEY_SSO_AUTO_OK_AT, 0L)
        set(value) = prefs.edit { putLong(KEY_SSO_AUTO_OK_AT, value) }

    /** 日计数所属的那一天（`yyyy-MM-dd`）。换天时 [ssoAutoLoginCount] 归零。 */
    var ssoAutoLoginDay: String
        get() = str(KEY_SSO_AUTO_DAY)
        set(value) = prefs.edit { putString(KEY_SSO_AUTO_DAY, value) }

    /** 当天真正发起过几次 CAS 登录（失败也算 —— 撞风控的是「发起」，不是「成功」）。 */
    var ssoAutoLoginCount: Int
        get() = num(KEY_SSO_AUTO_COUNT, 0L).toInt()
        set(value) = prefs.edit { putLong(KEY_SSO_AUTO_COUNT, value.toLong()) }

    /** 累计发起的自动重登次数（诊断页展示，跨天/跨账号都保留）。 */
    var ssoAutoTotalAttempts: Int
        get() = num(KEY_SSO_AUTO_TOTAL, 0L).toInt()
        set(value) = prefs.edit { putLong(KEY_SSO_AUTO_TOTAL, value.toLong()) }

    /** 累计成功的自动重登次数。 */
    var ssoAutoSuccessCount: Int
        get() = num(KEY_SSO_AUTO_SUCCESS, 0L).toInt()
        set(value) = prefs.edit { putLong(KEY_SSO_AUTO_SUCCESS, value.toLong()) }

    /** 累计失败的自动重登次数。 */
    var ssoAutoFailCount: Int
        get() = num(KEY_SSO_AUTO_FAIL, 0L).toInt()
        set(value) = prefs.edit { putLong(KEY_SSO_AUTO_FAIL, value.toLong()) }

    /* ---- WebDAV 同步（默认坚果云） ------------------------------------- */

    /** 服务器地址。默认值只在这里给，设置页展示的就是它。 */
    var davServer: String
        get() = str(KEY_DAV_SERVER, WebDav.JIANGUOYUN_URL)
        set(value) = prefs.edit { putString(KEY_DAV_SERVER, value) }

    var davDirectory: String
        get() = str(KEY_DAV_DIR, "/luolit")
        set(value) = prefs.edit { putString(KEY_DAV_DIR, value) }

    var davUser: String
        get() = str(KEY_DAV_USER)
        set(value) = prefs.edit { putString(KEY_DAV_USER, value) }

    /**
     * 应用密码（坚果云「生成应用密码」那串，不是登录密码）。
     *
     * 落盘的是 [SyncSecret] 加密后的密文。加解密走 Keystore，第一次会调 KeyGenerator，
     * 比读字符串慢，所以只在设置页与同步时读写，不在启动路径上。
     */
    var davPassword: String
        get() = SyncSecret.decrypt(str(KEY_DAV_PASS))
        set(value) = prefs.edit { putString(KEY_DAV_PASS, SyncSecret.encrypt(value)) }

    /** 有没有存过应用密码（不解密就能判断，避免为了显示开关去动 Keystore）。 */
    val davHasPassword: Boolean get() = str(KEY_DAV_PASS).isNotEmpty()

    /**
     * 刷新成功后自动上传（默认开）。
     *
     * 缺省为开而不是「没存过就算关」：开关真正接线之前，只要配过网盘就每次刷新都上传，
     * 老用户盘上的这个 key 是空的。读成关会让他们的云端备份无声停掉。
     */
    var davAutoUpload: Boolean
        get() = str(KEY_DAV_AUTO_UP, "on") == "on"
        set(value) = prefs.edit { putString(KEY_DAV_AUTO_UP, if (value) "on" else "off") }

    var davLastSyncAt: Long
        get() = num(KEY_DAV_LAST, 0L)
        set(value) = prefs.edit { putLong(KEY_DAV_LAST, value) }

    /**
     * 设备偏好的「版本时间」。
     *
     * 每次改主题、动态取色、称呼或卡片排布都记一下，用来给同步包标 `prefAt`。
     * 不用于自动合并：偏好没有可靠的合并规则，只用来在界面上说「云端偏好是什么时候的」。
     */
    var prefAt: Long
        get() = num(KEY_PREF_AT, 0L)
        set(value) = prefs.edit { putLong(KEY_PREF_AT, value) }

    /**
     * 首次使用引导进度（纯本机状态，不进 WebDAV 同步包、不随退出登录重置）。
     *
     * 取值：
     *  - `""`：尚未判定（首次启动本版本时根据是否已有历史使用记录分流到 `done` 或 `active`）；
     *  - `"active"`：新装引导进行中，中途退出重启从 [onboardingStep] 继续；
     *  - `"done"`：已完成（或由旧版有记录用户升级跳过），后续登出、过期、更新均不再触发。
     */
    var onboardingState: String
        get() = str(KEY_ONBOARDING_STATE)
        set(value) = prefs.edit(commit = true) { putString(KEY_ONBOARDING_STATE, value) }

    var onboardingStep: Int
        get() = num(KEY_ONBOARDING_STEP, 0L).toInt().coerceIn(0, 3)
        set(value) = prefs.edit(commit = true) { putInt(KEY_ONBOARDING_STEP, value.coerceIn(0, 3)) }

    var onboardingCloudSkipped: Boolean
        get() = str(KEY_ONBOARDING_CLOUD_SKIPPED) == "on"
        set(value) = prefs.edit(commit = true) {
            putString(KEY_ONBOARDING_CLOUD_SKIPPED, if (value) "on" else "off")
        }

    fun saveOnboardingProgress(state: String, step: Int, cloudSkipped: Boolean) {
        prefs.edit(commit = true) {
            putString(KEY_ONBOARDING_STATE, state)
            putInt(KEY_ONBOARDING_STEP, step.coerceIn(0, 3))
            putString(KEY_ONBOARDING_CLOUD_SKIPPED, if (cloudSkipped) "on" else "off")
        }
    }

    /** 当前设备偏好的一份快照，供打包上传。密码字段不参与同步。 */
    fun exportPrefs(): SyncPrefs = SyncPrefs(
        themeMode = themeMode,
        overviewOrder = overviewOrder,
        overviewHidden = overviewHidden,
        hasOverviewHidden = prefs.contains(KEY_OVERVIEW_HIDDEN),
        navHidden = navHidden,
        hasNavHidden = prefs.contains(KEY_NAV_HIDDEN),
        nameMode = nameMode,
        nickname = nickname,
        hasNickname = prefs.contains(KEY_NICKNAME),
        dynamicColor = str(KEY_DYNAMIC_COLOR),
        themeSeed = themeSeed,
        glassEffect = str(KEY_GLASS_EFFECT),
        scheduleViewMode = str(KEY_SCHEDULE_VIEW_MODE),
        classReminderOn = str(KEY_CLASS_REMINDER_ON),
        powerLowAlertOn = str(KEY_POWER_LOW_ALERT_ON),
        checkinReminderOn = str(KEY_CHECKIN_REMINDER_ON),
        keepAliveOn = str(KEY_KEEP_ALIVE_ON),
        autoEduRefreshOn = str(KEY_AUTO_EDU_ON),
        autoEduRefreshMinutes = if (prefs.contains(KEY_AUTO_EDU_MIN)) autoEduRefreshMinutes else 0,
        autoCardRefreshOn = str(KEY_AUTO_CARD_ON),
        autoCardRefreshMinutes = if (prefs.contains(KEY_AUTO_CARD_MIN)) autoCardRefreshMinutes else 0,
    )

    /**
     * 写回一份偏好。
     *
     * 空串表示「这份包没带这一项」，跳过而不是覆盖成空：否则旧版客户端上传的包
     * （没有某个新字段）会把新客户端上的设置清空。
     * `overviewHidden` / `nickname` 通过 `hasOverviewHidden` / `hasNickname` 区分「显式清空」与「旧包缺字段」。
     * 写完后同步 [prefAt]。
     */
    fun importPrefs(incoming: SyncPrefs) {
        if (incoming.isEmpty) return
        fun validToggle(value: String): String? = when (value.trim().lowercase()) {
            "on" -> "on"
            "off" -> "off"
            else -> null
        }
        val validScheduleMode = when (incoming.scheduleViewMode.trim().lowercase()) {
            "week" -> "week"
            "day" -> "day"
            else -> null
        }
        prefs.edit(commit = true) {
            if (incoming.themeMode.isNotBlank()) putString(KEY_THEME_MODE, incoming.themeMode)
            if (incoming.overviewOrder.isNotBlank()) putString(KEY_OVERVIEW_ORDER, incoming.overviewOrder)
            if (incoming.hasOverviewHidden || incoming.overviewHidden.isNotBlank()) {
                putString(KEY_OVERVIEW_HIDDEN, incoming.overviewHidden)
            }
            if (incoming.hasNavHidden || incoming.navHidden.isNotBlank()) {
                putString(KEY_NAV_HIDDEN, incoming.navHidden)
            }
            if (incoming.nameMode.isNotBlank()) putString(KEY_NAME_MODE, incoming.nameMode)
            if (incoming.hasNickname || incoming.nickname.isNotBlank()) {
                putString(KEY_NICKNAME, incoming.nickname)
            }
            validToggle(incoming.dynamicColor)?.let { putString(KEY_DYNAMIC_COLOR, it) }
            if (incoming.themeSeed != 0L) putLong(KEY_THEME_SEED, incoming.themeSeed)
            validToggle(incoming.glassEffect)?.let { putString(KEY_GLASS_EFFECT, it) }
            validScheduleMode?.let { putString(KEY_SCHEDULE_VIEW_MODE, it) }
            validToggle(incoming.classReminderOn)?.let { putString(KEY_CLASS_REMINDER_ON, it) }
            validToggle(incoming.powerLowAlertOn)?.let { putString(KEY_POWER_LOW_ALERT_ON, it) }
            validToggle(incoming.checkinReminderOn)?.let { putString(KEY_CHECKIN_REMINDER_ON, it) }
            validToggle(incoming.keepAliveOn)?.let { putString(KEY_KEEP_ALIVE_ON, it) }
            validToggle(incoming.autoEduRefreshOn)?.let { putString(KEY_AUTO_EDU_ON, it) }
            if (incoming.autoEduRefreshMinutes in 15..1440) {
                putInt(KEY_AUTO_EDU_MIN, incoming.autoEduRefreshMinutes)
            }
            validToggle(incoming.autoCardRefreshOn)?.let { putString(KEY_AUTO_CARD_ON, it) }
            if (incoming.autoCardRefreshMinutes in 15..1440) {
                putInt(KEY_AUTO_CARD_MIN, incoming.autoCardRefreshMinutes)
            }
            putLong(KEY_PREF_AT, System.currentTimeMillis())
        }
    }

    /** 退出教务时重置定时任务和教务自动重登，不改统一身份的重登设置与熔断状态。 */
    fun resetForEduLogout() {
        prefs.edit {
            resetScheduledWorkPreferences()
            // 删除该键会恢复默认开启；退出教务要明确关闭自动重登。
            putString(KEY_EDU_AUTO_LOGIN_ON, "off")
        }
    }

    /** 完全退出时重置两套账号的自动重登状态及定时任务，保留设备偏好。 */
    fun resetForFullLogout() {
        prefs.edit {
            resetScheduledWorkPreferences()
            remove(KEY_EDU_AUTO_LOGIN_ON)
            remove(KEY_SSO_AUTO_LOGIN_ON)
            remove(KEY_SSO_AUTO_BLOCKED)
            remove(KEY_SSO_AUTO_FAIL_AT)
            remove(KEY_SSO_AUTO_OK_AT)
            remove(KEY_SSO_AUTO_DAY)
            remove(KEY_SSO_AUTO_COUNT)
        }
    }

    private fun SharedPreferences.Editor.resetScheduledWorkPreferences() {
        remove(KEY_AUTO_EDU_ON)
        remove(KEY_AUTO_EDU_MIN)
        remove(KEY_AUTO_EDU_AT)
        remove(KEY_AUTO_CARD_ON)
        remove(KEY_AUTO_CARD_MIN)
        remove(KEY_AUTO_CARD_AT)
        remove(KEY_CLASS_REMINDER_LAST_KEY)
        remove(KEY_POWER_LOW_ALERT_AT)
        remove(KEY_KEEP_ALIVE_LAST_AT)
        remove(KEY_KEEP_ALIVE_NEXT_AT)
        remove(KEY_KEEP_ALIVE_LAST_SUMMARY)
        remove(KEY_CLASS_REMINDER_ON)
        remove(KEY_POWER_LOW_ALERT_ON)
        remove(KEY_KEEP_ALIVE_ON)
        remove(KEY_CHECKIN_REMINDER_ON)
        remove(KEY_CHECKIN_REMINDER_NEXT_AT)
    }

    /** 清掉完整 WebDAV 配置与该账号的同步状态。 */
    fun clearDav() {
        prefs.edit {
            remove(KEY_DAV_SERVER)
            remove(KEY_DAV_DIR)
            remove(KEY_DAV_USER)
            remove(KEY_DAV_PASS)
            putString(KEY_DAV_AUTO_UP, "off")
            remove(KEY_DAV_LAST)
            // 基线一起清：换了账号后旧账号的哈希毫无意义，留着会让第一次同步误判成「云端没变」
            remove(KEY_DAV_EXAMS_HASH)
            remove(KEY_DAV_PREFS_HASH)
            remove(KEY_DAV_TIMETABLE_HASH)
            // 已执行过的覆盖指令编号也要清：新账号下那些编号不再对应任何云端文件
            remove(KEY_DAV_EXAMS_COVER)
            remove(KEY_DAV_PREFS_COVER)
            remove(KEY_DAV_TIMETABLE_COVER)
        }
    }

    private companion object {
        val prefSyncLock = Any()
        const val KEY_PREF_RECORDS = "webdavPrefRecordsV2"
        val SyncablePrefs = setOf(
            KEY_THEME_MODE, KEY_OVERVIEW_ORDER, KEY_OVERVIEW_HIDDEN, KEY_NAV_HIDDEN, KEY_NAME_MODE, KEY_NICKNAME,
            KEY_DYNAMIC_COLOR, KEY_THEME_SEED, KEY_GLASS_EFFECT, KEY_SCHEDULE_VIEW_MODE,
            KEY_CLASS_REMINDER_ON, KEY_POWER_LOW_ALERT_ON, KEY_CHECKIN_REMINDER_ON, KEY_KEEP_ALIVE_ON,
            KEY_AUTO_EDU_ON, KEY_AUTO_EDU_MIN, KEY_AUTO_CARD_ON, KEY_AUTO_CARD_MIN,
        )
        /** 与旧版共用同一个文件，老用户的偏好不需要迁移就能读到。 */
        const val FILE = "litkb"
        const val KEY_THEME_MODE = "themeMode"
        /** 界面算好的深浅结果（"dark" / "light"），只给小组件读，见 [resolvedDark]。 */
        const val KEY_RESOLVED_DARK = "resolvedDark"
        const val KEY_THEME_LEGACY = "theme"
        const val KEY_DYNAMIC_COLOR = "dynamicColor"
        const val KEY_THEME_SEED = "themeSeed"
        const val KEY_GLASS_EFFECT = "glassEffect"
        const val KEY_SCHEDULE_VIEW_MODE = "scheduleViewMode"
        const val KEY_OVERVIEW_ORDER = "overviewOrder"
        const val KEY_OVERVIEW_HIDDEN = "overviewHidden"
        const val KEY_NAV_HIDDEN = "navHidden"
        const val KEY_NAME_MODE = "nameMode"
        const val KEY_NICKNAME = "nickname"
        const val KEY_LAUNCHER_ICON = "launcherIcon"
        const val KEY_AUTO_UPDATE_CHECK = "autoUpdateCheck"
        const val KEY_UPDATE_LAST_CHECK_DATE = "updateLastCheckDate"
        const val KEY_UPDATE_NOTIFIED_VERSION = "updateNotifiedVersion"
        const val KEY_DAV_EXAMS_HASH = "davExamsHash"
        const val KEY_DAV_PREFS_HASH = "davPrefsHash"
        const val KEY_DAV_TIMETABLE_HASH = "davTimetableHash"
        const val KEY_DAV_EXAMS_COVER = "davExamsCover"
        const val KEY_DAV_PREFS_COVER = "davPrefsCover"
        const val KEY_DAV_TIMETABLE_COVER = "davTimetableCover"
        const val KEY_AUTO_EDU_ON = "autoEduRefreshOn"
        const val KEY_AUTO_EDU_MIN = "autoEduRefreshMinutes"
        const val KEY_AUTO_EDU_AT = "autoEduRefreshAt"
        const val KEY_EDU_AUTO_LOGIN_ON = "eduAutoLoginOn"
        const val KEY_AUTO_CARD_ON = "autoCardRefreshOn"
        const val KEY_AUTO_CARD_MIN = "autoCardRefreshMinutes"
        const val KEY_AUTO_CARD_AT = "autoCardRefreshAt"
        const val KEY_CLASS_REMINDER_ON = "classReminderOn"
        const val KEY_CLASS_REMINDER_LAST_KEY = "classReminderLastKey"
        const val KEY_POWER_LOW_ALERT_ON = "powerLowAlertOn"
        const val KEY_POWER_LOW_ALERT_AT = "powerLowAlertAt"
        const val KEY_KEEP_ALIVE_ON = "keepAliveOn"
        const val KEY_KEEP_ALIVE_LAST_AT = "keepAliveLastAt"
        const val KEY_KEEP_ALIVE_NEXT_AT = "keepAliveNextAt"
        const val KEY_KEEP_ALIVE_LAST_SUMMARY = "keepAliveLastSummary"
        const val KEY_CHECKIN_REMINDER_ON = "checkinReminderOn"
        const val KEY_CHECKIN_REMINDER_LAST_DATE = "checkinReminderLastDate"
        const val KEY_CHECKIN_REMINDER_NEXT_AT = "checkinReminderNextAt"
        const val KEY_SSO_AUTO_LOGIN_ON = "ssoAutoLoginOn"
        const val KEY_SSO_AUTO_BLOCKED = "ssoAutoBlockedReason"
        const val KEY_SSO_AUTO_FAIL_AT = "ssoAutoLastFailAt"
        const val KEY_SSO_AUTO_OK_AT = "ssoAutoLastOkAt"
        const val KEY_SSO_AUTO_DAY = "ssoAutoLoginDay"
        const val KEY_SSO_AUTO_COUNT = "ssoAutoLoginCount"
        const val KEY_SSO_AUTO_TOTAL = "ssoAutoTotalAttempts"
        const val KEY_SSO_AUTO_SUCCESS = "ssoAutoSuccessCount"
        const val KEY_SSO_AUTO_FAIL = "ssoAutoFailCount"
        const val KEY_DAV_SERVER = "davServer"
        const val KEY_DAV_DIR = "davDirectory"
        const val KEY_DAV_USER = "davUser"
        const val KEY_DAV_PASS = "davPassword"
        const val KEY_DAV_AUTO_UP = "davAutoUpload"
        const val KEY_DAV_LAST = "davLastSyncAt"
        const val KEY_PREF_AT = "prefAt"
        const val KEY_ONBOARDING_STATE = "onboardingState"
        const val KEY_ONBOARDING_STEP = "onboardingStep"
        const val KEY_ONBOARDING_CLOUD_SKIPPED = "onboardingCloudSkipped"
    }
}
