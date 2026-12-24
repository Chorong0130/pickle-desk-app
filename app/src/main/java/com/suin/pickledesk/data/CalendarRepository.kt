package com.suin.pickledesk.data

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract
import android.provider.CalendarContract.Calendars
import android.provider.CalendarContract.Events
import android.provider.CalendarContract.Instances
import android.util.Log
import com.suin.pickledesk.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone


data class CalendarOption(
    val id: Long,
    val name: String,
    val primary: Boolean
)


data class CalendarEvent(
    val id: Long,
    val title: String,
    val beginMillis: Long,
    val endMillis: Long,
    val allDay: Boolean,
    val calendarName: String,
    val notes: String,
    val location: String = ""
)


data class CalendarSnapshot(
    val permissionGranted: Boolean = false,
    val events: List<CalendarEvent> = emptyList(),
    val calendars: List<CalendarOption> = emptyList(),
    val loadedAt: Long = 0L,
    val error: String? = null
)


// 일정 탭에서는 Google 공휴일 구독·절기·법정기념일 캘린더 이벤트를
// 표시하지 않는다. 제목이 아니라 캘린더 표시 이름으로 판별한다.
internal fun isHolidayCalendarName(name: String): Boolean {

    val normalized =
        name.trim().lowercase(Locale.ROOT)

    return normalized.contains("holiday") ||
        normalized.contains("휴일") ||
        normalized.contains("공휴일") ||
        normalized.contains("절기") ||
        normalized.contains("기념일")
}


class CalendarRepository(context: Context) {

    private companion object {

        const val TAG = "CalendarRepository"

        const val LOCAL_ACCOUNT_NAME = "Pickle Desk"

        const val LOCAL_CALENDAR_NAME = "pickle_desk_local"

        const val LOCAL_CALENDAR_COLOR = 0xFF4285F4.toInt()

        val deviceSyncScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val deviceSyncMutex = Mutex()
    }


    private val appContext =
        context.applicationContext

    private val resolver =
        appContext.contentResolver


    // ---------------------------------------------------------
    // Internal calendar information
    // ---------------------------------------------------------

    private data class CalendarEntry(
        val id: Long,
        val name: String,
        val primary: Boolean,
        val visible: Boolean,
        val accessLevel: Int
    ) {

        val writable: Boolean
            get() = accessLevel >=
                Calendars.CAL_ACCESS_CONTRIBUTOR

        fun toOption(): CalendarOption {

            return CalendarOption(
                id = id,
                name = name,
                primary = primary
            )
        }
    }


    // ---------------------------------------------------------
    // Calendar permissions
    // ---------------------------------------------------------

    fun hasPermission(): Boolean {

        val canRead =
            appContext.checkSelfPermission(
                Manifest.permission.READ_CALENDAR
            ) == PackageManager.PERMISSION_GRANTED

        val canWrite =
            appContext.checkSelfPermission(
                Manifest.permission.WRITE_CALENDAR
            ) == PackageManager.PERMISSION_GRANTED

        return canRead && canWrite
    }


    // ---------------------------------------------------------
    // Public calendar loading API
    // ---------------------------------------------------------

