package com.suin.pickledesk.data

import android.content.Context
import android.util.Log
import kotlinx.coroutines.runBlocking

/**
 * 어떤 일정의 기상 알람을 잡을지 고르는 계산부.
 *
 * 이동 브리핑과 같은 규칙(출발 권장 시각 = 일정 시작 - 이동시간)으로
 * 가장 가까운 출발 시각을 찾고, 그 시각에서 준비시간 60분을 뺀
 * 30분 단위 시각을 [WakeAlarmScheduler] 에 넘긴다.
 */
object WakeAlarmPlanner {

  private const val TAG = "WakeAlarmPlanner"

  data class Candidate(
    val title: String,
    val location: String,
    val eventStartMillis: Long,
    val departMillis: Long,
    val triggerMillis: Long
  )

  /**
   * 가장 가까운 기상 알람 후보를 고른다.
   *
   * 이미 지난 기상 시각이면 다음 일정으로 넘어간다.
   */
  fun pick(
    context: Context,
    prefs: Prefs,
    calendar: CalendarSnapshot?,
    schedule: List<ScheduleItem>,
    now: Long = System.currentTimeMillis(),
    prepMinutes: Int = WakeAlarmScheduler.PREPARE_MINUTES
  ): Candidate? {
    val repository = TransitRepository(context, prefs)

    runCatching { repository.seedDefaultsIfNeeded() }
      .onFailure {
        Log.w(TAG, "즐겨찾기 준비 실패", it)
      }

    val briefings = buildList {
      if (calendar != null) {
        runCatching {
          addAll(repository.buildBriefings(calendar, now))
        }.onFailure {
          Log.w(TAG, "캘린더 브리핑 계산 실패", it)
        }
      }

      runCatching {
        addAll(
          repository.buildScheduleBriefings(schedule, now)
        )
      }.onFailure {
        Log.w(TAG, "일정 브리핑 계산 실패", it)
      }
    }

    val earliestTrigger = now + 60_000L

    return briefings.asSequence()
      .filter { it.departMillis > now }
      .mapNotNull { briefing ->
        val trigger = runCatching {
          WakeAlarmScheduler.calculateWakeMillis(
            briefing.departMillis,
            prepMinutes
          )
        }.getOrNull() ?: return@mapNotNull null

        if (trigger <= earliestTrigger) {
          return@mapNotNull null
        }

        Candidate(
          title = briefing.eventTitle,
          location = briefing.eventLocation,
          eventStartMillis = briefing.eventStartMillis,
          departMillis = briefing.departMillis,
          triggerMillis = trigger
        )
      }
      // 같은 일정이 캘린더와 status.json 양쪽에 있어도 한 번만 남긴다.
      .distinctBy { it.eventStartMillis / 60_000L }
      .minByOrNull { it.departMillis }
  }

  /**
   * 현재 일정 기준으로 알람을 맞추거나 정리한다.
   *
   * 끈 알람(RINGING/DISMISSED)은 건드리지 않는다.
   */
  fun sync(
    context: Context,
    prefs: Prefs,
    calendar: CalendarSnapshot?,
    schedule: List<ScheduleItem>,
    settings: WakeAlarmSettings = WakeAlarmSettings(),
    now: Long = System.currentTimeMillis()
  ): WakeAlarmScheduler.State {
    val app = context.applicationContext

    if (
      !WakeAlarmScheduler.isEnabled(app) ||
      !settings.enabled
    ) {
      WakeAlarmScheduler.cancel(app)
      return WakeAlarmScheduler.getState(app)
    }

    val pending = WakeAlarmScheduler.getState(app)
    if (
      pending.phase == WakeAlarmScheduler.Phase.SCHEDULED &&
      pending.triggerMillis > now &&
      pending.triggerMillis <= now + 120_000L
    ) {
      return pending
    }

    val candidate = pick(
      app, prefs, calendar, schedule, now,
      settings.prepMinutes.coerceIn(1, 240)
    )

    if (candidate != null) {
      return WakeAlarmScheduler.schedule(
        context = app,
        departMillis = candidate.departMillis,
        prepMinutes = settings.prepMinutes.coerceIn(1, 240)
      )
    }

    // 후보가 없을 때는 아직 오지 않은 예약만 정리한다.
    val current = WakeAlarmScheduler.getState(app)

    if (
      current.phase == WakeAlarmScheduler.Phase.SCHEDULED &&
      current.triggerMillis > now
    ) {
      WakeAlarmScheduler.cancel(app)
      return WakeAlarmScheduler.getState(app)
    }

    return current
  }

  /**
   * 화면 없이(부팅·알람 종료 직후) 다음 알람을 다시 잡는다.
   */
  fun rescheduleAsync(context: Context) {
    val app = context.applicationContext

    Thread {
      try {
        val prefs = Prefs(app)

        val localData =
          StatusRepository(app, prefs)
            .loadLocal()
            .data

        val schedule = localData.schedule

        val calendarRepository =
          CalendarRepository(app)

        val calendar = if (
          calendarRepository.hasPermission()
        ) {
          runBlocking {
            calendarRepository.load(7)
          }
        } else {
          null
        }

        sync(
          context = app,
          prefs = prefs,
          calendar = calendar,
          schedule = schedule,
          settings = localData.wakeAlarm
        )
      } catch (t: Throwable) {
        Log.w(TAG, "다음 알람 예약 실패", t)
      }
    }.apply {
      isDaemon = true
    }.start()
  }
}
