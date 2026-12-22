package com.luolit.app.shared.edu

import com.luolit.app.core.model.Week
import com.luolit.app.core.model.WeekAnchor
import com.luolit.app.core.model.shouldAutoRefreshOnStart
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.time.Clock
import kotlin.time.Instant
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

/** 在 scope 对应的主线程调用，让会话切换和缓存提交串行。 */
internal class EduTimetableController(
    private val source: TimetableSource,
    private val files: EduAccountFiles,
    private val sessions: EduSessionStorage,
    private val prefs: EduTimetablePreferences,
    private val scope: CoroutineScope,
    private val clock: Clock = Clock.System,
) {
    private var cache: Cache? = null
    private var session: EduSession? = null
    private var isOnline = true
    private var failure: TimetableFailure.Kind? = null
    private var hasStorageFailure = false
    private var accountStorage = AccountStorage.Unchecked
    private val isAccountStorageReady: Boolean get() = accountStorage == AccountStorage.Ready
    private var loginAttempt = 0L
    private var selectedMonday: String? = null
    private var refreshJob: Job? = null
    private val _state = MutableStateFlow(EduTimetableUiState())
    val state = _state.asStateFlow()

    init {
        prepareAccountStorage()
        publish()
    }

    @OptIn(ExperimentalUuidApi::class)
    suspend fun completeLogin(cookieHeader: String): Boolean {
        val attempt = ++loginAttempt
        if (!isAccountStorageReady || cookieHeader.isBlank()) return false
        source.verifySession(cookieHeader)
        currentCoroutineContext().ensureActive()
        if (attempt != loginAttempt) return false
        val next = EduSession.Active(EduSessionId(Uuid.random().toString()), cookieHeader)
        val saved = keepStorageError { sessions.write(next) }
        if (saved) {
            stopRefresh()
            session = next
            failure = null
            hasStorageFailure = false
        }
        publish()
        if (saved) refresh()
        return saved
    }

    fun onForeground() {
        if (!isAccountStorageReady) prepareAccountStorage()
        publish()
        val active = session as? EduSession.Active
        val ownedCache = cache?.takeIf { it.sessionId == active?.id }
        val shouldRefresh = shouldAutoRefreshOnStart(
            loggedIn = active != null,
            hasSnapshot = ownedCache != null,
            autoRefreshOn = prefs.isAutoRefreshEnabled,
            ageSeconds = ownedCache?.let { (clock.now() - it.savedAt).inWholeSeconds },
        )
        if (shouldRefresh) refresh()
    }

    fun onConnectivityChanged(isOnline: Boolean) {
        if (this.isOnline == isOnline) return
        this.isOnline = isOnline
        if (isOnline) {
            if (failure == TimetableFailure.Kind.Offline) failure = null
            onForeground()
        } else {
            publish()
        }
    }

    fun setAutoRefreshEnabled(enabled: Boolean) {
        if (!isAccountStorageReady) return
        prefs.isAutoRefreshEnabled = enabled
        publish()
    }

    fun selectWeek(monday: String) {
        if (cache?.weeks?.none { it.monday == monday } != false) return
        selectedMonday = monday
        publish()
    }

    fun jumpToCurrentWeek() {
        selectedMonday = null
        publish()
    }

    fun refresh() {
        val active = session as? EduSession.Active ?: return
        if (refreshJob != null || !isOnline) return
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                val data = source.fetchTimetable(active.cookieHeader)
                currentCoroutineContext().ensureActive()
                if (session !== active) return@launch
                // A new session never inherits old-owner weeks, even if its calendar is empty.
                val previous = cache?.takeIf { it.sessionId == active.id }?.entries.orEmpty()
                val now = clock.now()
                val refreshed = data.weeks.map { CachedWeek(it, now) }
                val updated = Cache(active.id, now, mergeWeeks(previous, refreshed))
                if (keepStorageError { files.writeTimetable(Json.encodeToString(updated)) }) {
                    if (cache?.sessionId != active.id) selectedMonday = null
                    cache = updated
                    failure = null
                    hasStorageFailure = false
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: TimetableFailure) {
                if (session !== active) return@launch
                if (e.kind == TimetableFailure.Kind.Expired) {
                    session = EduSession.Expired
                    keepStorageError { sessions.write(EduSession.Expired) }
                }
                failure = e.kind
            } finally {
                if (refreshJob === currentCoroutineContext()[Job]) {
                    refreshJob = null
                    publish()
                }
            }
        }
        refreshJob = job
        publish()
        job.start()
    }

    fun clearEduAccount() {
        if (!isAccountStorageReady) return
        invalidateAccountWork()
        hasStorageFailure = false
        clearLocalSession()
        publish()
    }

    fun fullLogout() {
        invalidateAccountWork()
        session = null
        failure = null
        cache = null
        selectedMonday = null
        if (accountStorage != AccountStorage.CleanupPending) accountStorage = AccountStorage.LogoutRequested
        prepareAccountStorage()
        publish()
    }

    private fun prepareAccountStorage() {
        hasStorageFailure = false
        if (accountStorage == AccountStorage.Unchecked) {
            var cleanupPending = false
            if (!keepStorageError { cleanupPending = files.isAccountCleanupPending }) return
            if (!cleanupPending) {
                accountStorage = AccountStorage.Ready
                restoreAccount()
                return
            }
            accountStorage = AccountStorage.CleanupPending
        }
        if (accountStorage == AccountStorage.LogoutRequested) {
            if (!keepStorageError { files.isAccountCleanupPending = true }) return
            accountStorage = AccountStorage.CleanupPending
        }
        if (accountStorage == AccountStorage.CleanupPending) finishAccountCleanup()
    }

    private fun restoreAccount() {
        keepStorageError { cache = files.restoreTimetable()?.let { Json.decodeFromString<Cache>(it) } }
        keepStorageError { session = sessions.restore() }
    }

    private fun finishAccountCleanup() {
        val sessionCleared = clearLocalSession()
        val filesCleared = keepStorageError { files.clearAccountData() }
        if (sessionCleared && filesCleared && keepStorageError { files.isAccountCleanupPending = false }) {
            accountStorage = AccountStorage.Ready
        }
    }

    private fun clearLocalSession(): Boolean {
        session = null
        failure = null
        val refreshDisabled = keepStorageError { prefs.isAutoRefreshEnabled = false }
        val sessionCleared = keepStorageError { sessions.write(null) }
        return refreshDisabled && sessionCleared
    }

    private fun mergeWeeks(previous: List<CachedWeek>, refreshed: List<CachedWeek>): List<CachedWeek> {
        if (refreshed.isEmpty()) return emptyList()
        if (previous.isEmpty()) return refreshed
        val refreshedMondays = refreshed.mapTo(HashSet()) { it.week.monday }
        val retained = previous.filterNot { it.week.monday in refreshedMondays }
        return if (retained.isEmpty()) refreshed else (retained + refreshed).sortedBy { it.week.monday }
    }

    private fun invalidateAccountWork() {
        loginAttempt++
        stopRefresh()
    }

    private fun stopRefresh() {
        val job = refreshJob
        refreshJob = null
        job?.cancel()
    }

    private inline fun keepStorageError(action: () -> Unit): Boolean = try {
        action()
        true
    } catch (_: Exception) {
        hasStorageFailure = true
        false
    }

    private fun publish() {
        val active = session as? EduSession.Active
        val entries = cache?.entries.orEmpty()
        val today = clock.now().toLocalDateTime(SCHOOL_TIME_ZONE).date
        val monday = WeekAnchor.anchorMonday(today).toString()
        val current = entries.firstOrNull { it.week.monday >= monday } ?: entries.lastOrNull()
        val selected = entries.firstOrNull { it.week.monday == selectedMonday } ?: current
        _state.value = EduTimetableUiState(
            status = when {
                hasStorageFailure -> EduTimetableStatus.StorageUnavailable
                session == EduSession.Expired -> EduTimetableStatus.Expired
                active == null -> EduTimetableStatus.SignedOut
                !isOnline || failure == TimetableFailure.Kind.Offline -> EduTimetableStatus.Offline
                failure == TimetableFailure.Kind.Unavailable -> EduTimetableStatus.Unavailable
                cache?.sessionId != active.id -> EduTimetableStatus.AwaitingTimetable
                else -> EduTimetableStatus.Ready
            },
            hasSession = active != null,
            hasPreviousCache = active != null && cache != null && cache?.sessionId != active.id,
            isRefreshing = refreshJob != null,
            isAccountStorageReady = isAccountStorageReady,
            isAutoRefreshEnabled = isAccountStorageReady && prefs.isAutoRefreshEnabled,
            updatedAt = cache?.savedAt,
            selectedWeekUpdatedAt = selected?.savedAt,
            weeks = cache?.weeks.orEmpty(),
            selectedWeek = selected?.week,
            currentMonday = monday,
            isNetworkReachable = isOnline,
        )
    }

    private enum class AccountStorage { Unchecked, Ready, LogoutRequested, CleanupPending }

    @Serializable
    private data class Cache(val sessionId: EduSessionId, val savedAt: Instant, val entries: List<CachedWeek>) {
        val weeks: List<Week> = entries.map { it.week }
    }

    @Serializable
    private data class CachedWeek(val week: Week, val savedAt: Instant)
}