    suspend fun load(
        daysAhead: Int = 30
    ): CalendarSnapshot = withContext(Dispatchers.IO) {

        if (!hasPermission()) {

            return@withContext CalendarSnapshot(
                permissionGranted = false
            )
        }

        try {

            val now =
                System.currentTimeMillis()

            val endCalendar =
                Calendar.getInstance().apply {

                    timeInMillis = now

                    add(
                        Calendar.DAY_OF_YEAR,
                        daysAhead.coerceAtLeast(0)
                    )
                }

            val endMillis =
                endCalendar.timeInMillis

            val calendarEntries =
                queryCalendars()

            val calendarNames =
                calendarEntries.associate {
                    it.id to it.name
                }

            // Only writable calendars are exposed as event
            // creation targets. Read-only calendars can still
            // contribute events to the schedule.
            val calendarOptions =
                calendarEntries
                    .filter { it.writable }
                    .map { it.toOption() }

            val events = if (
                endMillis > now
            ) {

                queryEvents(
                    beginMillis = now,
                    endMillis = endMillis,
                    calendarNames = calendarNames
                )

            } else {

                emptyList()
            }

            val snapshot = CalendarSnapshot(
                permissionGranted = true,

                events = events,

                calendars = calendarOptions,

                loadedAt =
                    System.currentTimeMillis(),

                error = null
            )

            // Only the mobile device publishes its local calendar.
            if (!DeviceRole.isDocked && snapshot.permissionGranted &&
                snapshot.events.isNotEmpty()) {
                deviceSyncScope.launch {
                    deviceSyncMutex.withLock {
                        DeviceCalendarSync.push(Prefs(appContext), snapshot)
                    }
                }
            }
            snapshot

        } catch (e: CancellationException) {

            throw e

        } catch (e: SecurityException) {

            Log.w(
                TAG,
                "Calendar permission denied",
                e
            )

            CalendarSnapshot(
                permissionGranted = false,

                loadedAt =
                    System.currentTimeMillis()
            )

        } catch (e: Exception) {

            Log.w(
                TAG,
                "Calendar loading failed",
                e
            )

            CalendarSnapshot(
                permissionGranted =
                    hasPermission(),

                loadedAt =
                    System.currentTimeMillis(),

                error = appContext.getString(
                    R.string.calendar_load_failed
                )
            )
        }
    }


    // ---------------------------------------------------------
    // Public calendar event insertion API
    // ---------------------------------------------------------

    suspend fun addEvent(
        title: String,
        beginMillis: Long,
        endMillis: Long,
        allDay: Boolean,
        notes: String,
        calendarId: Long?
    ): Long? = withContext(Dispatchers.IO) {

        if (
            !hasPermission() ||
            title.isBlank()
        ) {

            return@withContext null
        }

        try {

            val targetCalendarId =
                resolveWritableCalendar(
                    requestedId = calendarId
                )

            if (targetCalendarId == null) {

                Log.w(
                    TAG,
                    "No writable calendar available"
                )

                return@withContext null
            }

            val normalizedBegin: Long

            val normalizedEnd: Long

            val eventTimeZone: String

            if (allDay) {

                // Android CalendarProvider requires all-day
                // event timestamps to represent UTC midnight.
                normalizedBegin =
                    localDateToUtcMidnight(
                        beginMillis
                    )

                val candidateEnd =
                    localDateToUtcMidnight(
                        endMillis
                    )

                // DTEND is exclusive for all-day events.
                normalizedEnd = if (
                    candidateEnd > normalizedBegin
                ) {

                    candidateEnd

                } else {

                    nextUtcMidnight(
                        normalizedBegin
                    )
                }

                eventTimeZone = "UTC"

            } else {

                if (endMillis <= beginMillis) {

                    return@withContext null
                }

                normalizedBegin =
                    beginMillis

                normalizedEnd =
                    endMillis

                eventTimeZone =
                    TimeZone.getDefault().id
            }

            val values = ContentValues().apply {

                put(
                    Events.CALENDAR_ID,
                    targetCalendarId
                )

                put(
                    Events.TITLE,
                    title.trim()
                )

                put(
                    Events.DTSTART,
                    normalizedBegin
                )

                put(
                    Events.DTEND,
                    normalizedEnd
                )

                put(
                    Events.ALL_DAY,
                    if (allDay) 1 else 0
                )

                put(
                    Events.EVENT_TIMEZONE,
                    eventTimeZone
                )

                put(
                    Events.EVENT_END_TIMEZONE,
                    eventTimeZone
                )

                put(
                    Events.DESCRIPTION,
                    notes.trim()
                )

                put(
                    Events.STATUS,
                    Events.STATUS_CONFIRMED
                )
            }

            // Insert into the actual Android CalendarProvider.
            // This is not an app-local copy of the event.
            val insertedUri =
                resolver.insert(
                    Events.CONTENT_URI,
                    values
                )

            if (insertedUri == null) {

                Log.w(
                    TAG,
                    "CalendarProvider returned a null URI"
                )

                return@withContext null
            }

            val eventId =
                ContentUris.parseId(
                    insertedUri
                )

            if (eventId < 0L) {

                Log.w(
                    TAG,
                    "Invalid inserted event ID"
                )

                return@withContext null
            }

            Log.d(
                TAG,
                "Calendar event inserted: id=$eventId"
            )

            eventId

        } catch (e: CancellationException) {

            throw e

        } catch (e: SecurityException) {

            Log.w(
                TAG,
                "Calendar event insertion denied",
                e
            )

            null

        } catch (e: Exception) {

            Log.w(
                TAG,
                "Calendar event insertion failed",
                e
            )

            null
        }
    }


