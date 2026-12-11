package com.suin.pickledesk.data

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Build
import com.suin.pickledesk.ui.WakeAlarmActivity
import java.util.Calendar

/**
 * 출발 권장 시각 기반 자동 기상 알람.
 *
 * chatgpt.com(2026-12-11)에서 받은 초안을 이 앱에 맞춰 옮긴 구현이다.
 *
 * - 출발 권장 시각에서 준비시간(60분)을 뺀 뒤 30분 단위로 내림한다.
 *   07:42 출발 -> 06:42 -> 06:30
 * - AlarmManager.setAlarmClock() 과 고정 PendingIntent 로 알람을 1건만 유지한다.
 *   일정이 바뀌면 같은 자리를 덮어쓰므로 중복이 쌓이지 않는다.
 * - 정확한 알람 권한이 없으면 setAndAllowWhileIdle 로 대체 등록한다.
 */
object WakeAlarmScheduler {

  const val REQUEST_CODE = 731642

  const val ACTION_FIRE =
    "com.suin.pickledesk.wakealarm.FIRE"

  const val ACTION_DISMISS =
    "com.suin.pickledesk.wakealarm.DISMISS"

  const val ACTION_SNOOZE =
    "com.suin.pickledesk.wakealarm.SNOOZE"

  const val EXTRA_TRIGGER = "triggerMillis"
  const val EXTRA_DEPART = "departMillis"

  private const val PREFS =
    "pickle_desk_wake_alarm"

  private const val KEY_ENABLED = "enabled"
  private const val KEY_DEPART = "depart"
  private const val KEY_TRIGGER = "trigger"
  private const val KEY_PHASE = "phase"
  private const val KEY_FALLBACK = "fallback"
  private const val KEY_SNOOZED = "snoozed"

  private const val KEY_PREP_MINUTES = "prep_minutes"

  const val PREPARE_MINUTES = 60
  const val ROUND_MINUTES = 30
  const val SNOOZE_MINUTES = 10

  private const val MINUTE_MS = 60_000L

  enum class Phase {
    NONE,
    SCHEDULED,
    RINGING,
    DISMISSED
  }

  data class State(
    val departMillis: Long = 0L,
    val triggerMillis: Long = 0L,
    val phase: Phase = Phase.NONE,
    val fallback: Boolean = false,
    val snoozed: Boolean = false,
    val prepMinutes: Int = PREPARE_MINUTES
  ) {
    val scheduled: Boolean
      get() = phase == Phase.SCHEDULED

    val ringing: Boolean
      get() = phase == Phase.RINGING
  }

  internal fun preferences(
    context: Context
  ): SharedPreferences {
    return context.applicationContext
      .getSharedPreferences(
        PREFS,
        Context.MODE_PRIVATE
      )
  }

  /** 자동 기상 알람 사용 여부(기본 켜짐). */
  fun isEnabled(context: Context): Boolean {
    return preferences(context)
      .getBoolean(KEY_ENABLED, true)
  }

  fun setEnabled(
    context: Context,
    enabled: Boolean
  ) {
    preferences(context).edit()
      .putBoolean(KEY_ENABLED, enabled)
      .apply()

    if (!enabled) {
      cancel(context)
    }
  }

  /**
   * 출발 권장 시각에서 60분을 빼고
   * 30분 단위로 내림한다.
   *
   * 07:42 -> 06:42 -> 06:30
   * 08:00 -> 07:00 -> 07:00
   */
  fun calculateWakeMillis(
    departMillis: Long,
    prepMinutes: Int = PREPARE_MINUTES
  ): Long {
    require(departMillis > 0L)
    require(prepMinutes in 1..240)

    return Calendar.getInstance().apply {
      timeInMillis =
        departMillis -
          prepMinutes * MINUTE_MS

      val minute = get(Calendar.MINUTE)

      set(
        Calendar.MINUTE,
        (minute / ROUND_MINUTES) *
          ROUND_MINUTES
      )

      set(Calendar.SECOND, 0)
      set(Calendar.MILLISECOND, 0)
    }.timeInMillis
  }

  fun canScheduleExactAlarms(
    context: Context
  ): Boolean {
    val manager = alarmManager(context)

    return if (
      Build.VERSION.SDK_INT >=
        Build.VERSION_CODES.S
    ) {
      manager.canScheduleExactAlarms()
    } else {
      true
    }
  }

