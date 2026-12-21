package com.suin.pickledesk.data

import android.content.Context
import org.json.JSONObject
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
 * v1.3.1부터는 서버(status.json의 wakeAlarm.departure*)와 동기화한다.
 *  - 로컬 저장은 즉시 반영되는 캐시이고, pendingSync 가 true 인 동안은
 *    로컬 값이 서버보다 우선한다(아직 서버에 올리지 못한 변경).
 *  - 서버 값(wakeAlarm.departureDate/departureTime/departMillis/skippedDate)이
 *    더 최신(updatedAtMillis)이면 로컬 캐시로 복사해 온다.
 *
 * SharedPreferences 키 이름:
 *  - departureDate : 출발 날짜 "yyyy-MM-dd"
 *  - departureTime : 출발 시각 "HH:mm"
 *  - departMillis  : 출발 시각 epoch millis
 *  - skipped       : 다음 대상 날짜를 건너뛰었는지
 *  - skippedDate   : 건너뛴 날짜 "yyyy-MM-dd"
 *  - pendingSync   : 로컬 변경을 아직 서버에 올리지 못했는지
 *  - updatedAtMillis : 마지막으로 서버가 확인해 준 상태의 epoch millis
 */
object NightDeparture {

  private const val PREFS = "pickle_desk_night_departure"

  private const val KEY_DEPARTURE_DATE = "departureDate"
  private const val KEY_DEPARTURE_TIME = "departureTime"
  private const val KEY_DEPART_MILLIS = "departMillis"
  private const val KEY_SKIPPED = "skipped"
  private const val KEY_SKIPPED_DATE = "skippedDate"
  private const val KEY_PENDING_SYNC = "pendingSync"
  private const val KEY_UPDATED_AT_MILLIS = "updatedAtMillis"

  data class Info(
    val departureDate: String = "",
    val departureTime: String = "",
    val departMillis: Long = 0L,
    val skipped: Boolean = false,
    val skippedDate: String = "",
    val pendingSync: Boolean = false,
    val updatedAtMillis: Long = 0L
  ) {
    val hasDeparture: Boolean
      get() = departMillis > 0L && departureDate.isNotBlank()

    val hasState: Boolean
      get() = hasDeparture || skippedDate.isNotBlank()
  }

  private fun prefs(context: Context) =
    context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