    // ---------------------------------------------------------
    // Public calendar event deletion API
    // ---------------------------------------------------------

    suspend fun deleteEvent(
        eventId: Long
    ): Boolean = withContext(Dispatchers.IO) {

        if (
            !hasPermission() ||
            eventId < 0L
        ) {

            return@withContext false
        }

        try {

            val deletedRows =
                resolver.delete(
                    Events.CONTENT_URI,

                    "${Events._ID} = ?",

                    arrayOf(
                        eventId.toString()
                    )
                )

            Log.d(
                TAG,
                "Deleted calendar event rows: $deletedRows"
            )

            deletedRows > 0

        } catch (e: CancellationException) {

            throw e

        } catch (e: SecurityException) {

            Log.w(
                TAG,
                "Calendar event deletion denied",
                e
            )

            false

        } catch (e: Exception) {

            Log.w(
                TAG,
                "Calendar event deletion failed",
                e
            )

            false
        }
    }


    // ---------------------------------------------------------
    // CalendarProvider calendar query
    //
    // Called only from public APIs running on Dispatchers.IO.
    // ---------------------------------------------------------

    private fun queryCalendars(): List<CalendarEntry> {

        val projection = arrayOf(
            Calendars._ID,
            Calendars.CALENDAR_DISPLAY_NAME,
            Calendars.IS_PRIMARY,
            Calendars.VISIBLE,
            Calendars.CALENDAR_ACCESS_LEVEL
        )

        val result =
            mutableListOf<CalendarEntry>()

        val cursor = resolver.query(
            Calendars.CONTENT_URI,

            projection,

            null,

            null,

            null
        ) ?: throw IllegalStateException(
            "CalendarProvider returned no calendar cursor"
        )

        cursor.use {

            val idIndex =
                it.getColumnIndexOrThrow(
                    Calendars._ID
                )

            val nameIndex =
                it.getColumnIndexOrThrow(
                    Calendars.CALENDAR_DISPLAY_NAME
                )

            val primaryIndex =
                it.getColumnIndexOrThrow(
                    Calendars.IS_PRIMARY
                )

            val visibleIndex =
                it.getColumnIndexOrThrow(
                    Calendars.VISIBLE
                )

            val accessIndex =
                it.getColumnIndexOrThrow(
                    Calendars.CALENDAR_ACCESS_LEVEL
                )

            while (it.moveToNext()) {

                val name =
                    it.getString(nameIndex)
                        .orEmpty()
                        .ifBlank {
                            appContext.getString(
                                R.string.calendar_unnamed
                            )
                        }

                result.add(
                    CalendarEntry(
                        id =
                            it.getLong(idIndex),

                        name =
                            name,

                        primary =
                            it.getInt(primaryIndex) == 1,

                        visible =
                            it.getInt(visibleIndex) == 1,

                        accessLevel =
                            it.getInt(accessIndex)
                    )
                )
            }
        }

        return result.sortedWith(
            compareByDescending<CalendarEntry> {
                it.visible
            }.thenByDescending {
                it.primary
            }.thenBy {
                it.name
            }.thenBy {
                it.id
            }
        )
    }


    // ---------------------------------------------------------
    // CalendarProvider event instances query
    //
    // Instances includes expanded recurring events.
    // ---------------------------------------------------------