  @Synchronized
  fun getState(context: Context): State {
    val prefs = preferences(context)

    val phase = runCatching {
      Phase.valueOf(
        prefs.getString(
          KEY_PHASE,
          Phase.NONE.name
        ) ?: Phase.NONE.name
      )
    }.getOrDefault(Phase.NONE)

    return State(
      departMillis =
        prefs.getLong(KEY_DEPART, 0L),
      triggerMillis =
        prefs.getLong(KEY_TRIGGER, 0L),
      phase = phase,
      fallback =
        prefs.getBoolean(KEY_FALLBACK, false),
      snoozed =
        prefs.getBoolean(KEY_SNOOZED, false),
      prepMinutes = prefs.getInt(
        KEY_PREP_MINUTES,
        PREPARE_MINUTES
      ).coerceIn(1, 240)
    )
  }

  /**
   * 기존 앱에서 호출하는 공개 진입점.
   *
   * WakeAlarmScheduler.schedule(context, departMillis)
   *
   * 같은 출발 시각을 반복 전달하더라도
   * 중복 예약하거나 스누즈를 덮어쓰지 않는다.
   */
  @Synchronized
  fun schedule(
    context: Context,
    departMillis: Long,
    prepMinutes: Int = PREPARE_MINUTES
  ): State {
    require(prepMinutes in 1..240)

    val app = context.applicationContext
    val current = getState(app)

    if (departMillis <= 0L) {
      cancel(app)
      return State()
    }

    if (
      current.departMillis == departMillis &&
      current.prepMinutes == prepMinutes
    ) {
      when (current.phase) {
        // 이미 울렸거나 끈 일정은 다시 잡지 않는다.
        Phase.RINGING,
        Phase.DISMISSED -> return current

        Phase.SCHEDULED -> {
          // 정확한 알람 권한 상태가 바뀐 경우에만
          // 같은 예약 시각으로 다시 등록한다.
          val exact =
            canScheduleExactAlarms(app)

          if (current.fallback == !exact) {
            // APK 재설치 등으로 OS 알람 예약이 유실됐을 수 있으므로 재등록한다.
            return register(app, current)
          }

          return register(app, current)
        }

        Phase.NONE -> Unit
      }
    }

    if (
      departMillis <= System.currentTimeMillis()
    ) {
      cancel(app)
      return State()
    }

    cancelOperation(app)
    stopPresentation(app)

    val state = State(
      departMillis = departMillis,
      triggerMillis =
        calculateWakeMillis(
          departMillis,
          prepMinutes
        ),
      phase = Phase.SCHEDULED,
      prepMinutes = prepMinutes
    )

    return register(app, state)
  }

  /** 예약과 현재 울리는 알람을 모두 제거한다. */
  @Synchronized
  fun cancel(context: Context) {
    val app = context.applicationContext

    cancelOperation(app)
    saveState(app, State())
    stopPresentation(app)
  }

  /**
   * 현재 기상 알람을 종료한다.
   *
   * 같은 출발 일정이 다시 전달되어도
   * 이미 끈 알람은 재등록하지 않는다.
   */
  @Synchronized
  fun dismiss(context: Context): State {
    val app = context.applicationContext
    val current = getState(app)

    if (current.phase == Phase.NONE) {
      return current
    }

    cancelOperation(app)

    val next = current.copy(
      phase = Phase.DISMISSED
    )

    saveState(app, next)
    stopPresentation(app)

    return next
  }

  /**
   * 현재 시각으로부터 10분 뒤에 다시 울린다.
   * 스누즈에는 30분 내림 규칙을 적용하지 않는다.
   */
  @Synchronized
  fun snooze(context: Context): State {
    val app = context.applicationContext
    val current = getState(app)

    if (!current.ringing) {
      return current
    }

    val next = current.copy(
      triggerMillis =
        System.currentTimeMillis() +
          SNOOZE_MINUTES * MINUTE_MS,
      phase = Phase.SCHEDULED,
      snoozed = true
    )

    val registered = register(app, next)

    stopPresentation(app)

    return registered
  }

