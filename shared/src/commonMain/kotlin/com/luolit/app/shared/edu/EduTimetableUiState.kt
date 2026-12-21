package com.luolit.app.shared.edu

import com.luolit.app.core.model.Week
import kotlin.time.Instant

internal data class EduTimetableUiState(
    val status: EduTimetableStatus = EduTimetableStatus.SignedOut,
    val hasSession: Boolean = false,
    val hasPreviousCache: Boolean = false,
    val isRefreshing: Boolean = false,
    val isAccountStorageReady: Boolean = false,
    val isAutoRefreshEnabled: Boolean = false,
    val updatedAt: Instant? = null,
    val selectedWeekUpdatedAt: Instant? = null,
    val weeks: List<Week> = emptyList(),
    val selectedWeek: Week? = null,
    val currentMonday: String = "",
    val isNetworkReachable: Boolean = true,
) {
    val isReadOnly: Boolean get() = updatedAt != null && status != EduTimetableStatus.Ready
    val canRefresh: Boolean get() = hasSession && !isRefreshing && isNetworkReachable
}
