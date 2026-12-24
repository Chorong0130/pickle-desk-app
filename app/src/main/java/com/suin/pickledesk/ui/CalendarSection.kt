package com.suin.pickledesk.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.suin.pickledesk.R
import com.suin.pickledesk.data.CalendarOption
import com.suin.pickledesk.data.CalendarSnapshot
import com.suin.pickledesk.data.DeviceScheduleItem
import com.suin.pickledesk.data.isHolidayCalendarName
import com.suin.pickledesk.data.parseDeviceCalendarMillis
import com.suin.pickledesk.data.ScheduleItem
import java.text.ParsePosition
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import kotlinx.coroutines.delay


private const val MAX_VISIBLE_SCHEDULE_ITEMS = 15

private const val DEFAULT_EVENT_DURATION_MS = 60L * 60L * 1000L


// -------------------------------------------------------------
// Internal merged schedule display model
// -------------------------------------------------------------

private data class ScheduleDisplayItem(
    val beginMillis: Long?,
    val allDay: Boolean,
    val title: String,
    val subtitle: String,
    val deviceEvent: Boolean,
    val fallbackDate: String = "",
    val remote: ScheduleItem? = null,
    val endMillis: Long? = null
)

private data class ParsedRemoteDate(
    val beginMillis: Long,
    val allDay: Boolean,
    val endMillis: Long,
    val isDateRange: Boolean = false
)


// -------------------------------------------------------------
// Public schedule and calendar section
// -------------------------------------------------------------