  fun read(context: Context): Info {
    val p = prefs(context)
    return Info(
      departureDate = p.getString(KEY_DEPARTURE_DATE, "").orEmpty(),
      departureTime = p.getString(KEY_DEPARTURE_TIME, "").orEmpty(),
      departMillis = p.getLong(KEY_DEPART_MILLIS, 0L),
      skipped = p.getBoolean(KEY_SKIPPED, false),
      skippedDate = p.getString(KEY_SKIPPED_DATE, "").orEmpty(),
      pendingSync = p.getBoolean(KEY_PENDING_SYNC, false),
      updatedAtMillis = p.getLong(KEY_UPDATED_AT_MILLIS, 0L)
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

  // ---------------------------------------------------------
  // 서버(wakeAlarm) <-> 로컬 변환
  // ---------------------------------------------------------

  private fun parseDateTime(date: String, time: String): Long? {
    val d = date.trim()
    val t = time.trim()
    if (!d.matches(Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}"))) return null
    if (!t.matches(Regex("[0-9]{2}:[0-9]{2}"))) return null
    val parts = d.split("-")
    val hm = t.split(":")
    val year = parts[0].toIntOrNull() ?: return null
    val month = parts[1].toIntOrNull() ?: return null
    val day = parts[2].toIntOrNull() ?: return null
    val hour = hm[0].toIntOrNull() ?: return null
    val minute = hm[1].toIntOrNull() ?: return null
    if (month !in 1..12 || day !in 1..31 || hour !in 0..23 || minute !in 0..59) {
      return null
    }
    return try {
      (Calendar.getInstance() as Calendar).apply {
        isLenient = false
        set(Calendar.YEAR, year)
        set(Calendar.MONTH, month - 1)
        set(Calendar.DAY_OF_MONTH, day)
        set(Calendar.HOUR_OF_DAY, hour)
        set(Calendar.MINUTE, minute)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
      }.timeInMillis
    } catch (_: Exception) {
      null
    }
  }

  /** 서버 wakeAlarm 객체(JSONObject)를 표시·예약용 상태로 읽는다. 상태가 없으면 null. */
  fun fromJson(obj: JSONObject?): Info? {
    if (obj == null) return null
    val skippedDate = obj.optString("skippedDate", "").trim()
    val rawMillis = obj.optLong("departMillis", 0L).coerceAtLeast(0L)
    var departureDate = obj.optString("departureDate", "").trim()
    var departureTime = obj.optString("departureTime", "").trim()
    var departMillis = rawMillis
    if (departMillis <= 0L && departureDate.isNotBlank() && departureTime.isNotBlank()) {
      departMillis = parseDateTime(departureDate, departureTime) ?: 0L
    }
    if (departMillis > 0L) {
      if (departureDate.isBlank()) departureDate = dateKey(departMillis)
      if (departureTime.isBlank()) departureTime = timeLabel(departMillis)
    } else {
      departureDate = ""
      departureTime = ""
    }
    val skipped = skippedDate.isNotBlank()
    if (!skipped) return if (departMillis > 0L || departureDate.isNotBlank()) {
      Info(
        departureDate = departureDate,
        departureTime = departureTime,
        departMillis = departMillis,
        skipped = false,
        skippedDate = "",
        pendingSync = false,
        updatedAtMillis = updatedAtMillisOf(obj)
      )
    } else {
      null
    }
    return Info(
      departureDate = "",
      departureTime = "",
      departMillis = 0L,
      skipped = true,
      skippedDate = skippedDate,
      pendingSync = false,
      updatedAtMillis = updatedAtMillisOf(obj)
    )
  }

  private fun updatedAtMillisOf(obj: JSONObject): Long {
    val fromField = obj.optLong("updatedAtMillis", 0L).coerceAtLeast(0L)
    if (fromField > 0L) return fromField
    return StatusParser.parseWakeAlarmIsoMillis(
      obj.optString("updatedAt", "")
    )
  }

  /** 서버 wakeAlarm 설정(파싱된 값)에서 상태를 읽는다. 상태가 없으면 null. */
  fun fromWakeAlarm(settings: WakeAlarmSettings): Info? {
    val skippedDate = settings.skippedDate.trim()
    var departMillis = settings.departMillis.coerceAtLeast(0L)
    var departureDate = settings.departureDate.trim()
    var departureTime = settings.departureTime.trim()
    if (departMillis <= 0L && departureDate.isNotBlank() && departureTime.isNotBlank()) {
      departMillis = parseDateTime(departureDate, departureTime) ?: 0L
    }
    if (departMillis > 0L) {
      if (departureDate.isBlank()) departureDate = dateKey(departMillis)
      if (departureTime.isBlank()) departureTime = timeLabel(departMillis)
    } else {
      departureDate = ""
      departureTime = ""
    }
    if (skippedDate.isNotBlank()) {
      return Info(
        departureDate = "",
        departureTime = "",
        departMillis = 0L,
        skipped = true,
        skippedDate = skippedDate,
        pendingSync = false,
        updatedAtMillis = settings.updatedAtMillis
      )
    }
    if (departMillis <= 0L) return null
    return Info(
      departureDate = departureDate,
      departureTime = departureTime,
      departMillis = departMillis,
      skipped = false,
      skippedDate = "",
      pendingSync = false,
      updatedAtMillis = settings.updatedAtMillis
    )
  }

  private fun sameState(a: Info, b: Info): Boolean =
    a.departureDate == b.departureDate &&
      a.departureTime == b.departureTime &&
      a.departMillis == b.departMillis &&
      a.skipped == b.skipped &&
      a.skippedDate == b.skippedDate

  private fun persist(
    context: Context,
    info: Info,
    pendingSync: Boolean
  ) {
    val edit = prefs(context).edit()

    if (info.departMillis > 0L) {
      edit.putString(KEY_DEPARTURE_DATE, info.departureDate)
      edit.putString(KEY_DEPARTURE_TIME, info.departureTime)
      edit.putLong(KEY_DEPART_MILLIS, info.departMillis)
    } else {
      edit.remove(KEY_DEPARTURE_DATE)
      edit.remove(KEY_DEPARTURE_TIME)
      edit.remove(KEY_DEPART_MILLIS)
    }

    if (info.skippedDate.isNotBlank()) {
      edit.putBoolean(KEY_SKIPPED, true)
      edit.putString(KEY_SKIPPED_DATE, info.skippedDate)
    } else {
      edit.putBoolean(KEY_SKIPPED, false)
      edit.remove(KEY_SKIPPED_DATE)
    }

    edit.putBoolean(KEY_PENDING_SYNC, pendingSync)
    edit.putLong(KEY_UPDATED_AT_MILLIS, info.updatedAtMillis)
    edit.apply()
  }

  /**
   * 서버(wakeAlarm) 상태를 로컬 캐시로 복사한다.
   *
   * 로컬에 아직 올리지 못한 변경(pendingSync)이 있으면 건드리지 않는다.
   * 서버 상태가 로컬보다 오래됐으면(updatedAtMillis가 더 작으면) 무시한다.
   */
  fun reconcileFromServer(
    context: Context,
    settings: WakeAlarmSettings
  ) {
    val app = context.applicationContext
    val local = read(app)
    if (local.pendingSync) return

    val server = fromWakeAlarm(settings) ?: return
    val serverTime = server.updatedAtMillis
    if (serverTime > 0L && serverTime < local.updatedAtMillis) return

    if (
      !sameState(local, server) ||
      serverTime != local.updatedAtMillis ||
      local.pendingSync
    ) {
      persist(app, server, pendingSync = false)
    }
  }

  /** 서버에 올라간 상태를 로컬 캐시에 확정 저장한다. */
  fun markSynced(context: Context, info: Info) {
    persist(
      context.applicationContext,
      info.copy(skipped = info.skippedDate.isNotBlank()),
      pendingSync = false
    )
  }

  /** 화면 표시용 유효 상태. 로컬 미전송 변경이 있으면 로컬, 아니면 최신 서버 상태. */
  fun effective(
    context: Context,
    settings: WakeAlarmSettings
  ): Info {
    val local = read(context)
    if (local.pendingSync) return local

    val server = fromWakeAlarm(settings)
    if (server != null) {
      val serverTime = server.updatedAtMillis
      if (serverTime == 0L || serverTime >= local.updatedAtMillis) {
        return server
      }
    }
    return local
  }

  /**
   * 사용자가 입력한 출발 시각을 로컬에 저장하고(서버 동기화 대기 표시)
   * 거치대(토스 프론트)에서만 출발 60분 전 정확한 시각으로 알람을 잡는다.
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

    persist(
      app,
      Info(
        departureDate = dateKey(departMillis),
        departureTime = timeLabel(departMillis),
        departMillis = departMillis,
        skipped = false,
        skippedDate = "",
        pendingSync = true,
        updatedAtMillis = 0L
      ),
      pendingSync = true
    )

    NightDeparturePrompt.cancelNotification(app)

    if (DeviceRole.isDocked) {
      return WakeAlarmScheduler.schedule(
        app,
        departMillis,
        WakeAlarmScheduler.PREPARE_MINUTES
      )
    }

    // 거치대가 아닌 기기는 실제 알람을 걸지 않고 예약 결과만 돌려준다.
    return WakeAlarmScheduler.State(
      departMillis = departMillis,
      triggerMillis = WakeAlarmScheduler.calculateWakeMillis(
        departMillis,
        WakeAlarmScheduler.PREPARE_MINUTES
      ),
      phase = WakeAlarmScheduler.Phase.SCHEDULED,
      prepMinutes = WakeAlarmScheduler.PREPARE_MINUTES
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

    persist(
      app,
      Info(
        departureDate = "",
        departureTime = "",
        departMillis = 0L,
        skipped = true,
        skippedDate = targetKey,
        pendingSync = true,
        updatedAtMillis = 0L
      ),
      pendingSync = true
    )

    NightDeparturePrompt.cancelNotification(app)
  }
}
