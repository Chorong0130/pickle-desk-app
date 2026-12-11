package com.suin.pickledesk.data

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import com.suin.pickledesk.ui.WakeAlarmActivity
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 자동 기상 알람 수신기.
 *
 * 알람 발생, 부팅 후 예약 복원, 정확한 알람 권한 변경을 받는다.
 * 실제 소리와 진동은 [WakeAlarmService] 가 맡고,
 * 알람 화면은 전체화면 알림으로 [WakeAlarmActivity] 를 띄운다.
 */
class WakeAlarmReceiver : BroadcastReceiver() {

  override fun onReceive(
    context: Context,
    intent: Intent
  ) {
    val app = context.applicationContext

    when (intent.action) {
      Intent.ACTION_BOOT_COMPLETED -> {
        WakeAlarmScheduler.restore(app)

        // 부팅 직후 가장 가까운 일정 기준으로 다시 계산한다.
        WakeAlarmPlanner.rescheduleAsync(app)
      }

      AlarmManager
        .ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED -> {
        WakeAlarmPlanner.rescheduleAsync(app)
      }

      WakeAlarmScheduler.ACTION_FIRE -> {
        val departMillis = intent.getLongExtra(
          WakeAlarmScheduler.EXTRA_DEPART,
          0L
        )
        val triggerMillis = intent.getLongExtra(
          WakeAlarmScheduler.EXTRA_TRIGGER,
          0L
        )

        val state = WakeAlarmScheduler.markRinging(
          app,
          departMillis,
          triggerMillis
        ) ?: return

        if (!WakeAlarmService.start(app)) {
          WakeAlarmNotifications
            .showFallback(app, state)
        }

        // 다음 일정의 알람을 미리 잡아 둔다.
        WakeAlarmPlanner.rescheduleAsync(app)
      }

      WakeAlarmScheduler.ACTION_DISMISS -> {
        if (matchesCurrentAlarm(app, intent)) {
          WakeAlarmScheduler.dismiss(app)
        }
      }

      WakeAlarmScheduler.ACTION_SNOOZE -> {
        if (matchesCurrentAlarm(app, intent)) {
          WakeAlarmScheduler.snooze(app)
        }
      }
    }
  }

  private fun matchesCurrentAlarm(
    context: Context,
    intent: Intent
  ): Boolean {
    val current = WakeAlarmScheduler.getState(context)

    val departMillis = intent.getLongExtra(
      WakeAlarmScheduler.EXTRA_DEPART,
      0L
    )
    val triggerMillis = intent.getLongExtra(
      WakeAlarmScheduler.EXTRA_TRIGGER,
      0L
    )

    return current.ringing &&
      current.departMillis == departMillis &&
      current.triggerMillis == triggerMillis
  }
}

/**
 * 알람음과 진동을 Activity 생명주기와 독립적으로 유지하는
 * 포그라운드 서비스.
 */
class WakeAlarmService : Service() {

  companion object {

    private const val TAG = "WakeAlarmService"

    fun start(context: Context): Boolean {
      val app = context.applicationContext
      val intent = Intent(
        app,
        WakeAlarmService::class.java
      )

      return try {
        if (
          Build.VERSION.SDK_INT >=
          Build.VERSION_CODES.O
        ) {
          app.startForegroundService(intent)
        } else {
          app.startService(intent)
        }

        true
      } catch (e: RuntimeException) {
        Log.w(TAG, "알람 서비스 시작 제한", e)
        false
      }
    }
  }

  private val handler =
    Handler(Looper.getMainLooper())

  private var player: MediaPlayer? = null

  private var vibrator: Vibrator? = null

  private var wakeLock: PowerManager.WakeLock? = null

  private var activeTriggerMillis = 0L

  private var activeDepartMillis = 0L

  override fun onBind(intent: Intent?): IBinder? = null

