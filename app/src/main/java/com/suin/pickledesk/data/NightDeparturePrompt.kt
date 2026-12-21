package com.suin.pickledesk.data

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Build
import android.util.Log
import com.suin.pickledesk.ui.NightDepartureActivity
import kotlinx.coroutines.runBlocking

/**
 * 매일 밤 22:00 "내일 몇 시에 출발하시나요?" 질문 알림을 예약하고 띄운다.
 *
 * 질문 알림을 탭하면 [NightDepartureActivity] 가 열리고,
 * 알림의 "필요 없음" 버튼은 그 날짜 하루만 건너뛴다.
 */
object NightDeparturePrompt {

  const val ACTION_PROMPT =
    "com.suin.pickledesk.nightdeparture.PROMPT"

  const val ACTION_SKIP =
    "com.suin.pickledesk.nightdeparture.SKIP"

  const val EXTRA_TARGET_DATE = "targetDateMillis"

  private const val REQUEST_PROMPT = 731650
  private const val REQUEST_OPEN = 731651
  private const val REQUEST_SKIP = 731652

  private const val NOTIFICATION_ID = 731653
  private const val CHANNEL_ID = "pickle_night_departure_v1"

  private const val PREFS =
    "pickle_desk_night_departure_alarm"

  private const val KEY_SCHEDULED_AT = "promptScheduledAt"

  private const val TAG = "NightDeparturePrompt"

  private fun manager(context: Context): NotificationManager =
    context.applicationContext.getSystemService(
      NotificationManager::class.java
    )

  private fun alarmManager(context: Context): AlarmManager =
    context.applicationContext.getSystemService(
      AlarmManager::class.java
    )

  private fun prefs(context: Context) =
    context.applicationContext.getSharedPreferences(
      PREFS,
      Context.MODE_PRIVATE
    )

  /** 지금 등록된 다음 22:00 질문 예약 시각(없으면 0). */
  fun scheduledAt(context: Context): Long =
    prefs(context).getLong(KEY_SCHEDULED_AT, 0L)

  private fun promptPendingIntent(
    context: Context,
    flags: Int
  ): PendingIntent? {
    val app = context.applicationContext
    val intent = Intent(
      app,
      NightDeparturePromptReceiver::class.java
    ).apply {
      action = ACTION_PROMPT
    }

    return PendingIntent.getBroadcast(
      app,
      REQUEST_PROMPT,
      intent,
      flags or PendingIntent.FLAG_IMMUTABLE
    )
  }

  /**
   * 다음 22:00 질문 알림을 등록한다.
   * 거치대(토스 프론트)에서만 동작한다.
   */
  fun scheduleNext(
    context: Context,
    now: Long = System.currentTimeMillis()
  ): Long {
    val app = context.applicationContext

    if (!DeviceRole.isDocked) return 0L

    val at = NightDeparture.nextPromptMillis(now)
    val pending = promptPendingIntent(
      app,
      PendingIntent.FLAG_UPDATE_CURRENT
    ) ?: return 0L

    val am = alarmManager(app)
    var exact =
      Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
        am.canScheduleExactAlarms()

    if (exact) {
      try {
        am.setExactAndAllowWhileIdle(
          AlarmManager.RTC_WAKEUP,
          at,
          pending
        )
      } catch (_: SecurityException) {
        exact = false
      }
    }

    if (!exact) {
      am.setAndAllowWhileIdle(
        AlarmManager.RTC_WAKEUP,
        at,
        pending
      )
    }

    prefs(app).edit()
      .putLong(KEY_SCHEDULED_AT, at)
      .apply()

    return at
  }

  fun cancel(context: Context) {
    val app = context.applicationContext
    val pending = promptPendingIntent(
      app,
      PendingIntent.FLAG_NO_CREATE
    ) ?: return

    alarmManager(app).cancel(pending)
    pending.cancel()

    prefs(app).edit()
      .putLong(KEY_SCHEDULED_AT, 0L)
      .apply()
  }

  private fun openPendingIntent(
    context: Context,
    targetDateMillis: Long
  ): PendingIntent {
    val app = context.applicationContext
    return PendingIntent.getActivity(
      app,
      REQUEST_OPEN,
      NightDepartureActivity.intent(app, targetDateMillis),
      PendingIntent.FLAG_UPDATE_CURRENT or
        PendingIntent.FLAG_IMMUTABLE
    )
  }

  private fun skipPendingIntent(
    context: Context,
    targetDateMillis: Long
  ): PendingIntent {
    val app = context.applicationContext
    val intent = Intent(
      app,
      NightDeparturePromptReceiver::class.java
    ).apply {
      action = ACTION_SKIP
      putExtra(EXTRA_TARGET_DATE, targetDateMillis)
    }

    return PendingIntent.getBroadcast(
      app,
      REQUEST_SKIP,
      intent,
      PendingIntent.FLAG_UPDATE_CURRENT or
        PendingIntent.FLAG_IMMUTABLE
    )
  }

  private fun createChannel(context: Context) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return

    val nm = manager(context)
    if (nm.getNotificationChannel(CHANNEL_ID) != null) return

