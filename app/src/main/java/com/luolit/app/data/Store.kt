package com.luolit.app.data

import android.content.Context
import androidx.core.content.edit
import com.luolit.app.core.data.FileSnapshotStorage
import com.luolit.app.core.data.campus.PowerForecast
import com.luolit.app.core.data.campus.PowerSample
import com.luolit.app.core.data.campus.XsfwService
import com.luolit.app.core.data.campus.ZhydService
import com.luolit.app.core.data.jw.AuthLog
import com.luolit.app.core.data.net.ApiException
import com.luolit.app.core.data.pref.PreferenceStore
import com.luolit.app.core.data.session.SessionStore
import com.luolit.app.core.data.sync.SyncBath
import com.luolit.app.core.data.sync.SyncCard
import com.luolit.app.core.data.sync.SyncCheckin
import com.luolit.app.core.data.sync.SyncMerge
import com.luolit.app.core.data.sync.ExamRecords
import com.luolit.app.core.data.sync.RecordSync
import com.luolit.app.core.data.sync.SyncRecords
import com.luolit.app.core.data.sync.TimetableRecords
import com.luolit.app.core.data.sync.SyncPower
import com.luolit.app.core.data.sync.TimetableSync
import com.luolit.app.core.model.CardTrade
import com.luolit.app.core.model.Exam
import com.luolit.app.core.model.Snapshot
import com.luolit.app.core.model.TimetableData
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.time.LocalDate
import java.util.UUID
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray

/**
 * 从服务器取回来的**缓存数据**：课表快照、校园卡余额、电费、浴室、查寝记录。
 *
 * 偏好在 [PreferenceStore]，登录凭据在 [SessionStore]。三者共用同一个 SharedPreferences
 * 文件，所以老用户升级后不需要迁移就能读到原来的值。
 *
 * 快照文件可能有几十 KB，用文件而不是 SharedPreferences，避免在主线程解析大字符串；
 * 具体读写与统计重算由 `:core:data` 的 [FileSnapshotStorage] 负责。
 */
class Store(private val context: Context) {

    private val prefs = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    /** 用户偏好：主题、字号、页面排布、提醒开关、WebDAV。 */
    val preference = PreferenceStore(context)

    /** 登录凭据：教务/校园卡/查寝/电费的 cookie 与账号信息，cookie 经 Keystore 加密。 */
    val session = SessionStore(context)

    /**
     * 手动添加的考试单独一个文件。
     *
     * 不放进快照：快照每次刷新都被整份覆盖，手动记录混进去必然被冲掉。
     * 也不放 SharedPreferences：那是一份 XML，几十条记录就够把整个偏好文件撑大，
     * 而偏好会在构造 ViewModel 时同步读一次。
     */
    private val examFile = File(context.filesDir, "manual-exams.json")
    private val examRecordFile = File(context.filesDir, "manual-exams-v2.json")
    private val powerHistoryFile = File(context.filesDir, "power-history.json")
    private val powerHistoryCodec = ListSerializer(PowerSample.serializer())
    private val powerDailyFile = File(context.filesDir, "power-daily.json")
    private val powerDailyCodec = ListSerializer(ZhydService.DailyUsage.serializer())
    private val powerDevicesCodec = ListSerializer(ZhydService.PowerDevice.serializer())
    private val cardTradesFile = File(context.filesDir, "card-trades.json")
    private val cardTradesCodec = ListSerializer(CardTrade.serializer())
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val snapshotStorage = FileSnapshotStorage(File(context.filesDir, "snapshot.json"), json)

    /** 给需要 Context 的协作者用（例如 OCR 读 assets）；只取 applicationContext。 */
    val appContext: Context get() = context.applicationContext

    /** 不跟系统备份到另一台设备，确保一个网盘写入文件只有一个拥有者。 */
    fun davWriterId(): String = synchronized(davWriterLock) {
        val file = File(context.noBackupFilesDir, "webdav-writer-id")
        val saved = if (file.isFile) file.readText().trim() else ""
        if (saved.matches(Regex("[0-9a-f]{32}"))) return@synchronized saved
        val id = UUID.randomUUID().toString().replace("-", "")
        file.writeText(id)
        id
    }

    private fun str(key: String, def: String = ""): String = prefs.all[key] as? String ?: def

    private fun num(key: String, def: Long): Long = (prefs.all[key] as? Number)?.toLong() ?: def

    private fun bool(key: String, def: Boolean = false): Boolean = (prefs.all[key] as? Boolean) ?: def

    /* ---- 快照 --------------------------------------------------------- */

    var dataAt: Long
        get() = num(KEY_AT, 0L)
        set(value) = prefs.edit { putLong(KEY_AT, value) }

    private val snapshotSchema: Int get() = num(KEY_SCHEMA, 1L).toInt()

    fun readSnapshot(): Snapshot? = synchronized(snapshotLock) {
        if (snapshotSchema < SCHEMA) null else snapshotStorage.read()
    }

