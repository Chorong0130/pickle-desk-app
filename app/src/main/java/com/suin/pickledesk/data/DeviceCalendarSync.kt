package com.suin.pickledesk.data

import android.os.Build
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.ParsePosition
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

private fun deviceCalendarFormatter(pattern: String) =
    SimpleDateFormat(pattern, Locale.US).apply {
        timeZone = TimeZone.getTimeZone("Asia/Seoul")
        isLenient = false
    }

internal fun parseDeviceCalendarMillis(value: String): Long? {
    for (pattern in listOf(
        "yyyy-MM-dd'T'HH:mm:ss.SSSXXX",
        "yyyy-MM-dd'T'HH:mm:ssXXX",
        "yyyy-MM-dd'T'HH:mmXXX"
    )) {
        val position = ParsePosition(0)
        val date = deviceCalendarFormatter(pattern).parse(value, position)
        if (date != null && position.index == value.length &&
            position.errorIndex < 0) {
            return date.time
        }
    }
    return null
}

object DeviceCalendarSync {

    suspend fun push(
        prefs: Prefs,
        snapshot: CalendarSnapshot
    ): Boolean = withContext(Dispatchers.IO) {
        try {
            val token = prefs.apiToken.trim()
            val base = prefs.resolvedBaseUrl?.trim().orEmpty().trimEnd('/')
            if (token.isBlank() || base.isBlank()) {
                return@withContext false
            }

            val formatter = deviceCalendarFormatter(
                "yyyy-MM-dd'T'HH:mm:ss.SSSXXX"
            )
            val items = JSONArray()
            snapshot.events.take(200).forEach { event ->
                items.put(JSONObject().apply {
                    put("key", "${event.id}@${event.beginMillis}")
                    put("title", event.title)
                    put("begin", formatter.format(Date(event.beginMillis)))
                    put("end", formatter.format(Date(event.endMillis)))
                    put("allDay", event.allDay)
                    put("calendarName", event.calendarName)
                    put("notes", event.notes)
                })
            }
            val body = JSONObject().apply {
                put("device", Build.MODEL)
                put("items", items)
            }.toString().toByteArray(Charsets.UTF_8)

            val connection = URL("$base/api/calendar/device")
                .openConnection() as HttpURLConnection
            try {
                connection.requestMethod = "POST"
                connection.connectTimeout = 8_000
                connection.readTimeout = 8_000
                connection.useCaches = false
                connection.instanceFollowRedirects = false
                connection.doOutput = true
                connection.setRequestProperty("Authorization", "Bearer $token")
                connection.setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                connection.setRequestProperty("Accept", "application/json")
                connection.setFixedLengthStreamingMode(body.size)
                connection.outputStream.use { it.write(body) }
                connection.responseCode in 200..299
            } finally {
                connection.disconnect()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
    }
}
