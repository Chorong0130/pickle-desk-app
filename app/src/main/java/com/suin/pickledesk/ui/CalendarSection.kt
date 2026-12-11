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
import com.suin.pickledesk.data.ScheduleItem
import java.text.ParsePosition
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone


private const val MAX_VISIBLE_SCHEDULE_ITEMS = 8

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
    val remote: ScheduleItem? = null
)


private data class ParsedRemoteDate(
    val millis: Long,
    val allDay: Boolean
)


private data class RemoteDatePattern(
    val pattern: String,
    val allDay: Boolean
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
    onEditRemote: (ScheduleItem) -> Unit = {}
) {

    var addDialogVisible by remember {

        mutableStateOf(false)
    }

    val mergedItems = remember(
        remoteItems,
        calendar.events,
        calendar.permissionGranted
    ) {

        mergeScheduleItems(
            remoteItems = remoteItems,
            calendar = calendar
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
    calendar: CalendarSnapshot
): List<ScheduleDisplayItem> {

    val result =
        mutableListOf<ScheduleDisplayItem>()


    // ---------------------------------------------------------
    // Remote status.json schedule items
    // ---------------------------------------------------------

    remoteItems.forEach { item ->

        val parsedDate =
            parseRemoteScheduleDate(
                item.date
            )

        result.add(
            ScheduleDisplayItem(
                beginMillis =
                    parsedDate?.millis,

                allDay =
                    parsedDate?.allDay ?: false,

                title =
                    item.title,

                subtitle =
                    item.sub,

                deviceEvent =
                    false,

                fallbackDate =
                    item.date,

                remote =
                    item
            )
        )
    }


    // ---------------------------------------------------------
    // Android CalendarProvider events
    // ---------------------------------------------------------

    if (calendar.permissionGranted) {

        calendar.events.forEach { event ->

            // All-day CalendarProvider values use UTC midnight.
            // Preserve the original civil date when displaying
            // or sorting them in the device's local timezone.
            val displayBegin = if (
                event.allDay
            ) {

                calendarUtcDateToLocalMidnight(
                    event.beginMillis
                )

            } else {

                event.beginMillis
            }

            result.add(
                ScheduleDisplayItem(
                    beginMillis =
                        displayBegin,

                    allDay =
                        event.allDay,

                    title =
                        event.title,

                    subtitle =
                        event.calendarName,

                    deviceEvent =
                        true
                )
            )
        }
    }


    // Unparseable remote dates remain visible instead of
    // being discarded or assigned an invented timestamp.
    // They are sorted after all successfully parsed events.
    return result.sortedWith(
        compareBy<ScheduleDisplayItem> {

            it.beginMillis ?: Long.MAX_VALUE

        }.thenBy {

            if (it.allDay) 0 else 1
        }
    ).take(
        MAX_VISIBLE_SCHEDULE_ITEMS
    )
}


// -------------------------------------------------------------
// Remote schedule date parsing
// -------------------------------------------------------------

private fun parseRemoteScheduleDate(
    rawDate: String
): ParsedRemoteDate? {

    val normalized =
        rawDate.trim()

    if (normalized.isBlank()) {

        return null
    }

    val supportedPatterns = listOf(

        RemoteDatePattern(
            "yyyy-MM-dd'T'HH:mm:ss.SSSXXX",
            false
        ),

        RemoteDatePattern(
            "yyyy-MM-dd'T'HH:mm:ssXXX",
            false
        ),

        RemoteDatePattern(
            "yyyy-MM-dd'T'HH:mmXXX",
            false
        ),

        RemoteDatePattern(
            "yyyy-MM-dd'T'HH:mm:ss.SSS",
            false
        ),

        RemoteDatePattern(
            "yyyy-MM-dd'T'HH:mm:ss",
            false
        ),

        RemoteDatePattern(
            "yyyy-MM-dd'T'HH:mm",
            false
        ),

        RemoteDatePattern(
            "yyyy-MM-dd HH:mm:ss",
            false
        ),

        RemoteDatePattern(
            "yyyy-MM-dd HH:mm",
            false
        ),

        RemoteDatePattern(
            "yyyy.MM.dd HH:mm",
            false
        ),

        RemoteDatePattern(
            "yyyy/MM/dd HH:mm",
            false
        ),

        RemoteDatePattern(
            "yyyy-MM-dd",
            true
        ),

        RemoteDatePattern(
            "yyyy.MM.dd",
            true
        ),

        RemoteDatePattern(
            "yyyy/MM/dd",
            true
        )
    )

    supportedPatterns.forEach { option ->

        val parsed =
            parseCalendarDateStrict(
                value = normalized,

                pattern = option.pattern
            )

        if (parsed != null) {

            return ParsedRemoteDate(
                millis = parsed,

                allDay = option.allDay
            )
        }
    }

    return null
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