  /**
   * 재부팅 전에 저장된 예약을 복원한다.
   * 일정 조회와 출발 시각 재계산은 하지 않는다.
   */
  @Synchronized
  fun restore(context: Context): State {
    val app = context.applicationContext
    val current = getState(app)

    if (
      current.phase != Phase.SCHEDULED &&
      current.phase != Phase.RINGING
    ) {
      return current
    }

    if (current.triggerMillis <= 0L) {
      cancel(app)
      return State()
    }

    return register(
      app,
      current.copy(
        phase = Phase.SCHEDULED
      )
    )
  }

  /**
   * 만료된 PendingIntent 나 이전 일정의 Broadcast 가
   * 알람을 울리지 않도록 검증한다.
   */
  @Synchronized
  internal fun markRinging(
    context: Context,
    departMillis: Long,
    triggerMillis: Long
  ): State? {
    val current = getState(context)

    if (
      !current.scheduled ||
      current.departMillis != departMillis ||
      current.triggerMillis != triggerMillis
    ) {
      return null
    }

    val next = current.copy(
      phase = Phase.RINGING
    )

    saveState(context, next)

    return next
  }

  private fun register(
    context: Context,
    state: State
  ): State {
    val manager = alarmManager(context)

    val operation = alarmPendingIntent(
      context,
      state,
      PendingIntent.FLAG_UPDATE_CURRENT
    ) ?: return state

    // 이미 지난 예약을 복원하는 경우 즉시 울린다.
    val actualTrigger = maxOf(
      state.triggerMillis,
      System.currentTimeMillis() + 1_000L
    )

    var fallback =
      !canScheduleExactAlarms(context)

    if (!fallback) {
      try {
        manager.setAlarmClock(
          AlarmManager.AlarmClockInfo(
            actualTrigger,
            showPendingIntent(context)
          ),
          operation
        )
      } catch (_: SecurityException) {
        fallback = true
      }
    }

    if (fallback) {
      manager.setAndAllowWhileIdle(
        AlarmManager.RTC_WAKEUP,
        actualTrigger,
        operation
      )
    }

    val registered = state.copy(
      phase = Phase.SCHEDULED,
      fallback = fallback
    )

    saveState(context, registered)

    return registered
  }

  private fun alarmManager(
    context: Context
  ): AlarmManager {
    return context.getSystemService(
      AlarmManager::class.java
    )
  }

  private fun alarmPendingIntent(
    context: Context,
    state: State,
    flags: Int
  ): PendingIntent? {
    val intent = Intent(
      context,
      WakeAlarmReceiver::class.java
    ).apply {
      action = ACTION_FIRE
      putExtra(EXTRA_DEPART, state.departMillis)
      putExtra(EXTRA_TRIGGER, state.triggerMillis)
    }

    return PendingIntent.getBroadcast(
      context,
      REQUEST_CODE,
      intent,
      flags or PendingIntent.FLAG_IMMUTABLE
    )
  }

  private fun showPendingIntent(
    context: Context
  ): PendingIntent {
    val intent =
      context.packageManager
        .getLaunchIntentForPackage(
          context.packageName
        )
        ?: Intent(
          context,
          WakeAlarmActivity::class.java
        )

    return PendingIntent.getActivity(
      context,
      REQUEST_CODE + 1,
      intent,
      PendingIntent.FLAG_UPDATE_CURRENT or
        PendingIntent.FLAG_IMMUTABLE
    )
  }

  private fun cancelOperation(context: Context) {
    val pending = alarmPendingIntent(
      context,
      State(),
      PendingIntent.FLAG_NO_CREATE
    ) ?: return

    alarmManager(context).cancel(pending)
    pending.cancel()
  }

  private fun stopPresentation(context: Context) {
    context.stopService(
      Intent(
        context,
        WakeAlarmService::class.java
      )
    )

    WakeAlarmNotifications.cancel(context)
  }

  private fun saveState(
    context: Context,
    state: State
  ) {
    preferences(context).edit()
      .putLong(KEY_DEPART, state.departMillis)
      .putLong(KEY_TRIGGER, state.triggerMillis)
      .putString(KEY_PHASE, state.phase.name)
      .putBoolean(KEY_FALLBACK, state.fallback)
      .putBoolean(KEY_SNOOZED, state.snoozed)
      .putInt(
        KEY_PREP_MINUTES,
        state.prepMinutes
      )
      .commit()
  }
}