  override fun onStartCommand(
    intent: Intent?,
    flags: Int,
    startId: Int
  ): Int {
    val state = WakeAlarmScheduler.getState(this)

    if (!state.ringing) {
      stopSelf()
      return START_NOT_STICKY
    }

    if (
      activeTriggerMillis == state.triggerMillis &&
      activeDepartMillis == state.departMillis
    ) {
      return START_STICKY
    }

    stopAlarmOutput()

    try {
      val notification = WakeAlarmNotifications.build(
        context = this,
        state = state,
        fallbackSound = false
      )

      startForeground(
        WakeAlarmNotifications.FOREGROUND_ID,
        notification
      )

      WakeAlarmNotifications.cancelFallback(this)
    } catch (e: RuntimeException) {
      Log.e(TAG, "포그라운드 서비스 시작 실패", e)

      WakeAlarmNotifications.showFallback(this, state)
      stopSelf()

      return START_NOT_STICKY
    }

    activeTriggerMillis = state.triggerMillis
    activeDepartMillis = state.departMillis

    acquireWakeLock()
    startAlarmSound()
    startVibration()

    return START_STICKY
  }

  @Suppress("WakelockTimeout")
  private fun acquireWakeLock() {
    runCatching {
      val manager = getSystemService(
        Context.POWER_SERVICE
      ) as PowerManager

      wakeLock = manager.newWakeLock(
        PowerManager.PARTIAL_WAKE_LOCK,
        "$packageName:WakeAlarm"
      ).apply {
        setReferenceCounted(false)
        acquire()
      }
    }.onFailure {
      Log.w(TAG, "WakeLock 획득 실패", it)
    }
  }

  /**
   * 시스템 기본 알람음을 STREAM_ALARM 으로
   * 반복 재생한다.
   */
  private fun startAlarmSound() {
    val uri = runCatching {
      RingtoneManager.getActualDefaultRingtoneUri(
        this,
        RingtoneManager.TYPE_ALARM
      )
    }.getOrNull()

    if (uri == null) {
      Log.w(TAG, "기본 알람음이 없음")
      return
    }

    val mediaPlayer = MediaPlayer()
    player = mediaPlayer

    try {
      mediaPlayer.setAudioAttributes(
        alarmAudioAttributes()
      )
      mediaPlayer.setDataSource(this, uri)
      mediaPlayer.isLooping = true
      mediaPlayer.setVolume(1.0f, 1.0f)
      mediaPlayer.setOnPreparedListener {
        if (player === it) {
          runCatching { it.start() }
            .onFailure { releasePlayer() }
        }
      }
      mediaPlayer.setOnErrorListener { failed, _, _ ->
        if (player === failed) {
          releasePlayer()
        }

        true
      }
      mediaPlayer.prepareAsync()
    } catch (e: Exception) {
      Log.w(TAG, "기본 알람음 재생 실패", e)
      releasePlayer()
    }
  }

  @Suppress("DEPRECATION")
  private fun startVibration() {
    runCatching {
      vibrator = if (
        Build.VERSION.SDK_INT >=
        Build.VERSION_CODES.S
      ) {
        getSystemService(
          VibratorManager::class.java
        ).defaultVibrator
      } else {
        getSystemService(
          Context.VIBRATOR_SERVICE
        ) as Vibrator
      }

      val deviceVibrator = vibrator ?: return

      if (!deviceVibrator.hasVibrator()) {
        return
      }

      val pattern = longArrayOf(
        0L, 700L, 300L, 700L, 1_000L
      )

      if (
        Build.VERSION.SDK_INT >=
        Build.VERSION_CODES.O
      ) {
        deviceVibrator.vibrate(
          VibrationEffect.createWaveform(
            pattern,
            0
          ),
          alarmAudioAttributes()
        )
      } else {
        deviceVibrator.vibrate(
          pattern,
          0,
          alarmAudioAttributes()
        )
      }
    }.onFailure {
      Log.w(TAG, "진동 시작 실패", it)
    }
  }

  private fun releasePlayer() {
    val current = player
    player = null
    runCatching { current?.release() }
  }