    /**
     * 直接写入一份来自网盘的课表（不经过教务刷新）。
     *
     * 只替换课表相关字段，保留本机已有的成绩：成绩不在同步包里，
     * 拿云端那份整体覆盖会把本机成绩清空。
     */
    fun writeSyncedTimetable(sync: TimetableSync): Boolean = commitSnapshot { current ->
        mergeTimetable(current, sync)
    }.second

    fun readTimetableRecords(): SyncRecords = synchronized(snapshotLock) {
        TimetableRecords.snapshotRecords(readSnapshot(), dataAt)
    }

    fun mergeTimetableRecords(incoming: SyncRecords): Boolean = synchronized(snapshotLock) {
        val current = readSnapshot()
        val merged = RecordSync.merge(TimetableRecords.snapshotRecords(current, dataAt), incoming)
        val timetable = TimetableRecords.timetable(merged) ?: return@synchronized false
        val next = mergeTimetable(current, timetable).copy(timetableRecordFile = RecordSync.encode(merged))
        if (next != current) commitSnapshot(merged) { next }.second else false
    }

    private fun mergeTimetable(current: Snapshot?, sync: TimetableSync): Snapshot {
        val localId = current?.user?.id.orEmpty()
        val remoteId = sync.user.id
        if (localId.isNotBlank() && remoteId.isNotBlank() && !localId.equals(remoteId, ignoreCase = true)) {
            throw ApiException(false, "云端课表属于另一个教务账号，已保留本机数据")
        }
        val data = (current?.data ?: TimetableData()).copy(
            term = sync.term,
            currentWeek = sync.currentWeek,
            today = sync.today,
            span = sync.span,
            weeks = sync.weeks,
        )
        return Snapshot(
            data = data,
            user = if (remoteId.isNotBlank() || current == null) sync.user else current.user,
        )
    }

    /**
     * 写入快照，返回内容是否真的变了。
     *
     * `dataAt` 表示「最近一次成功读到」，即使内容没变也会更新（下拉刷新时间要准）；
     * 但 WebDAV 自动上传只该在内容变了时触发一次，否则每次刷新都白传一份。
     */
    fun writeSnapshot(snapshot: Snapshot): Boolean = commitSnapshot { snapshot }.second

    fun updateSnapshot(transform: (Snapshot?) -> Snapshot): Snapshot = commitSnapshot(transform = transform).first

    private fun commitSnapshot(
        incomingRecords: SyncRecords? = null,
        transform: (Snapshot?) -> Snapshot,
    ): Pair<Snapshot, Boolean> = synchronized(snapshotLock) {
        val current = readSnapshot()
        val next = transform(current)
        val now = System.currentTimeMillis()
        val sameOwner = current?.user?.id.orEmpty().isBlank() || next.user.id.isBlank() ||
            current?.user?.id.equals(next.user.id, ignoreCase = true)
        val before = if (sameOwner) TimetableRecords.snapshotRecords(current, dataAt) else emptyMap()
        val records = incomingRecords ?: TimetableRecords.refresh(before, TimetableRecords.of(next), now)
        val snapshot = next.copy(timetableRecordFile = if (records.isEmpty()) "" else RecordSync.encode(records))
        if (!snapshotStorage.write(snapshot)) throw IOException("无法保存教务数据")
        prefs.edit {
            putInt(KEY_SCHEMA, SCHEMA)
            putLong(KEY_AT, now)
        }
        session.userName = snapshot.user.name
        session.userId = snapshot.user.id
        com.luolit.app.widget.ScheduleWidgets.refresh(context)
        snapshot to (current?.data != snapshot.data || current?.user != snapshot.user)
    }

    fun clearData() = synchronized(snapshotLock) {
        prefs.edit {
            remove(KEY_AT)
            remove(KEY_SCHEMA)
        }
        snapshotStorage.clear()
        com.luolit.app.widget.ScheduleWidgets.refresh(context)
    }

    /* ---- 手动考试 ----------------------------------------------------- */

    /**
     * 手动添加的考试。文件坏了就当没有，不影响开屏。
     *
     * **逐条解析**：以前整份 list 一次 decode，任何一条脏数据都会让
     * `getOrDefault(emptyList())` 把整个文件判成空 —— 用户看到的是「手动考试全没了」，
     * 而文件其实还在。现在坏哪条跳哪条，并在诊断日志里留痕。
     */
    fun readManualExams(): List<Exam> = runCatching { ExamRecords.exams(readExamRecords()) }
        .onFailure { AuthLog.record("Store", "手动考试读取失败：${it.message}") }.getOrDefault(emptyList())

