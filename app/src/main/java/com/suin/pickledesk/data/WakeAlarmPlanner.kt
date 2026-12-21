package com.suin.pickledesk.data

import android.content.Context
import android.util.Log

/**
 * 기상 알람 예약 상태를 정리하는 곳.
 *
 * 예전에는 일정과 대중교통 이동시간(기본 80분)으로 출발 시각을 추정해
 * 알람을 잡았지만, 이제 그 경로는 완전히 없앴다.
 * 알람은 오직 사용자가 전날 밤 22:00 질문(또는 이동 탭 카드)에서
 * 직접 입력한 출발 시각에서 정확히 60분을 뺀 시각으로만 잡힌다.
 *
 * - [NightDeparture] 에 저장된 미래 출발 시각이 있으면 그 시각으로 예약
 * - 저장된 출발 시각이 없거나 이미 지난 예약이 남아 있으면 취소
 * - 매일 밤 22:00 질문 알람([NightDeparturePrompt])을 항상 다시 무장
 */
object WakeAlarmPlanner {

  private const val TAG = "WakeAlarmPlanner"

  /**
   * @param calendar 사용하지 않는다(호출부 호환용).
   * @param schedule 사용하지 않는다(호출부 호환용).
   */
  @Suppress("UNUSED_PARAMETER")
  @Synchronized
  fun sync(
    context: Context,
    prefs: Prefs,
    calendar: CalendarSnapshot? = null,
    schedule: List<ScheduleItem> = emptyList(),
    settings: WakeAlarmSettings = WakeAlarmSettings(),
    now: Long = System.currentTimeMillis()
  ): WakeAlarmScheduler.State {
    val app = context.applicationContext

    // 서버(wakeAlarm)에 저장된 출발 시각·건너뛴 날짜를 로컬 캐시로 맞춘다.
    // (S25U든 토스 프론트든 30초 폴링마다 여기를 거친다.)
    NightDeparture.reconcileFromServer(app, settings)

    // 거치대(토스 프론트)에서만 알람을 운용한다.
    if (
      !DeviceRole.isDocked ||
      !WakeAlarmScheduler.isEnabled(app) ||
      !settings.enabled
    ) {
      WakeAlarmScheduler.cancel(app)
      NightDeparturePrompt.cancel(app)
      NightDeparturePrompt.cancelNotification(app)
      return WakeAlarmScheduler.getState(app)
    }

    // 매일 밤 22:00 출발 시각 질문 알람을 다음 22:00 으로 무장한다.
    NightDeparturePrompt.scheduleNext(app, now)

    val current = WakeAlarmScheduler.getState(app)

    // 울리는 중인 알람은 그대로 둔다.
    if (current.phase == WakeAlarmScheduler.Phase.RINGING) {
      return current
    }

    val stored = NightDeparture.read(app)
    val storedDepart = stored.departMillis

    val storedUsable =
      storedDepart > now &&
        !NightDeparture.isSkippedFor(app, storedDepart)

    if (storedUsable) {
      if (
        current.phase == WakeAlarmScheduler.Phase.DISMISSED &&
        current.departMillis == storedDepart
      ) {
        return current
      }

      // 사용자가 직접 입력한 출발 시각만 정확히 60분 전에 예약한다.
      return WakeAlarmScheduler.schedule(
        app,
        storedDepart,
        WakeAlarmScheduler.PREPARE_MINUTES
      )
    }

    if (current.phase == WakeAlarmScheduler.Phase.SCHEDULED) {
      // 사용자가 방금 누른 스누즈는 유지한다.
      if (current.snoozed && current.triggerMillis > now) {
        return current
      }

      // 사용자 입력과 연결되지 않은 예약
      // (예: 예전 80분 추정으로 잡힌 알람)은 반드시 정리한다.
      WakeAlarmScheduler.cancel(app)
      return WakeAlarmScheduler.getState(app)
    }

    return current
  }

  /**
   * 화면 없이(부팅·알람 종료 직후·권한 변경 직후)
   * 저장된 출발 시각과 밤 22:00 질문 예약을 다시 확인한다.
   */
  fun rescheduleAsync(context: Context) {
    val app = context.applicationContext

    Thread {
      try {
        val prefs = Prefs(app)

        val settings =
          StatusRepository(app, prefs)
            .loadLocal()
            .data
            .wakeAlarm

        sync(
          context = app,
          prefs = prefs,
          settings = settings
        )
      } catch (t: Throwable) {
        Log.w(TAG, "기상 알람 예약 정리 실패", t)
      }
    }.apply {
      isDaemon = true
    }.start()
  }
}