  private fun stopAlarmOutput() {
    handler.removeCallbacksAndMessages(null)
    releasePlayer()

    runCatching { vibrator?.cancel() }
    vibrator = null

    runCatching {
      wakeLock?.let {
        if (it.isHeld) {
          it.release()
        }
      }
    }
    wakeLock = null

    activeTriggerMillis = 0L
    activeDepartMillis = 0L
  }

  override fun onDestroy() {
    stopAlarmOutput()

    stopForeground(STOP_FOREGROUND_REMOVE)

    super.onDestroy()
  }
}

/**
 * 전체화면 알림과 알림창의
 * 끄기/다시 울리기 버튼을 관리한다.
 */
internal object WakeAlarmNotifications {

  const val FOREGROUND_ID = 731643

  private const val FALLBACK_ID = 731644

  private const val CHANNEL_ID =
    "pickle_wake_alarm_v1"

  private const val FALLBACK_CHANNEL_ID =
    "pickle_wake_alarm_fallback_v1"

  private const val SCREEN_REQUEST = 731645
  private const val DISMISS_REQUEST = 731646
  private const val SNOOZE_REQUEST = 731647

  private const val TAG = "WakeAlarmNotifications"

  private fun manager(
    context: Context
  ): NotificationManager {
    return context.getSystemService(
      NotificationManager::class.java
    )
  }

  private fun createChannels(context: Context) {
    if (
      Build.VERSION.SDK_INT <
      Build.VERSION_CODES.O
    ) {
      return
    }

    // 서비스가 직접 소리와 진동을 내므로
    // 알람 채널 자체에는 소리를 넣지 않는다.
    val channel = NotificationChannel(
      CHANNEL_ID,
      "자동 기상 알람",
      NotificationManager.IMPORTANCE_HIGH
    ).apply {
      description = "출발 권장 시각 기반 자동 기상 알람"
      lockscreenVisibility =
        Notification.VISIBILITY_PUBLIC
      setSound(null, null)
      enableVibration(false)
      setShowBadge(false)
    }

    // 서비스를 띄우지 못하는 기기를 위한
    // 알림 자체의 소리·진동.
    val fallbackChannel = NotificationChannel(
      FALLBACK_CHANNEL_ID,
      "자동 기상 알람 (대체)",
      NotificationManager.IMPORTANCE_HIGH
    ).apply {
      description = "서비스 실행 제한 시 대체 기상 알림"
      lockscreenVisibility =
        Notification.VISIBILITY_PUBLIC
      setSound(
        RingtoneManager.getDefaultUri(
          RingtoneManager.TYPE_ALARM
        ),
        alarmAudioAttributes()
      )
      enableVibration(true)
      vibrationPattern = longArrayOf(
        0L, 700L, 300L, 700L, 1_000L
      )
      setShowBadge(false)
    }

    manager(context).createNotificationChannel(channel)
    manager(context)
      .createNotificationChannel(fallbackChannel)
  }