    fun readExamRecords(): SyncRecords = synchronized(examLock) {
        if (examRecordFile.exists()) {
            return RecordSync.decode(examRecordFile.readText()) ?: throw IOException("本机考试同步记录无法读取")
        }
        if (!examFile.exists()) return emptyMap()
        val raw = examFile.readText()
        val array = runCatching { json.parseToJsonElement(raw) as? JsonArray }.getOrNull()
        if (array == null) {
            throw IOException("本机考试文件无法读取")
        }
        val out = ArrayList<Exam>(array.size)
        array.forEach { element ->
            val exam = runCatching { json.decodeFromJsonElement(Exam.serializer(), element) }.getOrNull()
            if (exam == null) {
                AuthLog.record("Store", "手动考试有一条读不出来，已跳过")
            } else {
                out += exam.copy(manual = true, id = exam.id.ifBlank { "m${exam.hashCode().toUInt()}" })
            }
        }
        /*
         * 读时按内容去重：老版本没有这道去重，盘上可能已经存了两条一模一样的考试
         * （同课程、同日期、同时间，只差 id）。只靠「保存时去重」修不好存量数据，
         * 用户会一直看到那两条。
         *
         * 这里只去重**内容完全相同**的，不动 id 不同且内容不同的记录。
         */
        val seen = HashSet<String>()
        val deduped = out.filter { seen.add(SyncMerge.contentKey(it)) }
        if (deduped.size != out.size) {
            AuthLog.record("Store", "手动考试有 ${out.size - deduped.size} 条完全重复，读取时已合并")
        }
        RecordSync.seed(ExamRecords.values(deduped), examFile.lastModified())
    }

    /** 写入成功才返回 true；失败会让调用方保留旧列表，而不是假装已经存下。 */
    fun writeManualExams(list: List<Exam>): Boolean = editManualExams { list } != null

    fun editManualExams(transform: (List<Exam>) -> List<Exam>): List<Exam>? = synchronized(examLock) {
        runCatching {
            val before = try {
                readExamRecords()
            } catch (error: IOException) {
                if (examRecordFile.exists()) throw error
                // 旧文件仍留在原处。用户可从空列表重新添加考试。
                emptyMap()
            }
            val next = ExamRecords.update(before, transform(ExamRecords.exams(before)), System.currentTimeMillis())
            if (next != before || !examRecordFile.exists()) saveExamRecords(next)
            ExamRecords.exams(next)
        }.onFailure { AuthLog.record("Store", "writeManualExams failed: ${it.message}") }.getOrNull()
    }

    fun mergeExamRecords(incoming: SyncRecords): Boolean = synchronized(examLock) {
        val before = readExamRecords()
        val after = RecordSync.merge(before, incoming)
        if (after == before) return@synchronized false
        val exams = ExamRecords.exams(after)
        saveExamRecords(after)
        exams != ExamRecords.exams(before)
    }

