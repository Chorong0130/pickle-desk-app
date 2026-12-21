package com.suin.pickledesk.data

import android.content.Context
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * 전날 밤 22:00 질문(또는 이동 탭 카드)에서 사용자가 입력한
 * "다음 날 출발 시각"을 저장한다.
 *
 * 예전처럼 일정·이동시간으로 출발 시각을 추정하지 않는다.
 * 여기에 저장된 출발 시각에서 정확히 60분을 뺀 시각만 알람으로 잡는다.
 *
 * SharedPreferences 키 이름:
 *  - departureDate : 출발 날짜 "yyyy-MM-dd"
 *  - departureTime : 출발 시각 "HH:mm"
 *  - departMillis  : 출발 시각 epoch millis
 *  - skipped       : 다음 대상 날짜를 건너뛰었는지
 *  - skippedDate   : 건너뛴 날짜 "yyyy-MM-dd"
 */
object NightDeparture {

  private const val PREFS = "pickle_desk_night_departure"

  private const val KEY_DEPARTURE_DATE = "departureDate"
  private const val KEY_DEPARTURE_TIME = "departureTime"
  private const val KEY_DEPART_MILLIS = "departMillis"
  private const val KEY_SKIPPED = "skipped"
  private const val KEY_SKIPPED_DATE = "skippedDate"

  data class Info(
    val departureDate: String = "",
    val departureTime: String = "",
    val departMillis: Long = 0L,
    val skipped: Boolean = false,
    val skippedDate: String = ""
  )

  private fun prefs(context: Context) =
    context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

  fun read(context: Context): Info {
    val p = prefs(context)
    return Info(
      departureDate = p.getString(KEY_DEPARTURE_DATE, "").orEmpty(),
      departureTime = p.getString(KEY_DEPARTURE_TIME, "").orEmpty(),
      departMillis = p.getLong(KEY_DEPART_MILLIS, 0L),
      skipped = p.getBoolean(KEY_SKIPPED, false),
      skippedDate = p.getString(KEY_SKIPPED_DATE, "").orEmpty()
    )
  }

  private fun calendar(now: Long) = Calendar.getInstance().apply {
    timeInMillis = now
  }

  /**
   * 밤 질문의 대상 날짜(자정).
   *
   * 저녁(12시 이후)에는 내일, 자정을 넘긴 이른 새벽(12시 전)에는 오늘이다.
   * 22:00 질문이 늦게 열려도 이미 지나간 아침을 가리키지 않는다.
   */
  fun targetDateMillis(now: Long = System.currentTimeMillis()): Long {
    val cal = calendar(now)
    if (cal.get(Calendar.HOUR_OF_DAY) >= 12) {
      cal.add(Calendar.DAY_OF_YEAR, 1)
    }
    cal.set(Calendar.HOUR_OF_DAY, 0)
    cal.set(Calendar.MINUTE, 0)
    cal.set(Calendar.SECOND, 0)
    cal.set(Calendar.MILLISECOND, 0)
    return cal.timeInMillis
  }

  fun dateKey(millis: Long): String =
    SimpleDateFormat("yyyy-MM-dd", Locale.KOREA).format(Date(millis))

  fun targetDateKey(now: Long = System.currentTimeMillis()): String =
    dateKey(targetDateMillis(now))

  fun dateLabel(millis: Long): String =
    SimpleDateFormat("M/d", Locale.KOREA).format(Date(millis))

  /** 대상 날짜가 오늘이면 "오늘", 내일이면 "내일". */
  fun targetWord(now: Long = System.currentTimeMillis()): String =
    if (targetDateKey(now) == dateKey(now)) "오늘" else "내일"

  fun timeLabel(millis: Long): String =
    SimpleDateFormat("HH:mm", Locale.KOREA).format(Date(millis))

  /** now 다음으로 오는 밤 22:00 (오늘 22:00이 지났으면 내일 22:00). */
  fun nextPromptMillis(now: Long = System.currentTimeMillis()): Long {
    val cal = calendar(now)
    cal.set(Calendar.HOUR_OF_DAY, 22)
    cal.set(Calendar.MINUTE, 0)
    cal.set(Calendar.SECOND, 0)
    cal.set(Calendar.MILLISECOND, 0)
    if (cal.timeInMillis <= now) {
      cal.add(Calendar.DAY_OF_YEAR, 1)
    }
    return cal.timeInMillis
  }

  /** dateMillis 날짜가 하루 건너뛰기로 지정됐는지. */
  fun isSkippedFor(context: Context, dateMillis: Long): Boolean {
    val info = read(context)
    return info.skipped && info.skippedDate == dateKey(dateMillis)
  }

  fun isSkippedForTarget(context: Context, now: Long = System.currentTimeMillis()): Boolean {
    val info = read(context)
    return info.skipped && info.skippedDate == targetDateKey(now)
  }

  /**
   * 사용자가 입력한 출발 시각을 저장하고
   * 출발 60분 전 정확한 시각으로 알람을 잡는다.
   *
   * 이미 지난 시각이면 null.
   */
  fun applyDeparture(
    context: Context,
    departMillis: Long,
    now: Long = System.currentTimeMillis()
  ): WakeAlarmScheduler.State? {
    if (departMillis <= now) return null

    val app = context.applicationContext

    prefs(app).edit()
      .putString(KEY_DEPARTURE_DATE, dateKey(departMillis))
      .putString(KEY_DEPARTURE_TIME, timeLabel(departMillis))
      .putLong(KEY_DEPART_MILLIS, departMillis)
      .putBoolean(KEY_SKIPPED, false)
      .remove(KEY_SKIPPED_DATE)
      .apply()

    NightDeparturePrompt.cancelNotification(app)

    return WakeAlarmScheduler.schedule(
      app,
      departMillis,
      WakeAlarmScheduler.PREPARE_MINUTES
    )
  }

  /**
   * 대상 날짜(내일/오늘) 하루만 건너뛴다.
   *
   * 그 날짜에 잡혀 있던 알람은 취소하고 skippedDate 에 날짜를 남긴다.
   * 다음 날 밤 22:00 질문은 새 대상 날짜로 다시 정상 진행된다.
   */
  fun skipTargetDate(
    context: Context,
    now: Long = System.currentTimeMillis(),
    explicitTargetMillis: Long? = null
  ) {
    val app = context.applicationContext
    val targetKey = dateKey(
      explicitTargetMillis?.takeIf { it > 0L }
        ?: targetDateMillis(now)
    )
    val current = WakeAlarmScheduler.getState(app)

    if (
      current.phase == WakeAlarmScheduler.Phase.SCHEDULED &&
      current.departMillis > 0L &&
      dateKey(current.departMillis) == targetKey
    ) {
      WakeAlarmScheduler.cancel(app)
    }

    prefs(app).edit()
      .putBoolean(KEY_SKIPPED, true)
      .putString(KEY_SKIPPED_DATE, targetKey)
      .remove(KEY_DEPARTURE_DATE)
      .remove(KEY_DEPART_MILLIS)
      .apply()

    NightDeparturePrompt.cancelNotification(app)
  }
}