@Composable
fun ScheduleCalendarSection(
    remoteItems: List<ScheduleItem>,
    calendar: CalendarSnapshot,
    onRequestPermission: () -> Unit,
    onAddEvent: (
        title: String,
        beginMillis: Long,
        endMillis: Long,
        allDay: Boolean,
        notes: String,
        calendarId: Long?
    ) -> Unit,
    onAddRemote: () -> Unit = {},
    onEditRemote: (ScheduleItem) -> Unit = {},
    deviceScheduleItems: List<DeviceScheduleItem> = emptyList()
) {

    var addDialogVisible by remember {

        mutableStateOf(false)
    }

    val scheduleNow = produceState(
        initialValue = System.currentTimeMillis()
    ) {
        while (true) {
            value = System.currentTimeMillis()
            delay(1_000L)
        }
    }.value

    val mergedItems = remember(
        remoteItems,
        calendar.events,
        calendar.permissionGranted,
        deviceScheduleItems,
        scheduleNow
    ) {
        mergeScheduleItems(
            remoteItems = remoteItems,
            calendar = calendar,
            now = scheduleNow,
            deviceScheduleItems = deviceScheduleItems
        )
    }

    DeskCard(
        title = stringResource(
            R.string.schedule_title
        ),

        trailing = {

            Row(
                verticalAlignment =
                    Alignment.CenterVertically,

                horizontalArrangement =
                    Arrangement.spacedBy(4.dp)
            ) {

                TextButton(
                    onClick = {

                        addDialogVisible = true
                    }
                ) {

                    Text(
                        text = "+ 캘린더",

                        color = DeskColors.TextSecondary,

                        fontSize = 12.sp,

                        fontWeight = FontWeight.Medium
                    )
                }

                TextButton(
                    onClick = onAddRemote
                ) {

                    Text(
                        text = "+ 일정",

                        color = DeskColors.Blue,

                        fontSize = 12.sp,

                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }
    ) {

        // -----------------------------------------------------
        // Calendar permission request
        // -----------------------------------------------------

        if (!calendar.permissionGranted) {

            CalendarPermissionPanel(
                onRequestPermission =
                    onRequestPermission
            )

            CalendarSectionDivider()
        }


        // -----------------------------------------------------
        // CalendarProvider error
        // -----------------------------------------------------

        val error =
            calendar.error

        if (
            calendar.permissionGranted &&
            !error.isNullOrBlank()
        ) {

            Text(
                text = error,

                color = DeskColors.Red,

                fontSize = 12.sp,

                lineHeight = 18.sp
            )

            CalendarSectionDivider()
        }


        // -----------------------------------------------------
        // Merged remote and device calendar events
        // -----------------------------------------------------

        if (mergedItems.isEmpty()) {

            CalendarSectionDescription(
                text = stringResource(
                    R.string.calendar_empty
                )
            )

        } else {

            Column(
                modifier =
                    Modifier.fillMaxWidth(),

                verticalArrangement =
                    Arrangement.spacedBy(2.dp)
            ) {

                mergedItems.forEachIndexed {
                    index,
                    item ->

                    CalendarScheduleRow(
                        item = item,

                        onEdit = item.remote?.let {
                            remote ->

                            {
                                onEditRemote(remote)
                            }
                        }
                    )

                    if (
                        index <
                        mergedItems.lastIndex
                    ) {

                        CalendarSectionDivider()
                    }
                }
            }
        }
    }


    // ---------------------------------------------------------
    // Add event dialog
    // ---------------------------------------------------------

    if (addDialogVisible) {

        CalendarAddEventDialog(
            calendars =
                calendar.calendars,

            permissionGranted =
                calendar.permissionGranted,

            onRequestPermission =
                onRequestPermission,

            onDismiss = {

                addDialogVisible = false
            },

            onSave = {
                title,
                beginMillis,
                endMillis,
                allDay,
                notes,
                calendarId ->

                onAddEvent(
                    title,
                    beginMillis,
                    endMillis,
                    allDay,
                    notes,
                    calendarId
                )

                addDialogVisible = false
            }
        )
    }
}


// -------------------------------------------------------------
// Calendar permission panel
// -------------------------------------------------------------

@Composable
private fun CalendarPermissionPanel(
    onRequestPermission: () -> Unit
) {

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(
                color = DeskColors.SurfaceVariant,

                shape =
                    RoundedCornerShape(10.dp)
            )
            .padding(12.dp),

        verticalArrangement =
            Arrangement.spacedBy(8.dp)
    ) {

        CalendarSectionDescription(
            text = stringResource(
                R.string.calendar_permission_needed
            )
        )

        Button(
            onClick = onRequestPermission,

            colors = ButtonDefaults.buttonColors(
                containerColor =
                    DeskColors.Blue,

                contentColor =
                    DeskColors.Background
            )
        ) {

            Text(
                text = stringResource(
                    R.string.calendar_permission_grant
                ),

                fontSize = 12.sp,

                fontWeight = FontWeight.Medium
            )
        }
    }
}


// -------------------------------------------------------------
// Individual schedule row
// -------------------------------------------------------------

@Composable
private fun CalendarScheduleRow(
    item: ScheduleDisplayItem,
    onEdit: (() -> Unit)? = null
) {

    val beginMillis =
        item.beginMillis

    val dateText = if (
        beginMillis != null
    ) {

        formatDeskTime(
            beginMillis,
            "M.d(EEE)"
        )

    } else {

        item.fallbackDate.ifBlank {
            "—"
        }
    }

    val timeText = when {

        item.allDay -> {

            stringResource(
                R.string.calendar_all_day
            )
        }

        beginMillis != null -> {

            formatDeskTime(
                beginMillis,
                "HH:mm"
            )
        }

        else -> {

            "—"
        }
    }

    val dateAndTime = if (
        beginMillis != null
    ) {

        stringResource(
            R.string.calendar_time_format,
            dateText,
            timeText
        )

    } else {

        dateText
    }

    val titleText =
        item.title.ifBlank {

            stringResource(
                R.string.calendar_untitled
            )
        }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(
                enabled = onEdit != null
            ) {

                onEdit?.invoke()
            }
            .padding(
                horizontal = 2.dp,
                vertical = 10.dp
            ),

        horizontalArrangement =
            Arrangement.spacedBy(10.dp),

        verticalAlignment =
            Alignment.Top
    ) {

        Column(
            modifier =
                Modifier.weight(1f),

            verticalArrangement =
                Arrangement.spacedBy(5.dp)
        ) {

            Text(
                text = dateAndTime,

                color = DeskColors.Blue,

                fontSize = 12.sp,

                fontWeight =
                    FontWeight.SemiBold,

                lineHeight = 17.sp
            )

            Text(
                text = titleText,

                color =
                    DeskColors.TextPrimary,

                fontSize = 15.sp,

                fontWeight =
                    FontWeight.Medium,

                lineHeight = 20.sp,

                maxLines = 2,

                overflow =
                    TextOverflow.Ellipsis
            )

            if (item.subtitle.isNotBlank()) {

                Text(
                    text = item.subtitle,

                    color =
                        DeskColors.TextSecondary,

                    fontSize = 12.sp,

                    lineHeight = 17.sp,

                    maxLines = 2,

                    overflow =
                        TextOverflow.Ellipsis
                )
            }
        }

        if (item.deviceEvent) {

            StatusBadge(
                text = stringResource(
                    R.string.calendar_device_badge
                ),

                color =
                    DeskColors.Blue
            )
        }

        if (onEdit != null) {

            TextButton(
                onClick = {
                    onEdit.invoke()
                }
            ) {

                Text(
                    text = "수정",

                    color = DeskColors.Blue,

                    fontSize = 12.sp,

                    fontWeight = FontWeight.Medium
                )
            }
        }
    }
}


// -------------------------------------------------------------
// Calendar event creation dialog
// -------------------------------------------------------------

@Composable
private fun CalendarAddEventDialog(
    calendars: List<CalendarOption>,
    permissionGranted: Boolean,
    onRequestPermission: () -> Unit,
    onDismiss: () -> Unit,
    onSave: (
        title: String,
        beginMillis: Long,
        endMillis: Long,
        allDay: Boolean,
        notes: String,
        calendarId: Long?
    ) -> Unit
) {

    var title by remember {

        mutableStateOf("")
    }

    var date by remember {

        mutableStateOf("")
    }

    var time by remember {

        mutableStateOf("")
    }

    var notes by remember {

        mutableStateOf("")
    }

    var selectedCalendarId by remember {

        mutableStateOf<Long?>(null)
    }

    var errorResourceId by remember {

        mutableStateOf<Int?>(null)
    }

    val defaultCalendar =
        calendars.firstOrNull {
            it.primary
        } ?: calendars.firstOrNull()

    val activeCalendar =
        calendars.firstOrNull {

            it.id ==
                selectedCalendarId

        } ?: defaultCalendar

    val activeCalendarId =
        activeCalendar?.id

    AlertDialog(
        onDismissRequest =
            onDismiss,

        containerColor =
            DeskColors.Surface,

        title = {

            Text(
                text = stringResource(
                    R.string.calendar_add_title
                ),

                color =
                    DeskColors.TextPrimary,

                fontSize = 20.sp,

                fontWeight =
                    FontWeight.Bold
            )
        },

        text = {

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(
                        max = 420.dp
                    )
                    .verticalScroll(
                        rememberScrollState()
                    ),

                verticalArrangement =
                    Arrangement.spacedBy(12.dp)
            ) {

                if (!permissionGranted) {

                    CalendarPermissionPanel(
                        onRequestPermission =
                            onRequestPermission
                    )
                }


                // ---------------------------------------------
                // Event title
                // ---------------------------------------------

                OutlinedTextField(
                    value = title,

                    onValueChange = {

                        title = it

                        errorResourceId = null
                    },

                    modifier =
                        Modifier.fillMaxWidth(),

                    label = {

                        Text(
                            stringResource(
                                R.string.calendar_field_title
                            )
                        )
                    },

                    singleLine = true,

                    isError =
                        errorResourceId ==
                            R.string.calendar_title_required
                )


                // ---------------------------------------------
                // Event date
                // ---------------------------------------------

                OutlinedTextField(
                    value = date,

                    onValueChange = {

                        date = it

                        errorResourceId = null
                    },

                    modifier =
                        Modifier.fillMaxWidth(),

                    label = {

                        Text(
                            stringResource(
                                R.string.calendar_field_date
                            )
                        )
                    },

                    placeholder = {

                        Text("2026-12-15")
                    },

                    singleLine = true,

                    isError =
                        errorResourceId ==
                            R.string.calendar_invalid_date
                )


                // ---------------------------------------------
                // Optional time
                //
                // Empty time means an all-day event.
                // ---------------------------------------------

                OutlinedTextField(
                    value = time,

                    onValueChange = {

                        time = it

                        errorResourceId = null
                    },

                    modifier =
                        Modifier.fillMaxWidth(),

                    label = {

                        Text(
                            stringResource(
                                R.string.calendar_field_time
                            )
                        )
                    },

                    placeholder = {

                        Text("19:30")
                    },

                    singleLine = true,

                    isError =
                        errorResourceId ==
                            R.string.calendar_invalid_time
                )


                // ---------------------------------------------
                // Optional event notes
                // ---------------------------------------------

                OutlinedTextField(
                    value = notes,

                    onValueChange = {

                        notes = it
                    },

                    modifier =
                        Modifier.fillMaxWidth(),

                    label = {

                        Text(
                            stringResource(
                                R.string.calendar_field_notes
                            )
                        )
                    },

                    minLines = 2,

                    maxLines = 4
                )


                // ---------------------------------------------
                // Writable calendar selection
                // ---------------------------------------------

                Text(
                    text = stringResource(
                        R.string.calendar_field_calendar
                    ),

                    color =
                        DeskColors.TextSecondary,

                    fontSize = 12.sp,

                    fontWeight =
                        FontWeight.SemiBold
                )

                if (calendars.isEmpty()) {

                    CalendarSectionDescription(
                        text = stringResource(
                            R.string.calendar_default_target
                        )
                    )

                } else {

                    Column(
                        modifier =
                            Modifier.fillMaxWidth(),

                        verticalArrangement =
                            Arrangement.spacedBy(4.dp)
                    ) {

                        calendars.forEach { option ->

                            val selected =
                                option.id ==
                                    activeCalendarId

                            CalendarSelectionButton(
                                option = option,

                                selected = selected,

                                onClick = {

                                    selectedCalendarId =
                                        option.id
                                }
                            )
                        }
                    }
                }


                // ---------------------------------------------
                // Input validation error
                // ---------------------------------------------

                val currentError =
                    errorResourceId

                if (currentError != null) {

                    Text(
                        text = stringResource(
                            currentError
                        ),

                        color =
                            DeskColors.Red,

                        fontSize = 12.sp,

                        lineHeight = 18.sp
                    )
                }
            }
        },

        confirmButton = {

            TextButton(
                enabled =
                    permissionGranted,

                onClick = {

                    val normalizedTitle =
                        title.trim()

                    val normalizedDate =
                        date.trim()

                    val normalizedTime =
                        time.trim()

                    val normalizedNotes =
                        notes.trim()


                    // -----------------------------------------
                    // Validate title
                    // -----------------------------------------

                    if (
                        normalizedTitle.isBlank()
                    ) {

                        errorResourceId =
                            R.string.calendar_title_required

                        return@TextButton
                    }


                    // -----------------------------------------
                    // Validate date
                    // -----------------------------------------

                    val dateMillis =
                        parseCalendarInputDate(
                            normalizedDate
                        )

                    if (dateMillis == null) {

                        errorResourceId =
                            R.string.calendar_invalid_date

                        return@TextButton
                    }


                    // -----------------------------------------
                    // Resolve all-day or timed event
                    // -----------------------------------------

                    val allDay =
                        normalizedTime.isBlank()

                    val beginMillis: Long

                    val endMillis: Long

                    if (allDay) {

                        beginMillis =
                            dateMillis

                        // Use the next local calendar date,
                        // not a fixed 24-hour duration.
                        endMillis =
                            Calendar.getInstance().apply {

                                timeInMillis =
                                    dateMillis

                                add(
                                    Calendar.DAY_OF_MONTH,
                                    1
                                )

                            }.timeInMillis

                    } else {

                        val timedMillis =
                            parseCalendarInputDateTime(
                                date =
                                    normalizedDate,

                                time =
                                    normalizedTime
                            )

                        if (timedMillis == null) {

                            errorResourceId =
                                R.string.calendar_invalid_time

                            return@TextButton
                        }

                        beginMillis =
                            timedMillis

                        // The form has no end-time field.
                        // Timed events default to one hour.
                        endMillis =
                            beginMillis +
                                DEFAULT_EVENT_DURATION_MS
                    }

                    errorResourceId = null

                    onSave(
                        normalizedTitle,

                        beginMillis,

                        endMillis,

                        allDay,

                        normalizedNotes,

                        activeCalendarId
                    )
                }
            ) {

                Text(
                    text = stringResource(
                        R.string.calendar_save
                    ),

                    color = if (
                        permissionGranted
                    ) {

                        DeskColors.Blue

                    } else {

                        DeskColors.TextSecondary
                    },

                    fontWeight =
                        FontWeight.SemiBold
                )
            }
        },

        dismissButton = {

            TextButton(
                onClick = onDismiss
            ) {

                Text(
                    text = stringResource(
                        R.string.calendar_cancel
                    ),

                    color =
                        DeskColors.TextSecondary
                )
            }
        }
    )
}