    private fun queryEvents(
        beginMillis: Long,
        endMillis: Long,
        calendarNames: Map<Long, String>
    ): List<CalendarEvent> {

        val uriBuilder =
            Instances.CONTENT_URI.buildUpon()

        ContentUris.appendId(
            uriBuilder,
            beginMillis
        )

        ContentUris.appendId(
            uriBuilder,
            endMillis
        )

        val uri =
            uriBuilder.build()

        val projection = arrayOf(
            Instances.EVENT_ID,
            Instances.TITLE,
            Instances.BEGIN,
            Instances.END,
            Instances.ALL_DAY,
            Instances.CALENDAR_ID,
            Instances.DESCRIPTION,
            Instances.EVENT_LOCATION
        )

        val selection =
            "${CalendarContract.Events.DELETED} = 0"

        val result =
            mutableListOf<CalendarEvent>()

        val cursor = resolver.query(
            uri,

            projection,

            selection,

            null,

            "${Instances.BEGIN} ASC"
        ) ?: throw IllegalStateException(
            "CalendarProvider returned no event cursor"
        )

        cursor.use {

            val eventIdIndex =
                it.getColumnIndexOrThrow(
                    Instances.EVENT_ID
                )

            val titleIndex =
                it.getColumnIndexOrThrow(
                    Instances.TITLE
                )

            val beginIndex =
                it.getColumnIndexOrThrow(
                    Instances.BEGIN
                )

            val endIndex =
                it.getColumnIndexOrThrow(
                    Instances.END
                )

            val allDayIndex =
                it.getColumnIndexOrThrow(
                    Instances.ALL_DAY
                )

            val calendarIdIndex =
                it.getColumnIndexOrThrow(
                    Instances.CALENDAR_ID
                )

            val notesIndex =
                it.getColumnIndexOrThrow(
                    Instances.DESCRIPTION
                )

            val locationIndex =
                it.getColumnIndexOrThrow(
                    Instances.EVENT_LOCATION
                )

            while (it.moveToNext()) {

                val eventBegin =
                    it.getLong(beginIndex)

                val eventEnd =
                    it.getLong(endIndex)

                val allDay =
                    it.getInt(allDayIndex) == 1

                val sortBegin = if (allDay) {

                    utcDateToLocalMidnight(
                        eventBegin
                    )

                } else {

                    eventBegin
                }

                val sortEnd = if (allDay) {

                    utcDateToLocalMidnight(
                        eventEnd
                    )

                } else {

                    eventEnd
                }

                // Include ongoing events and upcoming events.
                // Exclude events outside the requested interval.
                if (
                    sortEnd <= beginMillis ||
                    sortBegin >= endMillis
                ) {

                    continue
                }

                val calendarId =
                    it.getLong(
                        calendarIdIndex
                    )

                val calendarName =
                    calendarNames[calendarId]
                        ?: appContext.getString(
                            R.string.calendar_unnamed
                        )

                // 휴일·절기 캘린더 이벤트는 결과에 넣지 않는다.
                if (isHolidayCalendarName(calendarName)) {

                    continue
                }

                result.add(
                    CalendarEvent(
                        id =
                            it.getLong(eventIdIndex),

                        title =
                            it.getString(titleIndex)
                                .orEmpty()
                                .ifBlank {
                                    appContext.getString(
                                        R.string.calendar_untitled
                                    )
                                },

                        beginMillis =
                            eventBegin,

                        endMillis =
                            eventEnd,

                        allDay =
                            allDay,

                        calendarName =
                            calendarName,

                        notes =
                            it.getString(notesIndex)
                                .orEmpty(),

                        location =
                            it.getString(locationIndex)
                                .orEmpty()
                    )
                )
            }
        }

        return result.sortedBy {
            it.beginMillis
        }
    }


    // ---------------------------------------------------------
    // Resolve event creation target
    // ---------------------------------------------------------

    private fun resolveWritableCalendar(
        requestedId: Long?
    ): Long? {

        val calendars =
            queryCalendars()

        if (requestedId != null) {

            val requested =
                calendars.firstOrNull {

                    it.id == requestedId &&
                        it.writable
                }

            if (requested == null) {

                Log.w(
                    TAG,
                    "Requested calendar is unavailable " +
                        "or read-only: $requestedId"
                )
            }

            return requested?.id
        }

        val writableCalendars =
            calendars.filter {
                it.writable
            }

        // Priority:
        // 1. Writable primary calendar.
        // 2. First writable calendar, visible calendars first.
        // 3. Create a local calendar when none exists.
        val primary =
            writableCalendars.firstOrNull {
                it.primary
            }

        if (primary != null) {

            return primary.id
        }

        val firstWritable =
            writableCalendars.firstOrNull()

        if (firstWritable != null) {

            return firstWritable.id
        }

        if (calendars.isEmpty()) {

            return createLocalCalendar()
        }

        return null
    }


