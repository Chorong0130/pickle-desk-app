package com.suin.pickledesk.ui

import android.app.Activity
import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.suin.pickledesk.data.Prefs
import com.suin.pickledesk.data.WakeAlarmScheduler
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

internal fun nightMinutes(text: String): Int? {
    if (!text.matches(Regex("[0-9]{2}:[0-9]{2}"))) return null
    val hour = text.substring(0, 2).toInt()
    val minute = text.substring(3, 5).toInt()
    return if (hour in 0..23 && minute in 0..59) hour * 60 + minute else null
}

internal fun deskClock(time: Long, pattern: String = "HH:mm"): String =
    SimpleDateFormat(pattern, Locale.KOREA).format(Date(time))

@Composable
fun NightModeHost(activity: Activity, prefs: Prefs, content: @Composable (Boolean) -> Unit) {
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    var alarm by remember { mutableStateOf(WakeAlarmScheduler.getState(activity)) }
    var elapsed by remember { mutableStateOf(SystemClock.elapsedRealtime()) }
    var awakeUntil by remember { mutableStateOf(0L) }
    LaunchedEffect(activity) {
        while (true) {
            now = System.currentTimeMillis()
            elapsed = SystemClock.elapsedRealtime()
            alarm = WakeAlarmScheduler.getState(activity)
            delay(250L)
        }
    }
    val calendar = Calendar.getInstance().apply { timeInMillis = now }
    val minute = calendar.get(Calendar.HOUR_OF_DAY) * 60 + calendar.get(Calendar.MINUTE)
    val start = nightMinutes(prefs.nightModeStart) ?: 1410
    val end = nightMinutes(prefs.nightModeEnd) ?: 360
    val inRange = if (start < end) minute in start until end else if (start > end) minute >= start || minute < end else false
    val sleep = prefs.nightModeEnabled && inRange && !alarm.ringing && elapsed >= awakeUntil
    val brightness = if (alarm.ringing) 1f else if (sleep) (prefs.nightModeBrightness.toFloatOrNull()?.takeIf { it.isFinite() } ?: .02f).coerceIn(.01f, 1f) else -1f
    SideEffect {
        if (activity.window.attributes.screenBrightness != brightness) {
            activity.window.attributes = activity.window.attributes.apply { screenBrightness = brightness }
        }
    }
    DisposableEffect(activity) {
        onDispose { activity.window.attributes = activity.window.attributes.apply { screenBrightness = -1f } }
    }
    Box(Modifier.fillMaxSize()) {
        content(sleep)
        if (sleep) Box(Modifier.fillMaxSize().background(Color(0xFF05070A)).clickable { awakeUntil = SystemClock.elapsedRealtime() + 30_000L }, contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(deskClock(now), fontSize = 76.sp, color = Color(0xFF535D68))
                Text(if (alarm.scheduled) "알람 ${deskClock(alarm.triggerMillis)}" else "알람 없음", color = Color(0xFF535D68), fontSize = 20.sp)
                Text("화면을 터치하면 30초 동안 일반 화면으로 복귀합니다.", color = Color(0xFF424B55), fontSize = 12.sp)
            }
        }
    }
}