// -------------------------------------------------------------
// Individual calendar selection button
// -------------------------------------------------------------

@Composable
private fun CalendarSelectionButton(
    option: CalendarOption,
    selected: Boolean,
    onClick: () -> Unit
) {

    TextButton(
        onClick = onClick,

        modifier = Modifier
            .fillMaxWidth()
            .background(
                color = if (selected) {

                    DeskColors.SurfaceVariant

                } else {

                    DeskColors.Surface
                },

                shape =
                    RoundedCornerShape(8.dp)
            )
    ) {

        Row(
            modifier =
                Modifier.fillMaxWidth(),

            horizontalArrangement =
                Arrangement.spacedBy(10.dp),

            verticalAlignment =
                Alignment.CenterVertically
        ) {

            Text(
                text = if (selected) {

                    "◉"

                } else {

                    "○"
                },

                color = if (selected) {

                    DeskColors.Green

                } else {

                    DeskColors.TextSecondary
                },

                fontSize = 17.sp
            )

            Column(
                modifier =
                    Modifier.weight(1f),

                verticalArrangement =
                    Arrangement.spacedBy(2.dp)
            ) {

                Text(
                    text = option.name,

                    color =
                        DeskColors.TextPrimary,

                    fontSize = 13.sp,

                    fontWeight = if (selected) {

                        FontWeight.SemiBold

                    } else {

                        FontWeight.Normal
                    },

                    maxLines = 2,

                    overflow =
                        TextOverflow.Ellipsis
                )

                if (option.primary) {

                    Text(
                        text = stringResource(
                            R.string.calendar_primary
                        ),

                        color =
                            DeskColors.TextSecondary,

                        fontSize = 11.sp
                    )
                }
            }
        }
    }
}