    val attrs = AudioAttributes.Builder()
      .setUsage(AudioAttributes.USAGE_NOTIFICATION)
      .setContentType(
        AudioAttributes.CONTENT_TYPE_SONIFICATION
      )
      .build()

    val channel = NotificationChannel(
      CHANNEL_ID,
      "밤 10시 출발 시각 입력",
      NotificationManager.IMPORTANCE_HIGH
    ).apply {
      description =
        "매일 밤 10시에 다음 날 출발 시각을 입력받는 알림"
      lockscreenVisibility =
        Notification.VISIBILITY_PUBLIC
      enableVibration(true)
      setShowBadge(true)
      setSound(
        RingtoneManager.getDefaultUri(
          RingtoneManager.TYPE_NOTIFICATION
        ),
        attrs
      )
    }

    nm.createNotificationChannel(channel)
  }

  /** "내일(M/d) 몇 시에 출발하시나요?" 알림을 띄운다. */
  fun showNotification(
    context: Context,
    now: Long = System.currentTimeMillis()
  ) {
    val app = context.applicationContext

    if (!DeviceRole.isDocked) return

    createChannel(app)

    val targetDate = NightDeparture.targetDateMillis(now)
    val targetKey = NightDeparture.dateKey(targetDate)
    val word = NightDeparture.targetWord(now)
    val label = NightDeparture.dateLabel(targetDate)
    val title = "${word}($label) 몇 시에 출발하시나요?"

    val info = NightDeparture.read(app)
    val text = when {
      info.skipped && info.skippedDate == targetKey ->
        "건너뛴 날이에요. 출발한다면 시각을 다시 입력해 주세요."

      info.departMillis > now &&
        NightDeparture.dateKey(info.departMillis) == targetKey ->
        "지금 ${NightDeparture.timeLabel(info.departMillis)} 출발로 " +
          "설정돼 있어요. 바꾸려면 눌러 주세요."

      else ->
        "출발 시각을 입력하면 1시간 전에 알람으로 깨워 드려요."
    }

    val open = openPendingIntent(app, targetDate)
    val skip = skipPendingIntent(app, targetDate)

    val builder = if (
      Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
    ) {
      Notification.Builder(app, CHANNEL_ID)
    } else {
      Notification.Builder(app)
    }

    builder
      .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
      .setContentTitle(title)
      .setContentText(text)
      .setStyle(
        Notification.BigTextStyle().bigText(text)
      )
      .setCategory(Notification.CATEGORY_REMINDER)
      .setPriority(Notification.PRIORITY_HIGH)
      .setVisibility(Notification.VISIBILITY_PUBLIC)
      .setAutoCancel(true)
      .setContentIntent(open)
      .addAction(
        Notification.Action.Builder(
          android.R.drawable.ic_menu_edit,
          "출발 시각 입력",
          open
        ).build()
      )
      .addAction(
        Notification.Action.Builder(
          android.R.drawable.ic_menu_close_clear_cancel,
          "필요 없음",
          skip
        ).build()
      )

    runCatching {
      manager(app).notify(NOTIFICATION_ID, builder.build())
    }.onFailure {
      Log.w(TAG, "출발 시각 입력 알림 표시 실패", it)
    }
  }

  fun cancelNotification(context: Context) {
    runCatching {
      manager(context.applicationContext)
        .cancel(NOTIFICATION_ID)
    }
  }
}

/**
 * 매일 밤 22:00 질문 알람을 받아 알림을 띄우고 다음 날 22:00 을 다시 예약한다.
 * 알림의 "필요 없음"을 누르면 그 대상 날짜 하루만 건너뛴다.
 */
class NightDeparturePromptReceiver : BroadcastReceiver() {

  override fun onReceive(
    context: Context,
    intent: Intent
  ) {
    val app = context.applicationContext

    when (intent.action) {
      NightDeparturePrompt.ACTION_PROMPT -> {
        if (
          DeviceRole.isDocked &&
          WakeAlarmScheduler.isEnabled(app)
        ) {
          NightDeparturePrompt.showNotification(app)
          NightDeparturePrompt.scheduleNext(app)
        } else {
          NightDeparturePrompt.cancel(app)
        }
      }

      NightDeparturePrompt.ACTION_SKIP -> {
        val target = intent.getLongExtra(
          NightDeparturePrompt.EXTRA_TARGET_DATE,
          0L
        ).takeIf { it > 0L }

        val pending = goAsync()

        // 건너뛰기도 서버(wakeAlarm.skippedDate)에 즉시 올려
        // 다른 기기가 같은 날짜의 알람을 다시 잡지 않게 한다.
        Thread {
          try {
            NightDeparture.skipTargetDate(
              app,
              System.currentTimeMillis(),
              target
            )

            val info = NightDeparture.read(app)
            val prefs = Prefs(app)
            val result = runBlocking {
              WakeAlarmSync.push(
                app,
                prefs,
                info,
                app.packageName
              )
            }

            if (result is WakeAlarmSync.Result.Success) {
              NightDeparture.markSynced(app, result.info)
            }
          } catch (t: Throwable) {
            Log.w("NightDeparturePrompt", "건너뛰기 서버 동기화 실패", t)
          } finally {
            pending.finish()
          }
        }.start()
      }
    }
  }
}