  @Suppress("DEPRECATION")
  fun build(
    context: Context,
    state: WakeAlarmScheduler.State,
    fallbackSound: Boolean
  ): Notification {
    createChannels(context)

    val channelId = if (fallbackSound) {
      FALLBACK_CHANNEL_ID
    } else {
      CHANNEL_ID
    }

    val screenIntent = Intent(
      context,
      WakeAlarmActivity::class.java
    ).apply {
      flags = Intent.FLAG_ACTIVITY_NEW_TASK or
        Intent.FLAG_ACTIVITY_CLEAR_TOP or
        Intent.FLAG_ACTIVITY_SINGLE_TOP
      putExtra(
        WakeAlarmScheduler.EXTRA_DEPART,
        state.departMillis
      )
      putExtra(
        WakeAlarmScheduler.EXTRA_TRIGGER,
        state.triggerMillis
      )
    }

    val screenPending = PendingIntent.getActivity(
      context,
      SCREEN_REQUEST,
      screenIntent,
      PendingIntent.FLAG_UPDATE_CURRENT or
        PendingIntent.FLAG_IMMUTABLE
    )

    val dismissPending = actionIntent(
      context,
      state,
      WakeAlarmScheduler.ACTION_DISMISS,
      DISMISS_REQUEST
    )

    val snoozePending = actionIntent(
      context,
      state,
      WakeAlarmScheduler.ACTION_SNOOZE,
      SNOOZE_REQUEST
    )

    val departureTime = SimpleDateFormat(
      "HH:mm",
      Locale.KOREA
    ).format(Date(state.departMillis))

    val builder = if (
      Build.VERSION.SDK_INT >=
      Build.VERSION_CODES.O
    ) {
      Notification.Builder(context, channelId)
    } else {
      Notification.Builder(context)
    }

    builder
      .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
      .setContentTitle("기상할 시간이야")
      .setContentText("출발 권장 시각 $departureTime")
      .setCategory(Notification.CATEGORY_ALARM)
      .setPriority(Notification.PRIORITY_MAX)
      .setVisibility(Notification.VISIBILITY_PUBLIC)
      .setOngoing(true)
      .setAutoCancel(false)
      .setOnlyAlertOnce(true)
      .setShowWhen(true)
      .setWhen(state.triggerMillis)
      .setContentIntent(screenPending)
      .setFullScreenIntent(screenPending, true)
      .addAction(
        Notification.Action.Builder(
          android.R.drawable
            .ic_menu_close_clear_cancel,
          "알람 끄기",
          dismissPending
        ).build()
      )
      .addAction(
        Notification.Action.Builder(
          android.R.drawable.ic_popup_reminder,
          "10분 뒤 다시",
          snoozePending
        ).build()
      )

    if (
      Build.VERSION.SDK_INT >=
      Build.VERSION_CODES.S
    ) {
      builder.setForegroundServiceBehavior(
        Notification
          .FOREGROUND_SERVICE_IMMEDIATE
      )
    }

    if (
      fallbackSound &&
      Build.VERSION.SDK_INT <
      Build.VERSION_CODES.O
    ) {
      builder.setSound(
        RingtoneManager.getDefaultUri(
          RingtoneManager.TYPE_ALARM
        ),
        alarmAudioAttributes()
      )
      builder.setVibrate(
        longArrayOf(0L, 700L, 300L, 700L, 1_000L)
      )
    }

    return builder.build().apply {
      if (fallbackSound) {
        flags = flags or Notification.FLAG_INSISTENT
      }
    }
  }

  private fun actionIntent(
    context: Context,
    state: WakeAlarmScheduler.State,
    actionName: String,
    requestCode: Int
  ): PendingIntent {
    val intent = Intent(
      context,
      WakeAlarmReceiver::class.java
    ).apply {
      action = actionName
      putExtra(
        WakeAlarmScheduler.EXTRA_DEPART,
        state.departMillis
      )
      putExtra(
        WakeAlarmScheduler.EXTRA_TRIGGER,
        state.triggerMillis
      )
    }

    return PendingIntent.getBroadcast(
      context,
      requestCode,
      intent,
      PendingIntent.FLAG_UPDATE_CURRENT or
        PendingIntent.FLAG_IMMUTABLE
    )
  }

  fun showFallback(
    context: Context,
    state: WakeAlarmScheduler.State
  ) {
    runCatching {
      manager(context).notify(
        FALLBACK_ID,
        build(
          context = context,
          state = state,
          fallbackSound = true
        )
      )
    }.onFailure {
      Log.e(TAG, "대체 알림 표시 실패", it)
    }
  }

  fun cancelFallback(context: Context) {
    manager(context).cancel(FALLBACK_ID)
  }

  fun cancel(context: Context) {
    manager(context).cancel(FOREGROUND_ID)
    manager(context).cancel(FALLBACK_ID)
  }
}

private fun alarmAudioAttributes(): AudioAttributes {
  return AudioAttributes.Builder()
    .setLegacyStreamType(AudioManager.STREAM_ALARM)
    .setUsage(AudioAttributes.USAGE_ALARM)
    .setContentType(
      AudioAttributes.CONTENT_TYPE_SONIFICATION
    )
    .build()
}
