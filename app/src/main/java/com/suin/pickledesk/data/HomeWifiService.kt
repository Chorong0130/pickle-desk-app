package com.suin.pickledesk.data

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import com.suin.pickledesk.MainActivity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URL
import kotlin.coroutines.coroutineContext

/** 폰에서만 Wi-Fi 연결 변화를 구독한다. 연결 해제로 외출을 보고하지 않는다. */
class HomeWifiService : Service() {

  companion object {
    private const val TAG = "HomeWifiService"
    private const val CHANNEL_ID = "home_wifi"
    private const val NOTIFICATION_ID = 731645
    private const val HEALTH_TIMEOUT_MS = 1_800

    fun start(context: Context) {
      if (DeviceRole.isDocked) return

      try {
        val intent = Intent(context, HomeWifiService::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
          context.startForegroundService(intent)
        } else {
          context.startService(intent)
        }
      } catch (e: Exception) {
        Log.w(TAG, "서비스 시작 실패: ${e.javaClass.simpleName}")
      }
    }
  }

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  private val changes = Channel<Network>(Channel.CONFLATED)
  private var manager: ConnectivityManager? = null

  private val callback = object : ConnectivityManager.NetworkCallback() {
    override fun onAvailable(network: Network) {
      changes.trySend(network)
    }

    override fun onCapabilitiesChanged(
      network: Network,
      capabilities: NetworkCapabilities
    ) {
      if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
        changes.trySend(network)
      }
    }
  }

  override fun onCreate() {
    super.onCreate()
    if (DeviceRole.isDocked) {
      stopSelf()
      return
    }

    try {
      startForeground(NOTIFICATION_ID, notification())
      val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
      val request = NetworkRequest.Builder()
        .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
        .build()

      // 등록 시 이미 연결된 Wi-Fi도 onAvailable로 즉시 전달된다.
      cm.registerNetworkCallback(request, callback)
      manager = cm
      scope.launch {
        var lastSuccess: Network? = null
        var completedAt = 0L
        // 단일 소비자로 직렬화하고 검사 도중 바뀐 네트워크는 다음에 처리한다.
        for (network in changes) {
          try {
            if (network == lastSuccess &&
              SystemClock.elapsedRealtime() - completedAt < 3_000L
            ) continue

            val prefs = Prefs(applicationContext)
            if (prefs.apiToken.isBlank() || !isWifi(cm, network)) continue
            if (reportIfHome(cm, network, prefs)) {
              lastSuccess = network
              completedAt = SystemClock.elapsedRealtime()
            }
          } catch (e: CancellationException) {
            throw e
          } catch (e: Exception) {
            Log.w(TAG, "귀가 보고 실패: ${e.javaClass.simpleName}")
          }
        }
      }
    } catch (e: Exception) {
      Log.w(TAG, "Wi-Fi 감시 시작 실패: ${e.javaClass.simpleName}")
      stopSelf()
    }
  }

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    if (DeviceRole.isDocked || manager == null) {
      stopSelf(startId)
      return START_NOT_STICKY
    }
    return START_STICKY
  }

  private fun isWifi(cm: ConnectivityManager, network: Network): Boolean =
    cm.getNetworkCapabilities(network)
      ?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true

  private suspend fun reportIfHome(
    cm: ConnectivityManager,
    network: Network,
    prefs: Prefs
  ): Boolean {
    val editor = StatusEditor(prefs)
    var home = false
    for (base in Prefs.LAN_SERVER_URLS) {
      coroutineContext.ensureActive()
      if (!isWifi(cm, network)) return false
      if (!healthy(network, base)) continue
      home = true
      coroutineContext.ensureActive()
      try {
        editor.reportHome(base, network)
        return true
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        Log.w(TAG, "LAN 보고 실패: ${e.javaClass.simpleName}")
      }
    }

    // 외부에서도 열리는 터널은 귀가 판정에 사용하지 않는다.
    if (!isWifi(cm, network)) return false
    if (!home && !matchesHomeSsid()) return false
    val remote = try {
      ServerResolver.resolveHttps(prefs).baseUrl
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      ServerResolver.currentBase(prefs).takeIf {
        it.startsWith("https://", ignoreCase = true)
      } ?: throw e
    }
    coroutineContext.ensureActive()
    if (!isWifi(cm, network)) return false
    editor.reportHome(remote, null)
    return true
  }

  @Suppress("DEPRECATION")
  private fun matchesHomeSsid(): Boolean {
    val expected = Prefs.HOME_SSID
    if (expected.isBlank() ||
      checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) !=
        PackageManager.PERMISSION_GRANTED
    ) return false

    return try {
      val wifi = applicationContext.getSystemService(Context.WIFI_SERVICE)
        as? WifiManager ?: return false
      val ssid = wifi.connectionInfo?.ssid?.removeSurrounding("\"")
        ?: return false
      ssid.isNotBlank() &&
        !ssid.equals("<unknown ssid>", ignoreCase = true) &&
        ssid != "0x" &&
        ssid == expected
    } catch (e: Exception) {
      Log.d(TAG, "SSID 확인 실패: ${e.javaClass.simpleName}")
      false
    }
  }

  private fun healthy(network: Network, base: String): Boolean {
    return try {
      val url = URL(ServerResolver.apiUrl(base, "/health"))
      val connection = network.openConnection(url, Proxy.NO_PROXY) as HttpURLConnection
      try {
        connection.requestMethod = "GET"
        connection.connectTimeout = HEALTH_TIMEOUT_MS
        connection.readTimeout = HEALTH_TIMEOUT_MS
        connection.instanceFollowRedirects = false
        connection.useCaches = false
        connection.responseCode == HttpURLConnection.HTTP_OK
      } finally {
        connection.disconnect()
      }
    } catch (e: Exception) {
      Log.d(TAG, "LAN 확인 실패: ${e.javaClass.simpleName}")
      false
    }
  }

  @Suppress("DEPRECATION")
  private fun notification(): Notification {
    val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      val channel = NotificationChannel(
        CHANNEL_ID,
        "집 Wi-Fi 감지",
        NotificationManager.IMPORTANCE_LOW
      ).apply {
        setSound(null, null)
        enableVibration(false)
        setShowBadge(false)
      }
      val notifications = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
      notifications.createNotificationChannel(channel)
      Notification.Builder(this, CHANNEL_ID)
    } else {
      Notification.Builder(this).setPriority(Notification.PRIORITY_LOW)
    }

    val open = PendingIntent.getActivity(
      this,
      NOTIFICATION_ID,
      Intent(this, MainActivity::class.java),
      PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )
    return builder
      .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
      .setContentTitle("피클 관제탑")
      .setContentText("집 Wi-Fi에 연결되면 귀가 상태를 알려요")
      .setContentIntent(open)
      .setOnlyAlertOnce(true)
      .setOngoing(true)
      .setShowWhen(false)
      .build()
  }

  override fun onBind(intent: Intent?): IBinder? = null

  override fun onDestroy() {
    scope.cancel()
    changes.close()
    try {
      manager?.unregisterNetworkCallback(callback)
    } catch (e: Exception) {
      Log.w(TAG, "Wi-Fi 콜백 해제 실패: ${e.javaClass.simpleName}")
    }
    manager = null
    super.onDestroy()
  }
}