// -------------------------------------------------------------
// Merge remote schedules and device calendar events
// -------------------------------------------------------------

private fun mergeScheduleItems(
    remoteItems: List<ScheduleItem>,
    calendar: CalendarSnapshot,
    now: Long = System.currentTimeMillis(),
    deviceScheduleItems: List<DeviceScheduleItem> = emptyList()
): List<ScheduleDisplayItem> {

    val remote = remoteItems.mapNotNull { item ->

        val parsed = parseRemoteScheduleDate(
            rawDate = item.date,
            now = now
        )?.let {
            resolveRemoteScheduleTimes(
                item = item,
                parsed = it
            )
        }

        // 날짜 파싱 실패 항목은 유지
        // 표시 종료 시각이 지난 일정만 제외
        if (parsed != null &&
            parsed.endMillis < now
        ) {
            return@mapNotNull null
        }

        ScheduleDisplayItem(
            beginMillis = parsed?.beginMillis,
            endMillis = parsed?.endMillis,
            allDay = parsed?.allDay ?: true,
            title = item.title,
            subtitle = item.sub,
            deviceEvent = false,
            fallbackDate = item.date,
            remote = item
        )
    }

    // 같은 날짜와 같은 정규화 제목의 서버 일정은
    // 최초 항목만 유지
    // 날짜를 파싱하지 못한 일정은 중복 제거 대상에서 제외
    val uniqueRemote = mutableListOf<ScheduleDisplayItem>()

    remote.forEach { item ->

        val duplicate = uniqueRemote.any { existing ->

            isSameScheduleDay(existing, item) &&
                normalizeScheduleTitle(existing.title)
                    .let { normalized ->
                        normalized.isNotEmpty() &&
                            normalized ==
                            normalizeScheduleTitle(item.title)
                    }
        }

        if (!duplicate) {
            uniqueRemote.add(item)
        }
    }

    val device = if (calendar.permissionGranted) {
        calendar.events.mapNotNull { event ->

            val effectiveEnd = resolveScheduleDisplayEnd(
                beginMillis = event.beginMillis,
                endMillis = event.endMillis,
                allDay = event.allDay
            )

            if (effectiveEnd < now) {
                return@mapNotNull null
            }

            ScheduleDisplayItem(
                beginMillis = event.beginMillis,
                endMillis = effectiveEnd,
                allDay = event.allDay,
                title = event.title,
                subtitle = listOf(
                    event.calendarName.orEmpty(),
                    event.notes.orEmpty()
                ).filter {
                    it.isNotBlank()
                }.joinToString(" · "),
                deviceEvent = true,
                remote = null
            )
        }
    } else {
        emptyList()
    }

    // 폰 캘린더와 서버 동기화 기기 일정의
    // 기존 중복 제거 규칙 유지
    val localKeys = device.map {
        it.title to it.beginMillis
    }.toSet()

    val synced = deviceScheduleItems.mapNotNull { item ->

        // 서버에 남아 있는 휴일·절기 캘린더 동기화 항목도 숨긴다.
        if (isHolidayCalendarName(item.calendarName)) {

            return@mapNotNull null
        }

        val begin = parseDeviceCalendarMillis(item.begin)
            ?: return@mapNotNull null

        val end = parseDeviceCalendarMillis(item.end)
            ?: return@mapNotNull null

        if (end < begin || (item.title to begin) in localKeys) {
            return@mapNotNull null
        }

        val effectiveEnd = resolveScheduleDisplayEnd(
            beginMillis = begin,
            endMillis = end,
            allDay = item.allDay
        )

        if (effectiveEnd < now) {
            return@mapNotNull null
        }

        ScheduleDisplayItem(
            beginMillis = begin,
            endMillis = effectiveEnd,
            allDay = item.allDay,
            title = item.title,
            subtitle = listOf(item.calendarName, item.notes)
                .filter { it.isNotBlank() }
                .joinToString(" · "),
            deviceEvent = true,
            remote = null
        )
    }.distinctBy { it.title to it.beginMillis }

    // 서버 일정과 중복되는 기기 일정은 제외
    // 관리 및 편집이 가능한 서버 일정을 우선 유지
    val uniqueDevice = (device + synced).filterNot { item ->

        uniqueRemote.any { remoteItem ->

            isDuplicateDeviceSchedule(
                remote = remoteItem,
                device = item
            )
        }
    }

    return (uniqueRemote + uniqueDevice)
        .sortedWith(
            compareBy<ScheduleDisplayItem> {
                it.beginMillis == null
            }.thenBy {
                it.beginMillis ?: Long.MAX_VALUE
            }.thenBy {
                !it.allDay
            }
        )
        .take(MAX_VISIBLE_SCHEDULE_ITEMS)
}

