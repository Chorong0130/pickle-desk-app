package com.suin.pickledesk.data

import android.Manifest
import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.IBinder
import androidx.core.content.ContextCompat
import com.suin.pickledesk.MainActivity
import kotlinx.coroutines.*

class CctvAlertService : Service() {
    companion object {
        private const val WATCH = "pickle_cctv_watch"
        private const val ALERT = "pickle_cctv_alert"
        fun allowed(context: Context): Boolean = Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        fun sync(context: Context, prefs: Prefs) {
            val intent = Intent(context, CctvAlertService::class.java)
            if (prefs.cctvAlertEnabled && allowed(context)) ContextCompat.startForegroundService(context, intent)
            else context.stopService(intent)
        }
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var job: Job? = null
    private lateinit var prefs: Prefs
    private lateinit var manager: NotificationManager
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(NotificationChannel(WATCH, "관제탑 알림 확인", NotificationManager.IMPORTANCE_LOW))
            manager.createNotificationChannel(NotificationChannel(ALERT, "CCTV 움직임 감지", NotificationManager.IMPORTANCE_HIGH).apply {
                enableVibration(true)
                setSound(android.media.RingtoneManager.getDefaultUri(android.media.RingtoneManager.TYPE_NOTIFICATION),
                    android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_NOTIFICATION).build())
            })
        }
    }
    private fun openMonitor(): PendingIntent = PendingIntent.getActivity(this, 731801,
        Intent(this, MainActivity::class.java).putExtra("openTab", "MONITOR").addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    @Suppress("DEPRECATION")
    private fun notification(channel: String, title: String, message: String, ongoing: Boolean): Notification {
        val builder = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, channel) else Notification.Builder(this)
        builder.setSmallIcon(android.R.drawable.ic_dialog_info).setContentTitle(title).setContentText(message)
            .setContentIntent(openMonitor()).setOngoing(ongoing).setAutoCancel(!ongoing)
        if (Build.VERSION.SDK_INT < 26 && !ongoing) builder.setDefaults(Notification.DEFAULT_SOUND or Notification.DEFAULT_VIBRATE).setPriority(Notification.PRIORITY_HIGH)
        return builder.build()
    }
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(731802, notification(WATCH, "관제탑", "CCTV 감지 알림 확인 중", true))
        if (!prefs.cctvAlertEnabled || !allowed(this)) { stopSelf(); return START_NOT_STICKY }
        if (job?.isActive != true) job = scope.launch {
            val api = HomeControlApi(prefs)
            if (prefs.cctvAlertLastSeen.isBlank()) prefs.cctvAlertLastSeen = serverIso(System.currentTimeMillis())
            while (isActive && prefs.cctvAlertEnabled && allowed(this@CctvAlertService)) {
                try {
                    val since = parseServerTime(prefs.cctvAlertLastSeen)
                    val response = api.session().events(since)
                    val events = response.optJSONArray("events")
                    val times = (0 until (events?.length() ?: 0)).mapNotNull { i ->
                        events?.optJSONObject(i)?.optString("timestamp")?.let(::parseServerTime)?.takeIf { it > since }
                    }
                    if (times.isNotEmpty()) {
                        manager.notify(731803, notification(ALERT, "관제탑 · 움직임 감지", if (response.optBoolean("hasMore")) "새 감지 기록 ${times.size}건 이상" else "새 감지 기록 ${times.size}건", false))
                        prefs.cctvAlertLastSeen = serverIso(times.maxOrNull()!!)
                    }
                    // The endpoint returns newest-first and only supports since.
                    // Do not advance to serverTime: a concurrent event could be missed.

                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { android.util.Log.w("CctvAlertService", "Event polling failed", e) }
                delay(30_000L)
            }
            stopSelf()
        }
        return START_STICKY
    }
    override fun onDestroy() { scope.cancel(); super.onDestroy() }
}