    private fun saveExamRecords(records: SyncRecords) {
        val pending = File.createTempFile("manual-exams-", ".tmp", examRecordFile.parentFile)
        try {
            pending.writeText(RecordSync.encode(records))
            Files.move(pending.toPath(), examRecordFile.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
        } finally {
            pending.delete()
        }
    }

    /* ---- 校园卡余额 --------------------------------------------------- */

    /** 校园卡余额的导出（不含 cookie）。 */
    fun exportCard(): SyncCard = SyncCard(
        balance = cardBalance,
        name = cardName,
        cardNo = cardNo,
        department = cardDept,
        validUntil = cardValid,
        at = cardAt,
    )

    /** 导入余额：只写显示信息，**不碰 cardCookie**——凭据不跨设备。 */
    fun importCard(card: SyncCard) {
        cardBalance = card.balance
        cardName = card.name
        cardNo = card.cardNo
        cardDept = card.department
        cardValid = card.validUntil
        cardAt = card.at
    }

    var cardBalance: String
        get() = str(KEY_CARD_BALANCE)
        set(value) = prefs.edit { putString(KEY_CARD_BALANCE, value) }

    var cardName: String
        get() = str(KEY_CARD_NAME)
        set(value) = prefs.edit { putString(KEY_CARD_NAME, value) }

    var cardNo: String
        get() = str(KEY_CARD_NO)
        set(value) = prefs.edit { putString(KEY_CARD_NO, value) }

    var cardDept: String
        get() = str(KEY_CARD_DEPT)
        set(value) = prefs.edit { putString(KEY_CARD_DEPT, value) }

    var cardValid: String
        get() = str(KEY_CARD_VALID)
        set(value) = prefs.edit { putString(KEY_CARD_VALID, value) }

    var cardWaterOpenId: String
        get() = str(KEY_CARD_WATER_OPENID)
        set(value) = prefs.edit { putString(KEY_CARD_WATER_OPENID, value) }

    var cardAt: Long
        get() = num(KEY_CARD_AT, 0L)
        set(value) = prefs.edit { putLong(KEY_CARD_AT, value) }

    var cardTradesAt: Long
        get() = num(KEY_CARD_TRADES_AT, 0L)
        set(value) = prefs.edit { putLong(KEY_CARD_TRADES_AT, value) }

    var cardTradesDays: Int
        get() = num(KEY_CARD_TRADES_DAYS, 0L).toInt()
        set(value) = prefs.edit { putLong(KEY_CARD_TRADES_DAYS, value.toLong()) }

    /** 本机校园卡消费流水缓存（不进入 WebDAV 同步包）。 */
    fun readCardTrades(): List<CardTrade> {
        if (!cardTradesFile.exists()) return emptyList()
        return runCatching { json.decodeFromString(cardTradesCodec, cardTradesFile.readText()) }
            .getOrDefault(emptyList())
    }

    fun writeCardTrades(list: List<CardTrade>, days: Int, at: Long = System.currentTimeMillis()) {
        runCatching { cardTradesFile.writeText(json.encodeToString(cardTradesCodec, list)) }
        cardTradesAt = at
        cardTradesDays = days
    }

    fun clearCardTrades() {
        runCatching { cardTradesFile.delete() }
        prefs.edit {
            remove(KEY_CARD_TRADES_AT)
            remove(KEY_CARD_TRADES_DAYS)
        }
    }

    /* ---- 澡堂预约（ecard.lit.edu.cn/bathroom） ------------------------- */

    var bathDefaultCode: String
        get() = str(KEY_BATH_DEFAULT_CODE)
        set(value) = prefs.edit { putString(KEY_BATH_DEFAULT_CODE, value) }

    var bathLastCode: String
        get() = str(KEY_BATH_LAST_CODE)
        set(value) = prefs.edit { putString(KEY_BATH_LAST_CODE, value) }

    var bathActiveCode: String
        get() = str(KEY_BATH_ACTIVE_CODE)
        set(value) = prefs.edit { putString(KEY_BATH_ACTIVE_CODE, value) }

    var bathActiveRoom: String
        get() = str(KEY_BATH_ACTIVE_ROOM)
        set(value) = prefs.edit { putString(KEY_BATH_ACTIVE_ROOM, value) }

    var bathActiveRoomCode: String
        get() = str(KEY_BATH_ACTIVE_ROOM_CODE)
        set(value) = prefs.edit { putString(KEY_BATH_ACTIVE_ROOM_CODE, value) }

    var bathActiveSlot: String
        get() = str(KEY_BATH_ACTIVE_SLOT)
        set(value) = prefs.edit { putString(KEY_BATH_ACTIVE_SLOT, value) }

    var bathActiveDate: String
        get() = str(KEY_BATH_ACTIVE_DATE)
        set(value) = prefs.edit { putString(KEY_BATH_ACTIVE_DATE, value) }

    var bathActiveOrderNo: String
        get() = str(KEY_BATH_ACTIVE_ORDER_NO)
        set(value) = prefs.edit { putString(KEY_BATH_ACTIVE_ORDER_NO, value) }

    /** 服务端已销毁该预约（如刷完淋浴），但本地仍主动保留供继续使用（如吹风机），直到用户手动取消。 */
    var bathLocalRetained: Boolean
        get() = bool(KEY_BATH_LOCAL_RETAINED, false)
        set(value) = prefs.edit { putBoolean(KEY_BATH_LOCAL_RETAINED, value) }

    /** 退订失败/接口异常时由用户本地隐藏的订单标识，避免后续刷新把它重新拉回。 */
    var bathDismissedOrderNo: String
        get() = str(KEY_BATH_DISMISSED_ORDER_NO)
        set(value) = prefs.edit { putString(KEY_BATH_DISMISSED_ORDER_NO, value) }

    /** 最近一次已弹出常驻通知的预约标识；用户手动划掉同一条码的通知后，普通刷新不再重复弹回。 */
    var bathNotifiedKey: String
        get() = str(KEY_BATH_NOTIFIED_KEY)
        set(value) = prefs.edit { putString(KEY_BATH_NOTIFIED_KEY, value) }

    var bathLastAt: Long
        get() = num(KEY_BATH_LAST_AT, 0L)
        set(value) = prefs.edit { putLong(KEY_BATH_LAST_AT, value) }

    /** 导出澡堂偏好与当前预约缓存（不含 cookie / waterOpenId）。 */
    fun exportBath(): SyncBath? = SyncBath(
        defaultCode = bathDefaultCode,
        lastCode = bathLastCode,
        activeCode = bathActiveCode,
        activeRoom = bathActiveRoom,
        activeRoomCode = bathActiveRoomCode,
        activeSlot = bathActiveSlot,
        activeDate = bathActiveDate,
        activeOrderNo = bathActiveOrderNo,
        lastAt = bathLastAt,
    ).takeUnless { it.isEmpty }

    /** 导入澡堂缓存：只写展示与默认浴室偏好，不碰会话凭据。 */
    fun importBath(bath: SyncBath) {
        if (bath.isEmpty) return
        prefs.edit {
            putString(KEY_BATH_DEFAULT_CODE, bath.defaultCode)
            putString(KEY_BATH_LAST_CODE, bath.lastCode)
            putString(KEY_BATH_ACTIVE_CODE, bath.activeCode)
            putString(KEY_BATH_ACTIVE_ROOM, bath.activeRoom)
            putString(KEY_BATH_ACTIVE_ROOM_CODE, bath.activeRoomCode)
            putString(KEY_BATH_ACTIVE_SLOT, bath.activeSlot)
            putString(KEY_BATH_ACTIVE_DATE, bath.activeDate)
            putString(KEY_BATH_ACTIVE_ORDER_NO, bath.activeOrderNo)
            putBoolean(KEY_BATH_LOCAL_RETAINED, false)
            putString(KEY_BATH_DISMISSED_ORDER_NO, "")
            putString(KEY_BATH_NOTIFIED_KEY, "")
            putLong(KEY_BATH_LAST_AT, bath.lastAt)
        }
    }

    fun clearBath() {
        prefs.edit {
            remove(KEY_BATH_DEFAULT_CODE)
            remove(KEY_BATH_LAST_CODE)
            remove(KEY_BATH_ACTIVE_CODE)
            remove(KEY_BATH_ACTIVE_ROOM)
            remove(KEY_BATH_ACTIVE_ROOM_CODE)
            remove(KEY_BATH_ACTIVE_SLOT)
            remove(KEY_BATH_ACTIVE_DATE)
            remove(KEY_BATH_ACTIVE_ORDER_NO)
            remove(KEY_BATH_LOCAL_RETAINED)
            remove(KEY_BATH_DISMISSED_ORDER_NO)
            remove(KEY_BATH_NOTIFIED_KEY)
            remove(KEY_BATH_LAST_AT)
        }
    }

    /* ---- 寝室电费（智慧用电） ------------------------------------------ */

    var powerBuilding: String
        get() = str(KEY_POWER_BUILDING)
        set(value) = prefs.edit { putString(KEY_POWER_BUILDING, value) }

    var powerRoom: String
        get() = str(KEY_POWER_ROOM)
        set(value) = prefs.edit { putString(KEY_POWER_ROOM, value) }

    var powerKwh: String
        get() = str(KEY_POWER_KWH)
        set(value) = prefs.edit { putString(KEY_POWER_KWH, value) }

    var powerMoney: String
        get() = str(KEY_POWER_MONEY)
        set(value) = prefs.edit { putString(KEY_POWER_MONEY, value) }

    var powerSubsidy: String
        get() = str(KEY_POWER_SUBSIDY)
        set(value) = prefs.edit { putString(KEY_POWER_SUBSIDY, value) }

    var powerSubsidyMoney: String
        get() = str(KEY_POWER_SUBSIDY_MONEY)
        set(value) = prefs.edit { putString(KEY_POWER_SUBSIDY_MONEY, value) }

    var powerAt: Long
        get() = num(KEY_POWER_AT, 0L)
        set(value) = prefs.edit { putLong(KEY_POWER_AT, value) }

    var powerDailyAt: Long
        get() = num(KEY_POWER_DAILY_AT, 0L)
        set(value) = prefs.edit { putLong(KEY_POWER_DAILY_AT, value) }

    var powerDailyRoom: String
        get() = str(KEY_POWER_DAILY_ROOM)
        set(value) = prefs.edit { putString(KEY_POWER_DAILY_ROOM, value) }

    private var powerDailySchema: Int
        get() = num(KEY_POWER_DAILY_SCHEMA, 1L).toInt()
        set(value) = prefs.edit { putInt(KEY_POWER_DAILY_SCHEMA, value) }

    /** 导出寝室电费展示、每日耗电明细、历史采样与房间列表（不含 cookie）。 */
    fun exportPower(): SyncPower? = SyncPower(
        building = powerBuilding,
        room = powerRoom,
        kwh = powerKwh,
        money = powerMoney,
        subsidy = powerSubsidy,
        subsidyMoney = powerSubsidyMoney,
        at = powerAt,
        dailyAt = powerDailyAt,
        dailyRoom = powerDailyRoom,
        daily = readPowerDaily(),
        history = readPowerHistory(),
        devices = readPowerDevices(),
    ).takeUnless { it.isEmpty }

    /** 导入寝室电费缓存：只写展示数字、明细与历史采样，不碰 zhydCookie。 */
    fun importPower(power: SyncPower) {
        if (power.isEmpty) return
        prefs.edit {
            putString(KEY_POWER_BUILDING, power.building)
            putString(KEY_POWER_ROOM, power.room)
            putString(KEY_POWER_KWH, power.kwh)
            putString(KEY_POWER_MONEY, power.money)
            putString(KEY_POWER_SUBSIDY, power.subsidy)
            putString(KEY_POWER_SUBSIDY_MONEY, power.subsidyMoney)
            putLong(KEY_POWER_AT, power.at)
            putLong(KEY_POWER_DAILY_AT, power.dailyAt)
            putString(KEY_POWER_DAILY_ROOM, power.dailyRoom)
        }
        writePowerDevices(power.devices)
        if (power.daily.isNotEmpty()) {
            writePowerDaily(power.daily, room = power.dailyRoom.ifBlank { power.room }, at = power.dailyAt)
        }
        if (power.history.isNotEmpty()) {
            runCatching { powerHistoryFile.writeText(json.encodeToString(powerHistoryCodec, power.history)) }
        }
    }

    /** 清掉电费缓存数字与会话：解绑统一身份 / 完全退出时用。 */
    fun clearPower() {
        runCatching { powerHistoryFile.delete() }
        runCatching { powerDailyFile.delete() }
        session.clearZhyd()
        prefs.edit {
            remove(KEY_POWER_BUILDING)
            remove(KEY_POWER_ROOM)
            remove(KEY_POWER_DEVICES)
            remove(KEY_POWER_KWH)
            remove(KEY_POWER_MONEY)
            remove(KEY_POWER_SUBSIDY)
            remove(KEY_POWER_SUBSIDY_MONEY)
            remove(KEY_POWER_AT)
            remove(KEY_POWER_DAILY_AT)
            remove(KEY_POWER_DAILY_ROOM)
            remove(KEY_POWER_DAILY_SCHEMA)
            remove(KEY_POWER_LOW_ALERT_AT)
        }
    }

    fun readPowerDevices(): List<ZhydService.PowerDevice> =
        runCatching { json.decodeFromString(powerDevicesCodec, str(KEY_POWER_DEVICES, "[]")) }
            .getOrDefault(emptyList())

    fun writePowerDevices(list: List<ZhydService.PowerDevice>) = prefs.edit {
        putString(KEY_POWER_DEVICES, json.encodeToString(powerDevicesCodec, list))
    }

    fun readPowerDaily(): List<ZhydService.DailyUsage> {
        if (!powerDailyFile.exists()) return emptyList()
        val list = runCatching { json.decodeFromString(powerDailyCodec, powerDailyFile.readText()) }
            .getOrDefault(emptyList())
        if (powerDailySchema < POWER_DAILY_SCHEMA) {
            if (list.isNotEmpty()) {
                val migrated = list.map { item ->
                    val shifted = runCatching { LocalDate.parse(item.date).minusDays(1).toString() }
                        .getOrDefault(item.date)
                    item.copy(date = shifted)
                }
                runCatching { powerDailyFile.writeText(json.encodeToString(powerDailyCodec, migrated)) }
                powerDailySchema = POWER_DAILY_SCHEMA
                return migrated
            }
            powerDailySchema = POWER_DAILY_SCHEMA
        }
        return list
    }

    fun writePowerDaily(
        list: List<ZhydService.DailyUsage>,
        room: String = "",
        at: Long = System.currentTimeMillis(),
    ) {
        runCatching { powerDailyFile.writeText(json.encodeToString(powerDailyCodec, list)) }
        powerDailySchema = POWER_DAILY_SCHEMA
        if (list.isNotEmpty()) {
            powerDailyAt = at
            if (room.isNotBlank()) powerDailyRoom = room
        }
    }

    fun readPowerHistory(): List<PowerSample> {
        if (!powerHistoryFile.exists()) return emptyList()
        return runCatching { json.decodeFromString(powerHistoryCodec, powerHistoryFile.readText()) }
            .getOrDefault(emptyList())
    }

    fun recordPowerSample(info: ZhydService.PowerInfo, at: Long): List<PowerSample> {
        val kwh = info.kwh.trim().toDoubleOrNull() ?: return readPowerHistory()
        val money = info.money.trim().toDoubleOrNull()
        val updated = PowerForecast.appendSample(
            readPowerHistory(),
            PowerSample(at = at, kwh = kwh, money = money, room = info.room),
        )
        runCatching { powerHistoryFile.writeText(json.encodeToString(powerHistoryCodec, updated)) }
        return updated
    }

    /* ---- 查寝记录 ----------------------------------------------------- */

    var checkinLastDate: String
        get() = str(KEY_CHECKIN_LAST_DATE)
        set(value) = prefs.edit { putString(KEY_CHECKIN_LAST_DATE, value) }

    var checkinLastStatus: String
        get() = str(KEY_CHECKIN_LAST_STATUS)
        set(value) = prefs.edit { putString(KEY_CHECKIN_LAST_STATUS, value) }

    var checkinLastAt: Long
        get() = num(KEY_CHECKIN_LAST_AT, 0L)
        set(value) = prefs.edit { putLong(KEY_CHECKIN_LAST_AT, value) }

    var checkinHasSnapshot: Boolean
        get() = bool(KEY_CHECKIN_HAS_SNAPSHOT, false)
        set(value) = prefs.edit { putBoolean(KEY_CHECKIN_HAS_SNAPSHOT, value) }

    var checkinLastCqfs: String
        get() = str(KEY_CHECKIN_LAST_CQFS)
        set(value) = prefs.edit { putString(KEY_CHECKIN_LAST_CQFS, value) }

    var checkinLastQdsj: String
        get() = str(KEY_CHECKIN_LAST_QDSJ)
        set(value) = prefs.edit { putString(KEY_CHECKIN_LAST_QDSJ, value) }

    var checkinLastInDate: Boolean
        get() = bool(KEY_CHECKIN_LAST_IN_DATE, false)
        set(value) = prefs.edit { putBoolean(KEY_CHECKIN_LAST_IN_DATE, value) }

    var checkinLastInTime: Boolean
        get() = bool(KEY_CHECKIN_LAST_IN_TIME, false)
        set(value) = prefs.edit { putBoolean(KEY_CHECKIN_LAST_IN_TIME, value) }

    var checkinLastHasQd: Boolean
        get() = bool(KEY_CHECKIN_LAST_HAS_QD, false)
        set(value) = prefs.edit { putBoolean(KEY_CHECKIN_LAST_HAS_QD, value) }

    var checkinLastZcgs: Boolean
        get() = bool(KEY_CHECKIN_LAST_ZCGS, false)
        set(value) = prefs.edit { putBoolean(KEY_CHECKIN_LAST_ZCGS, value) }

    var checkinLastWg: Boolean
        get() = bool(KEY_CHECKIN_LAST_WG, false)
        set(value) = prefs.edit { putBoolean(KEY_CHECKIN_LAST_WG, value) }

    var checkinLastQj: Boolean
        get() = bool(KEY_CHECKIN_LAST_QJ, false)
        set(value) = prefs.edit { putBoolean(KEY_CHECKIN_LAST_QJ, value) }

    var checkinLastCqmd: Boolean
        get() = bool(KEY_CHECKIN_LAST_CQMD, false)
        set(value) = prefs.edit { putBoolean(KEY_CHECKIN_LAST_CQMD, value) }

    /** 原子落盘查寝状态完整快照，避免冷启动或保活回写只剩一行文案而丢失 inDate/inTime/isCqmd。 */
    fun saveCheckinStatus(status: XsfwService.CheckinStatus, at: Long = System.currentTimeMillis()) {
        prefs.edit {
            putString(KEY_CHECKIN_LAST_DATE, status.kqrq)
            putString(KEY_CHECKIN_LAST_STATUS, status.statusBadge())
            putLong(KEY_CHECKIN_LAST_AT, at)
            putBoolean(KEY_CHECKIN_HAS_SNAPSHOT, true)
            putString(KEY_CHECKIN_LAST_CQFS, status.cqfs)
            putString(KEY_CHECKIN_LAST_QDSJ, status.qdsj)
            putBoolean(KEY_CHECKIN_LAST_IN_DATE, status.inDate)
            putBoolean(KEY_CHECKIN_LAST_IN_TIME, status.inTime)
            putBoolean(KEY_CHECKIN_LAST_HAS_QD, status.hasQd)
            putBoolean(KEY_CHECKIN_LAST_ZCGS, status.isZcgs)
            putBoolean(KEY_CHECKIN_LAST_WG, status.isWg)
            putBoolean(KEY_CHECKIN_LAST_QJ, status.isQj)
            putBoolean(KEY_CHECKIN_LAST_CQMD, status.isCqmd)
        }
    }

    /** 导出智能查寝最近记录（不含 xsfwCookie）。 */
    fun exportCheckin(): SyncCheckin? = SyncCheckin(
        lastDate = checkinLastDate,
        lastStatus = checkinLastStatus,
        lastAt = checkinLastAt,
    ).takeUnless { it.isEmpty }

    /** 导入查寝状态缓存：只写展示字段，不碰会话凭据。 */
    fun importCheckin(checkin: SyncCheckin) {
        if (checkin.isEmpty) return
        prefs.edit {
            putString(KEY_CHECKIN_LAST_DATE, checkin.lastDate)
            putString(KEY_CHECKIN_LAST_STATUS, checkin.lastStatus)
            putLong(KEY_CHECKIN_LAST_AT, checkin.lastAt)
            remove(KEY_CHECKIN_HAS_SNAPSHOT)
        }
    }

    fun clearCheckin() {
        session.clearXsfw()
        prefs.edit {
            remove(KEY_CHECKIN_REMINDER_LAST_DATE)
            remove(KEY_CHECKIN_LAST_DATE)
            remove(KEY_CHECKIN_LAST_STATUS)
            remove(KEY_CHECKIN_LAST_AT)
            remove(KEY_CHECKIN_HAS_SNAPSHOT)
            remove(KEY_CHECKIN_LAST_CQFS)
            remove(KEY_CHECKIN_LAST_QDSJ)
            remove(KEY_CHECKIN_LAST_IN_DATE)
            remove(KEY_CHECKIN_LAST_IN_TIME)
            remove(KEY_CHECKIN_LAST_HAS_QD)
            remove(KEY_CHECKIN_LAST_ZCGS)
            remove(KEY_CHECKIN_LAST_WG)
            remove(KEY_CHECKIN_LAST_QJ)
            remove(KEY_CHECKIN_LAST_CQMD)
        }
    }

    /* ---- 清理 --------------------------------------------------------- */

    /** 解绑校园卡：连同缓存下来的余额与流水一起清，界面上不该留一个没人认领的数字。 */
    fun clearCard() {
        clearBath()
        clearCardTrades()
        session.clearCard()
        prefs.edit {
            remove(KEY_CARD_BALANCE)
            remove(KEY_CARD_NAME)
            remove(KEY_CARD_NO)
            remove(KEY_CARD_DEPT)
            remove(KEY_CARD_VALID)
            remove(KEY_CARD_WATER_OPENID)
            remove(KEY_CARD_AT)
            remove(KEY_SSO_AUTO_BLOCKED)
            remove(KEY_SSO_AUTO_FAIL_AT)
        }
        preference.ssoAutoLoginCount = 0
        preference.ssoAutoLastOkAt = 0L
    }

    /**
     * 退出登录：只清账号相关的东西。
     *
     * 主题、字号、页面排布属于设备偏好，退出一次登录不该被打回默认。
     */
    fun clearAll() {
        clearData()
        // 手动考试属于账号数据：换个人登录不该看见上一个人的专业课考试
        synchronized(examLock) {
            examRecordFile.delete()
            examFile.delete()
        }
        // 校园卡、电费、查寝都跟着统一身份认证走，一并清掉
        clearCard()
        clearPower()
        clearCheckin()
        session.clearAll()
        preference.resetForFullLogout()
    }

    /** 完全退出：连 WebDAV 配置一起清掉。 */
    fun clearDav() = preference.clearDav()

    private companion object {
        val snapshotLock = Any()
        val examLock = Any()
        val davWriterLock = Any()
        /** 与偏好、凭据共用同一个文件，老用户升级后不需要迁移。 */
        const val FILE = "litkb"

        /** 快照结构/派生统计口径的版本，改口径就 +1 让旧缓存失效。 */
        const val SCHEMA = 2
        const val POWER_DAILY_SCHEMA = 2
        const val KEY_AT = "dataAt"
        const val KEY_SCHEMA = "snapSchema"
        const val KEY_CARD_BALANCE = "cardBalance"
        const val KEY_CARD_NAME = "cardName"
        const val KEY_CARD_NO = "cardNo"
        const val KEY_CARD_DEPT = "cardDept"
        const val KEY_CARD_VALID = "cardValid"
        const val KEY_CARD_WATER_OPENID = "cardWaterOpenId"
        const val KEY_CARD_AT = "cardAt"
        const val KEY_CARD_TRADES_AT = "cardTradesAt"
        const val KEY_CARD_TRADES_DAYS = "cardTradesDays"
        const val KEY_BATH_DEFAULT_CODE = "bathDefaultCode"
        const val KEY_BATH_LAST_CODE = "bathLastCode"
        const val KEY_BATH_ACTIVE_CODE = "bathActiveCode"
        const val KEY_BATH_ACTIVE_ROOM = "bathActiveRoom"
        const val KEY_BATH_ACTIVE_ROOM_CODE = "bathActiveRoomCode"
        const val KEY_BATH_ACTIVE_SLOT = "bathActiveSlot"
        const val KEY_BATH_ACTIVE_DATE = "bathActiveDate"
        const val KEY_BATH_ACTIVE_ORDER_NO = "bathActiveOrderNo"
        const val KEY_BATH_LOCAL_RETAINED = "bathLocalRetained"
        const val KEY_BATH_DISMISSED_ORDER_NO = "bathDismissedOrderNo"
        const val KEY_BATH_NOTIFIED_KEY = "bathNotifiedKey"
        const val KEY_BATH_LAST_AT = "bathLastAt"
        const val KEY_POWER_BUILDING = "powerBuilding"
        const val KEY_POWER_ROOM = "powerRoom"
        const val KEY_POWER_DEVICES = "powerDevices"
        const val KEY_POWER_KWH = "powerKwh"
        const val KEY_POWER_MONEY = "powerMoney"
        const val KEY_POWER_SUBSIDY = "powerSubsidy"
        const val KEY_POWER_SUBSIDY_MONEY = "powerSubsidyMoney"
        const val KEY_POWER_AT = "powerAt"
        const val KEY_POWER_DAILY_AT = "powerDailyAt"
        const val KEY_POWER_DAILY_ROOM = "powerDailyRoom"
        const val KEY_POWER_DAILY_SCHEMA = "powerDailySchema"
        const val KEY_POWER_LOW_ALERT_AT = "powerLowAlertAt"
        const val KEY_CHECKIN_LAST_DATE = "checkinLastDate"
        const val KEY_CHECKIN_LAST_STATUS = "checkinLastStatus"
        const val KEY_CHECKIN_LAST_AT = "checkinLastAt"
        const val KEY_CHECKIN_HAS_SNAPSHOT = "checkinHasSnapshot"
        const val KEY_CHECKIN_LAST_CQFS = "checkinLastCqfs"
        const val KEY_CHECKIN_LAST_QDSJ = "checkinLastQdsj"
        const val KEY_CHECKIN_LAST_IN_DATE = "checkinLastInDate"
        const val KEY_CHECKIN_LAST_IN_TIME = "checkinLastInTime"
        const val KEY_CHECKIN_LAST_HAS_QD = "checkinLastHasQd"
        const val KEY_CHECKIN_LAST_ZCGS = "checkinLastZcgs"
        const val KEY_CHECKIN_LAST_WG = "checkinLastWg"
        const val KEY_CHECKIN_LAST_QJ = "checkinLastQj"
        const val KEY_CHECKIN_LAST_CQMD = "checkinLastCqmd"
        const val KEY_CHECKIN_REMINDER_LAST_DATE = "checkinReminderLastDate"
        const val KEY_SSO_AUTO_BLOCKED = "ssoAutoBlockedReason"
        const val KEY_SSO_AUTO_FAIL_AT = "ssoAutoLastFailAt"
    }
}