// -------------------------------------------------------------
// Schedule duplicate detection helpers
// -------------------------------------------------------------

private fun resolveScheduleDisplayEnd(
    beginMillis: Long,
    endMillis: Long,
    allDay: Boolean
): Long {

    // 종일 일정은 기존 종료 날짜 계산 로직 재사용
    if (allDay) {
        return resolveDeviceScheduleEnd(
            beginMillis = beginMillis,
            endMillis = endMillis,
            allDay = true
        )
    }

    // 유효한 종료 시각이 없는 일정은 시작 후 60분까지 유지
    if (endMillis <= beginMillis) {
        return beginMillis + DEFAULT_EVENT_DURATION_MS
    }

    // 종료 시각이 명시된 일정은 실제 종료 시각 사용
    return endMillis
}

private fun normalizeScheduleTitle(
    title: String
): String {

    // 소문자로 변환하고 공백, 괄호, 문장부호 제거
    // 한글을 포함한 유니코드 문자와 숫자는 유지
    return title
        .lowercase(Locale.ROOT)
        .replace(
            Regex("""[\s\p{Z}\p{P}]+"""),
            ""
        )
}

private fun isSameScheduleDay(
    first: ScheduleDisplayItem,
    second: ScheduleDisplayItem
): Boolean {

    // 날짜를 확인할 수 없는 일정은 중복으로 판단하지 않음
    val firstBegin = first.beginMillis
        ?: return false

    val secondBegin = second.beginMillis
        ?: return false

    // 기존 한국 시간 기준 날짜 계산 헬퍼 재사용
    return scheduleStartOfDay(firstBegin) ==
        scheduleStartOfDay(secondBegin)
}