    // ---------------------------------------------------------
    // Create an Android local calendar
    //
    // Used on devices without an existing calendar account.
    // ---------------------------------------------------------

    private fun createLocalCalendar(): Long? {

        return try {

            val values =
                ContentValues().apply {

                    put(
                        Calendars.ACCOUNT_NAME,
                        LOCAL_ACCOUNT_NAME
                    )

                    put(
                        Calendars.ACCOUNT_TYPE,
                        CalendarContract.ACCOUNT_TYPE_LOCAL
                    )

                    put(
                        Calendars.NAME,
                        LOCAL_CALENDAR_NAME
                    )

                    put(
                        Calendars.CALENDAR_DISPLAY_NAME,
                        appContext.getString(
                            R.string.calendar_local_name
                        )
                    )

                    put(
                        Calendars.CALENDAR_COLOR,
                        LOCAL_CALENDAR_COLOR
                    )

                    put(
                        Calendars.CALENDAR_ACCESS_LEVEL,
                        Calendars.CAL_ACCESS_OWNER
                    )

                    put(
                        Calendars.OWNER_ACCOUNT,
                        LOCAL_ACCOUNT_NAME
                    )

                    put(
                        Calendars.VISIBLE,
                        1
                    )

                    put(
                        Calendars.SYNC_EVENTS,
                        1
                    )

                    put(
                        Calendars.CALENDAR_TIME_ZONE,
                        TimeZone.getDefault().id
                    )
                }

            val uri =
                Calendars.CONTENT_URI
                    .buildUpon()
                    .appendQueryParameter(
                        CalendarContract.CALLER_IS_SYNCADAPTER,
                        "true"
                    )
                    .appendQueryParameter(
                        Calendars.ACCOUNT_NAME,
                        LOCAL_ACCOUNT_NAME
                    )
                    .appendQueryParameter(
                        Calendars.ACCOUNT_TYPE,
                        CalendarContract.ACCOUNT_TYPE_LOCAL
                    )
                    .build()

            val insertedUri =
                resolver.insert(
                    uri,
                    values
                )

            if (insertedUri == null) {

                Log.w(
                    TAG,
                    "Unable to create local calendar"
                )

                return null
            }

            val calendarId =
                ContentUris.parseId(
                    insertedUri
                )

            Log.d(
                TAG,
                "Local calendar created: id=$calendarId"
            )

            calendarId.takeIf {
                it >= 0L
            }

        } catch (e: CancellationException) {

            throw e

        } catch (e: SecurityException) {

            Log.w(
                TAG,
                "Local calendar creation denied",
                e
            )

            null

        } catch (e: Exception) {

            Log.w(
                TAG,
                "Local calendar creation failed",
                e
            )

            null
        }
    }


    // ---------------------------------------------------------
    // All-day event date normalization
    // ---------------------------------------------------------

    private fun localDateToUtcMidnight(
        millis: Long
    ): Long {

        val localCalendar =
            Calendar.getInstance(
                TimeZone.getDefault()
            ).apply {

                timeInMillis = millis
            }

        val utcCalendar =
            Calendar.getInstance(
                TimeZone.getTimeZone("UTC")
            ).apply {

                clear()

                set(
                    localCalendar.get(Calendar.YEAR),

                    localCalendar.get(Calendar.MONTH),

                    localCalendar.get(Calendar.DAY_OF_MONTH),

                    0,

                    0,

                    0
                )

                set(
                    Calendar.MILLISECOND,
                    0
                )
            }

        return utcCalendar.timeInMillis
    }


    private fun utcDateToLocalMidnight(
        millis: Long
    ): Long {

        val utcCalendar =
            Calendar.getInstance(
                TimeZone.getTimeZone("UTC")
            ).apply {

                timeInMillis = millis
            }

        val localCalendar =
            Calendar.getInstance(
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
            }

        return localCalendar.timeInMillis
    }


    private fun nextUtcMidnight(
        millis: Long
    ): Long {

        return Calendar.getInstance(
            TimeZone.getTimeZone("UTC")
        ).apply {

            timeInMillis = millis

            add(
                Calendar.DAY_OF_MONTH,
                1
            )

        }.timeInMillis
    }
}