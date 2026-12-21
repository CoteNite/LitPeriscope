package com.luolit.app.shared.edu

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.luolit.app.shared.TimetableLessons
import com.luolit.app.shared.TimetableStyle
import com.luolit.app.shared.timetableStyle
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Instant

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun EduTimetableApp(controller: EduTimetableController, onLogin: () -> Unit) {
    val state by controller.state.collectAsState()
    var settingsOpen by remember { mutableStateOf(false) }
    var confirmLogout by remember { mutableStateOf(false) }
    var isFinishingFullLogout by remember { mutableStateOf(false) }
    val style = timetableStyle()
    val body = style.body
    val actionStyle = body.copy(color = style.accent, fontWeight = FontWeight.Medium)
    val scroll = rememberScrollState()
    LaunchedEffect(settingsOpen, state.selectedWeek?.monday) { scroll.scrollTo(0) }
    LaunchedEffect(isFinishingFullLogout, state.isAccountStorageReady) {
        if (isFinishingFullLogout && controller.state.value.isAccountStorageReady) {
            settingsOpen = false
            confirmLogout = false
            isFinishingFullLogout = false
        }
    }

    Column(
        modifier = Modifier.fillMaxSize().background(style.background).safeDrawingPadding()
            .verticalScroll(scroll).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        BasicText(
            if (settingsOpen) "账户" else "周课表",
            modifier = Modifier.semantics { heading() },
            style = body.copy(fontSize = 28.sp, fontWeight = FontWeight.SemiBold),
        )
        val status = state.statusLabel()
        val updatedAt = if (settingsOpen) state.updatedAt else state.selectedWeekUpdatedAt ?: state.updatedAt
        if (status != null || updatedAt != null) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (status != null) {
                    BasicText(
                        status,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        style = body,
                    )
                }
                updatedAt?.let { BasicText("上次成功更新 · ${formatTime(it)}", style = body) }
            }
        }
        if (settingsOpen) {
            Action("返回课表", actionStyle) {
                settingsOpen = false
                confirmLogout = false
            }
            val loginLabel = if (state.hasSession || state.status == EduTimetableStatus.Expired) "重新登录" else "登录教务"
            Action(loginLabel, actionStyle, enabled = state.isAccountStorageReady, onClick = onLogin)
            BasicText(
                "自动刷新 · ${if (state.isAutoRefreshEnabled) "开启" else "关闭"}",
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .toggleable(
                        state.isAutoRefreshEnabled,
                        enabled = state.isAccountStorageReady,
                        role = Role.Switch,
                        onValueChange = controller::setAutoRefreshEnabled,
                    )
                    .padding(vertical = 12.dp),
                style = actionStyle,
            )
            Action("退出并清除教务账户", actionStyle, enabled = state.isAccountStorageReady) {
                controller.clearEduAccount()
                if (controller.state.value.status != EduTimetableStatus.StorageUnavailable) settingsOpen = false
            }
            if (!confirmLogout) {
                Action("完全退出", actionStyle) { confirmLogout = true }
            } else {
                BasicText("清除本机账号数据和网盘配置，保留设备偏好及网盘原文件。", style = body)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Action("取消", actionStyle) { confirmLogout = false }
                    Action("确认完全退出", actionStyle) {
                        controller.fullLogout()
                        confirmLogout = false
                        isFinishingFullLogout = true
                    }
                }
            }
        } else {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Action("账户设置", actionStyle) { settingsOpen = true }
                when {
                    state.isRefreshing -> BasicText(
                        "正在刷新…", modifier = Modifier.padding(vertical = 12.dp), style = body,
                    )
                    !state.hasSession -> Action(
                        if (state.status == EduTimetableStatus.Expired) "重新登录" else "登录教务",
                        actionStyle,
                        enabled = state.isAccountStorageReady,
                        onClick = onLogin,
                    )
                    else -> Action("刷新", actionStyle, state.canRefresh, controller::refresh)
                }
            }
            WeekContent(state, controller, style, actionStyle)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WeekContent(
    state: EduTimetableUiState,
    controller: EduTimetableController,
    style: TimetableStyle,
    actionStyle: TextStyle,
) {
    val week = state.selectedWeek ?: return
    val index = state.weeks.indexOfFirst { it.monday == week.monday }
    val number = if (week.no > 0) "第 ${week.no} 周 · " else ""
    val current = if (week.monday == state.currentMonday) " · 本周" else ""
    BasicText("$number${week.monday} 至 ${week.sunday}$current", style = style.body)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        state.weeks.getOrNull(index - 1)?.let { previous ->
            Action("上一周", actionStyle) { controller.selectWeek(previous.monday) }
        }
        state.weeks.getOrNull(index + 1)?.let { next ->
            Action("下一周", actionStyle) { controller.selectWeek(next.monday) }
        }
        if (week.monday != state.currentMonday && state.weeks.any { it.monday == state.currentMonday }) {
            Action("回到本周", actionStyle, onClick = controller::jumpToCurrentWeek)
        }
    }
    TimetableLessons(week, style)
}

@Composable
private fun Action(label: String, style: TextStyle, enabled: Boolean = true, onClick: () -> Unit) {
    BasicText(
        label,
        modifier = Modifier.heightIn(min = 48.dp)
            .background(style.color.copy(alpha = 0.12f), RoundedCornerShape(12.dp))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(12.dp),
        style = if (enabled) style else style.copy(color = style.color.copy(alpha = 0.5f)),
    )
}

private fun EduTimetableUiState.statusLabel(): String? {
    val reason = when (status) {
        EduTimetableStatus.Ready -> return null
        EduTimetableStatus.SignedOut -> "未登录教务"
        EduTimetableStatus.Expired -> "教务会话已失效"
        EduTimetableStatus.Offline -> "当前设备未连接网络"
        EduTimetableStatus.Unavailable -> "暂时无法更新教务数据，请稍后重试"
        EduTimetableStatus.AwaitingTimetable -> if (hasPreviousCache) "尚未确认新会话的课表" else "尚未读取课表"
        EduTimetableStatus.StorageUnavailable -> "无法访问本机教务数据，请重试"
    }
    return when {
        hasPreviousCache -> "$reason · 正在只读浏览先前课表"
        isReadOnly -> "$reason · 只读浏览"
        else -> reason
    }
}

private fun formatTime(instant: Instant): String {
    val local = instant.toLocalDateTime(SCHOOL_TIME_ZONE)
    return "${local.date} ${local.hour.toString().padStart(2, '0')}:${local.minute.toString().padStart(2, '0')}"
}