private fun isDuplicateDeviceSchedule(
    remote: ScheduleDisplayItem,
    device: ScheduleDisplayItem
): Boolean {

    // 서버 일정과 기기 일정 사이에서만 중복 판단
    if (remote.remote == null ||
        remote.deviceEvent ||
        !device.deviceEvent
    ) {
        return false
    }

    // 한국 시간 기준으로 같은 날짜의 일정만 비교
    if (!isSameScheduleDay(remote, device)) {
        return false
    }

    val remoteTitle = normalizeScheduleTitle(
        remote.title
    )

    val deviceTitle = normalizeScheduleTitle(
        device.title
    )

    // 빈 제목으로 인한 잘못된 중복 판단 방지
    if (remoteTitle.isEmpty() ||
        deviceTitle.isEmpty()
    ) {
        return false
    }

    // 정규화된 제목이 같으면 시각과 관계없이 중복
    if (remoteTitle == deviceTitle) {
        return true
    }

    // 한쪽 제목이 다른 쪽 제목을 포함하는지 확인
    val containsTitle =
        remoteTitle.contains(deviceTitle) ||
            deviceTitle.contains(remoteTitle)

    if (!containsTitle) {
        return false
    }

    // 제목이 포함 관계이고 둘 다 종일이면 중복
    if (remote.allDay && device.allDay) {
        return true
    }

    val remoteBegin = remote.beginMillis
        ?: return false

    val deviceBegin = device.beginMillis
        ?: return false

    // 제목이 포함 관계이고 시작 시각 차이가
    // 60분 이내이면 중복
    return kotlin.math.abs(
        remoteBegin - deviceBegin
    ) <= DEFAULT_EVENT_DURATION_MS
}

// -------------------------------------------------------------
// Remote schedule date parsing
// -------------------------------------------------------------

private val scheduleTimeZone =
    TimeZone.getTimeZone("Asia/Seoul")

private val scheduleWeekdaySuffix = Regex(
    """\s*(?:\([월화수목금토일](?:요일)?\)|[월화수목금토일](?:요일)?)\s*$"""
)

private val scheduleShortDatePattern = Regex(
    """^(\d{1,2})/(\d{1,2})$"""
)

private val scheduleDateRangePattern = Regex(
    """^(\d{1,2})/(\d{1,2})\s*[~～]\s*(?:(\d{1,2})/)?(\d{1,2})$"""
)

private val scheduleFullDatePattern = Regex(
    """^(\d{4})([-./])(\d{1,2})\2(\d{1,2})$"""
)

private const val SCHEDULE_CLOCK =
    """(?:[01]?\d|2[0-3]):[0-5]\d"""

private val scheduleTimeRangePattern = Regex(
    """(?<!\d)($SCHEDULE_CLOCK)\s*[~～–—-]\s*($SCHEDULE_CLOCK)(?!\d)"""
)

private val scheduleSingleTimePattern = Regex(
    """(?<!\d)($SCHEDULE_CLOCK)(?!\d)"""
)

private val scheduleDateTimeFormats = listOf(
    "yyyy-MM-dd'T'HH:mm:ss.SSSXXX",
    "yyyy-MM-dd'T'HH:mm:ssXXX",
    "yyyy-MM-dd'T'HH:mmXXX",
    "yyyy-MM-dd'T'HH:mm:ss.SSSZ",
    "yyyy-MM-dd'T'HH:mm:ssZ",
    "yyyy-MM-dd'T'HH:mmZ",
    "yyyy-MM-dd'T'HH:mm:ss.SSS",
    "yyyy-MM-dd'T'HH:mm:ss",
    "yyyy-MM-dd'T'HH:mm",
    "yyyy-MM-dd HH:mm:ss",
    "yyyy-MM-dd HH:mm",
    "yyyy.MM.dd HH:mm:ss",
    "yyyy.MM.dd HH:mm",
    "yyyy/MM/dd HH:mm:ss",
    "yyyy/MM/dd HH:mm"
)

private fun scheduleCalendar(
    millis: Long
): Calendar {
    return Calendar.getInstance(
        scheduleTimeZone,
        Locale.KOREA
    ).apply {
        timeInMillis = millis
    }
}

private fun scheduleStartOfDay(
    millis: Long
): Long {
    return scheduleCalendar(millis).apply {
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis
}

private fun scheduleEndOfDay(
    millis: Long
): Long {
    return scheduleCalendar(millis).apply {
        set(Calendar.HOUR_OF_DAY, 23)
        set(Calendar.MINUTE, 59)
        set(Calendar.SECOND, 59)
        set(Calendar.MILLISECOND, 999)
    }.timeInMillis
}

private fun scheduleDateAtYear(
    reference: Calendar,
    year: Int,
    month: Int,
    day: Int
): Long? {
    if (month !in 1..12 || day !in 1..31) {
        return null
    }

    return try {
        (reference.clone() as Calendar).apply {
            isLenient = false

            set(Calendar.DAY_OF_MONTH, 1)
            set(Calendar.YEAR, year)
            set(Calendar.MONTH, month - 1)
            set(Calendar.DAY_OF_MONTH, day)

            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
    } catch (_: IllegalArgumentException) {
        null
    }
}

private fun resolveScheduleYear(
    month: Int,
    day: Int,
    now: Long
): Long? {
    val today = scheduleCalendar(
        scheduleStartOfDay(now)
    )

    val currentYear = today.get(Calendar.YEAR)

    return listOf(
        currentYear - 1,
        currentYear,
        currentYear + 1
    ).mapNotNull { year ->
        scheduleDateAtYear(
            reference = today,
            year = year,
            month = month,
            day = day
        )
    }.minByOrNull { candidate ->
        kotlin.math.abs(candidate - now)
    }
}

private fun parseRemoteScheduleDate(
    rawDate: String,
    now: Long = System.currentTimeMillis()
): ParsedRemoteDate? {
    val date = rawDate.trim()
        .replace(scheduleWeekdaySuffix, "")
        .trim()

    if (date.isEmpty()) {
        return null
    }

    val today = scheduleCalendar(
        scheduleStartOfDay(now)
    )

    // M/d~d 또는 M/d~M/d
    scheduleDateRangePattern.matchEntire(date)?.let { match ->
        val startMonth = match.groupValues[1].toInt()
        val startDay = match.groupValues[2].toInt()

        val endMonth = match.groupValues[3]
            .toIntOrNull() ?: startMonth

        val endDay = match.groupValues[4].toInt()

        val begin = resolveScheduleYear(
            month = startMonth,
            day = startDay,
            now = now
        ) ?: return null

        val startYear = scheduleCalendar(begin)
            .get(Calendar.YEAR)

        val endYear = if (endMonth < startMonth) {
            startYear + 1
        } else {
            startYear
        }

        val endDate = scheduleDateAtYear(
            reference = today,
            year = endYear,
            month = endMonth,
            day = endDay
        ) ?: return null

        if (endDate < begin) {
            return null
        }

        return ParsedRemoteDate(
            beginMillis = begin,
            allDay = true,
            endMillis = scheduleEndOfDay(endDate),
            isDateRange = true
        )
    }

    // M/d 또는 M/d (E)
    scheduleShortDatePattern.matchEntire(date)?.let { match ->
        val begin = resolveScheduleYear(
            month = match.groupValues[1].toInt(),
            day = match.groupValues[2].toInt(),
            now = now
        ) ?: return null

        return ParsedRemoteDate(
            beginMillis = begin,
            allDay = true,
            endMillis = scheduleEndOfDay(begin)
        )
    }

    // yyyy-MM-dd, yyyy.MM.dd, yyyy/MM/dd
    scheduleFullDatePattern.matchEntire(date)?.let { match ->
        val begin = scheduleDateAtYear(
            reference = today,
            year = match.groupValues[1].toInt(),
            month = match.groupValues[3].toInt(),
            day = match.groupValues[4].toInt()
        ) ?: return null

        return ParsedRemoteDate(
            beginMillis = begin,
            allDay = true,
            endMillis = scheduleEndOfDay(begin)
        )
    }

    // 기존 ISO 계열 날짜 및 시각
    for (pattern in scheduleDateTimeFormats) {
        val formatter = SimpleDateFormat(
            pattern,
            Locale.US
        ).apply {
            isLenient = false
            timeZone = scheduleTimeZone
        }

        val position = ParsePosition(0)
        val parsed = formatter.parse(date, position)

        if (parsed != null &&
            position.index == date.length
        ) {
            return ParsedRemoteDate(
                beginMillis = parsed.time,
                allDay = false,
                endMillis = parsed.time
            )
        }
    }

    return null
}

private fun scheduleMillisAtTime(
    dateMillis: Long,
    clock: String
): Long {
    val parts = clock.split(":")

    return scheduleCalendar(dateMillis).apply {
        set(Calendar.HOUR_OF_DAY, parts[0].toInt())
        set(Calendar.MINUTE, parts[1].toInt())
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis
}

private fun resolveRemoteScheduleTimes(
    item: ScheduleItem,
    parsed: ParsedRemoteDate
): ParsedRemoteDate {

    // 날짜 범위는 마지막 날 자정 직전까지 유지
    if (parsed.isDateRange) {
        return parsed
    }

    val text = "${item.title} ${item.sub}"

    val range = scheduleTimeRangePattern.find(text)

    // 시작 시각과 종료 시각이 명시된 일정
    if (range != null) {
        val begin = scheduleMillisAtTime(
            parsed.beginMillis,
            range.groupValues[1]
        )

        var end = scheduleMillisAtTime(
            parsed.beginMillis,
            range.groupValues[2]
        )

        // 자정을 넘어가는 일정
        if (end < begin) {
            end = scheduleCalendar(end).apply {
                add(Calendar.DAY_OF_MONTH, 1)
            }.timeInMillis
        }

        return parsed.copy(
            beginMillis = begin,
            endMillis = end,
            allDay = false
        )
    }

    val single = scheduleSingleTimePattern.find(text)

    // 시작 시각만 명시된 일정은 60분 동안 유지
    if (single != null) {
        val millis = scheduleMillisAtTime(
            parsed.beginMillis,
            single.groupValues[1]
        )

        return parsed.copy(
            beginMillis = millis,
            endMillis = millis + DEFAULT_EVENT_DURATION_MS,
            allDay = false
        )
    }

    // ISO 날짜 형식에 시작 시각만 포함된 경우에도
    // 기본 일정 지속 시간 적용
    if (!parsed.allDay) {

        return parsed.copy(
            endMillis = if (
                parsed.endMillis <= parsed.beginMillis
            ) {
                parsed.beginMillis + DEFAULT_EVENT_DURATION_MS
            } else {
                parsed.endMillis
            }
        )
    }

    // 종일 또는 시각이 없는 일정은 당일 종료까지 유지
    return parsed.copy(
        endMillis = scheduleEndOfDay(parsed.beginMillis)
    )
}

private fun resolveDeviceScheduleEnd(
    beginMillis: Long,
    endMillis: Long,
    allDay: Boolean
): Long {
    if (!allDay) {
        return endMillis
    }

    if (endMillis <= beginMillis) {
        return scheduleEndOfDay(beginMillis)
    }

    val utc = Calendar.getInstance(
        TimeZone.getTimeZone("UTC"),
        Locale.KOREA
    ).apply {
        timeInMillis = endMillis
    }

    val utcMidnight =
        utc.get(Calendar.HOUR_OF_DAY) == 0 &&
        utc.get(Calendar.MINUTE) == 0 &&
        utc.get(Calendar.SECOND) == 0 &&
        utc.get(Calendar.MILLISECOND) == 0

    if (utcMidnight) {
        utc.timeInMillis = endMillis - 1L

        val lastDay = scheduleDateAtYear(
            reference = scheduleCalendar(endMillis),
            year = utc.get(Calendar.YEAR),
            month = utc.get(Calendar.MONTH) + 1,
            day = utc.get(Calendar.DAY_OF_MONTH)
        )

        if (lastDay != null) {
            return scheduleEndOfDay(lastDay)
        }
    }

    // 이미 로컬 시각으로 변환된 종일 이벤트
    return scheduleEndOfDay(endMillis - 1L)
}

// -------------------------------------------------------------
// Strict dialog date parsing
// -------------------------------------------------------------

private fun parseCalendarInputDate(
    value: String
): Long? {

    val validShape =
        value.matches(
            Regex(
                "[0-9]{4}-[0-9]{2}-[0-9]{2}"
            )
        )

    if (!validShape) {

        return null
    }

    return parseCalendarDateStrict(
        value = value,

        pattern = "yyyy-MM-dd"
    )
}


// -------------------------------------------------------------
// Strict dialog date and time parsing
// -------------------------------------------------------------

private fun parseCalendarInputDateTime(
    date: String,
    time: String
): Long? {

    if (
        parseCalendarInputDate(date) == null
    ) {

        return null
    }

    val validTimeShape =
        time.matches(
            Regex(
                "[0-9]{2}:[0-9]{2}"
            )
        )

    if (!validTimeShape) {

        return null
    }

    return parseCalendarDateStrict(
        value = "$date $time",

        pattern = "yyyy-MM-dd HH:mm"
    )
}


// -------------------------------------------------------------
// Shared strict date parser
//
// ParsePosition prevents partially valid strings from being
// accepted. isLenient=false rejects impossible calendar dates.
// -------------------------------------------------------------

private fun parseCalendarDateStrict(
    value: String,
    pattern: String
): Long? {

    return try {

        val formatter =
            SimpleDateFormat(
                pattern,
                Locale.KOREA
            ).apply {

                isLenient = false

                timeZone =
                    TimeZone.getDefault()
            }

        val position =
            ParsePosition(0)

        val parsed =
            formatter.parse(
                value,
                position
            )

        if (
            parsed != null &&
            position.index == value.length &&
            position.errorIndex < 0
        ) {

            parsed.time

        } else {

            null
        }

    } catch (e: Exception) {

        null
    }
}


// -------------------------------------------------------------
// Convert UTC all-day date to local civil date
// -------------------------------------------------------------

private fun calendarUtcDateToLocalMidnight(
    millis: Long
): Long {

    val utcCalendar =
        Calendar.getInstance(
            TimeZone.getTimeZone("UTC")
        ).apply {

            timeInMillis = millis
        }

    return Calendar.getInstance(
        TimeZone.getDefault()
    ).apply {

        clear()

        set(
            utcCalendar.get(Calendar.YEAR),

            utcCalendar.get(Calendar.MONTH),

            utcCalendar.get(Calendar.DAY_OF_MONTH),

            0,

            0,

            0
        )

        set(
            Calendar.MILLISECOND,
            0
        )

    }.timeInMillis
}


// -------------------------------------------------------------
// Local description helper
// -------------------------------------------------------------

@Composable
private fun CalendarSectionDescription(
    text: String
) {

    Text(
        text = text,

        color =
            DeskColors.TextSecondary,

        fontSize = 12.sp,

        lineHeight = 18.sp
    )
}


// -------------------------------------------------------------
// Local divider helper
// -------------------------------------------------------------

@Composable
private fun CalendarSectionDivider() {

    HorizontalDivider(
        modifier =
            Modifier.fillMaxWidth(),

        thickness = 1.dp,

        color =
            DeskColors.Border
    )
}