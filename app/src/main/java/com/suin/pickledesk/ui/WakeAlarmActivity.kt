package com.suin.pickledesk.ui

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.suin.pickledesk.data.WakeAlarmScheduler
import com.suin.pickledesk.data.WakeAlarmService
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 잠금화면 위에 뜨는 전체화면 기상 알람.
 *
 * chatgpt.com(2026-12-11) 초안의 화면 구성을
 * 이 앱의 Compose 의존성 없이 순수 View 로 옮겼다.
 * 세로 화면 기준이며, 알람음은 [WakeAlarmService] 가 맡는다.
 */
class WakeAlarmActivity : Activity() {

  private companion object {

    const val AUTO_STOP_MILLIS = 10L * 60L * 1000L

    val BACKGROUND = Color.parseColor("#080F1B")
    val SURFACE = Color.parseColor("#111C2C")
    val BORDER = Color.parseColor("#334155")
    val TEXT = Color.parseColor("#F1F5F9")
    val MUTED = Color.parseColor("#94A3B8")
    val GREEN = Color.parseColor("#42E5A0")
    val WARNING = Color.parseColor("#FBBF24")
    val RED = Color.parseColor("#DC4545")
  }

  private val handler = Handler(Looper.getMainLooper())

  private lateinit var clockView: TextView
  private lateinit var remainingValueView: TextView

  private val tick = object : Runnable {
    override fun run() {
      renderClock()
      handler.postDelayed(this, 1_000L)
    }
  }

  private val autoStop = Runnable { dismissAlarm() }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)

    configureWindow()

    val state = WakeAlarmScheduler.getState(this)

    if (!state.ringing) {
      finish()
      return
    }

    setContentView(buildContent(state))

    // 대체 알림에서 열린 경우에도 소리를 다시 시작한다.
    WakeAlarmService.start(this)

    handler.post(tick)
    handler.postDelayed(autoStop, AUTO_STOP_MILLIS)
  }

  override fun onResume() {
    super.onResume()

    if (!WakeAlarmScheduler.getState(this).ringing) {
      finish()
    }
  }

  override fun onDestroy() {
    handler.removeCallbacksAndMessages(null)
    super.onDestroy()
  }

  @Deprecated("Deprecated in Java")
  override fun onBackPressed() {
    // 뒤로가기로는 알람이 꺼지지 않는다.
  }

  /** 잠금화면을 풀지 않고 그 위에 표시하고, 꺼진 화면을 켠다. */
  @Suppress("DEPRECATION")
  private fun configureWindow() {
    if (
      Build.VERSION.SDK_INT >=
      Build.VERSION_CODES.O_MR1
    ) {
      setShowWhenLocked(true)
      setTurnScreenOn(true)
    } else {
      window.addFlags(
        WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
          WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
      )
    }

    window.addFlags(
      WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
        WindowManager.LayoutParams.FLAG_FULLSCREEN
    )

    window.statusBarColor = Color.BLACK
    window.navigationBarColor = Color.BLACK
  }

  private fun buildContent(
    state: WakeAlarmScheduler.State
  ): View {
    val density = resources.displayMetrics.density

    fun dp(value: Int): Int = (value * density).toInt()

    val root = LinearLayout(this).apply {
      orientation = LinearLayout.VERTICAL
      gravity = Gravity.CENTER_HORIZONTAL
      setBackgroundColor(BACKGROUND)
      setPadding(dp(24), dp(32), dp(24), dp(24))
    }

    val scroll = ScrollView(this).apply {
      isFillViewport = true
    }

    val column = LinearLayout(this).apply {
      orientation = LinearLayout.VERTICAL
      gravity = Gravity.CENTER_HORIZONTAL
    }

    root.addView(
      scroll,
      LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        0,
        1f
      )
    )

    scroll.addView(
      column,
      FrameLayout.LayoutParams(
        FrameLayout.LayoutParams.MATCH_PARENT,
        FrameLayout.LayoutParams.WRAP_CONTENT
      )
    )

    column.addView(
      text(
        "PICKLE DESK · WAKE ALARM",
        13f,
        GREEN,
        bold = true
      )
    )

    column.addView(space(dp(18)))

    column.addView(
      text("기상할 시간이야", 32f, TEXT, bold = true)
    )

    column.addView(
      text(
        "출발 전 준비를 시작해 주세요",
        15f,
        MUTED
      )
    )

    column.addView(space(dp(14)))

    clockView = text(
      format(System.currentTimeMillis(), "HH:mm:ss"),
      56f,
      GREEN,
      bold = true,
      mono = true
    )

    column.addView(clockView)

    column.addView(
      text(
        format(
          System.currentTimeMillis(),
          "M월 d일 EEEE"
        ),
        15f,
        MUTED
      )
    )

    column.addView(space(dp(20)))

    val card = LinearLayout(this).apply {
      orientation = LinearLayout.VERTICAL
      setBackgroundColor(SURFACE)
      setPadding(dp(18), dp(16), dp(18), dp(16))
    }

    card.addView(
      row(
        "기상 알람 시각",
        valueText(
          format(state.triggerMillis, "HH:mm"),
          TEXT
        )
      )
    )

    card.addView(space(dp(10)))

    card.addView(
      row(
        "출발 권장 시각",
        valueText(
          format(state.departMillis, "HH:mm"),
          TEXT
        )
      )
    )

    card.addView(space(dp(10)))

    remainingValueView = valueText(
      remainingText(state.departMillis),
      GREEN
    )

    card.addView(
      row(
        "출발까지 남은 시간",
        remainingValueView
      )
    )

    card.addView(space(dp(10)))

    card.addView(
      row(
        "준비시간",
        valueText(
          "${WakeAlarmScheduler.PREPARE_MINUTES}분",
          TEXT
        )
      )
    )

    if (state.snoozed) {
      card.addView(space(dp(10)))
      card.addView(
        row(
          "알람 유형",
          valueText("다시 울린 알람", TEXT)
        )
      )
    }

    if (state.fallback) {
      card.addView(space(dp(10)))
      card.addView(
        text(
          "정확한 알람 권한이 없어 대체 알람으로 등록되었어.",
          12f,
          WARNING
        )
      )
    }

    column.addView(card)

    column.addView(space(dp(22)))

    val dismiss = Button(this).apply {
      text = "알람 끄기"
      textSize = 20f
      setTypeface(null, Typeface.BOLD)
      setTextColor(Color.WHITE)
      setBackgroundColor(RED)
      setOnClickListener { dismissAlarm() }
    }

    column.addView(
      dismiss,
      LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        dp(64)
      )
    )

    column.addView(space(dp(10)))

    val snooze = Button(this).apply {
      text = "10분 뒤 다시"
      textSize = 18f
      setTextColor(TEXT)
      setBackgroundColor(SURFACE)
      setOnClickListener { snoozeAlarm() }
    }

    column.addView(
      snooze,
      LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        dp(56)
      )
    )

    column.addView(space(dp(12)))

    column.addView(
      text(
        "출발 권장 시각 기반 자동 기상 시스템",
        11f,
        MUTED
      )
    )

    return root
  }

  private fun text(
    value: String,
    size: Float,
    color: Int,
    bold: Boolean = false,
    mono: Boolean = false
  ): TextView {
    return TextView(this).apply {
      text = value
      textSize = size
      setTextColor(color)

      if (bold) {
        setTypeface(null, Typeface.BOLD)
      }

      if (mono) {
        typeface = Typeface.MONOSPACE
        setTypeface(typeface, Typeface.BOLD)
      }

      gravity = Gravity.CENTER
    }
  }

  private fun row(
    label: String,
    valueView: TextView
  ): LinearLayout {
    val density = resources.displayMetrics.density

    fun dp(value: Int): Int = (value * density).toInt()

    val container = LinearLayout(this).apply {
      orientation = LinearLayout.HORIZONTAL
      gravity = Gravity.CENTER_VERTICAL
    }

    container.addView(
      TextView(this).apply {
        text = label
        textSize = 14f
        setTextColor(MUTED)
      },
      LinearLayout.LayoutParams(
        0,
        LinearLayout.LayoutParams.WRAP_CONTENT,
        1f
      )
    )

    valueView.setPadding(dp(8), 0, 0, 0)

    container.addView(valueView)

    return container
  }

  private fun valueText(
    value: String,
    color: Int
  ): TextView {
    return TextView(this).apply {
      text = value
      textSize = 16f
      setTextColor(color)
      setTypeface(null, Typeface.BOLD)
      gravity = Gravity.END
    }
  }

  private fun space(height: Int): View {
    return View(this).apply {
      layoutParams = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        height
      )
    }
  }

  private fun remainingText(
    departMillis: Long
  ): String {
    val now = System.currentTimeMillis()

    if (now >= departMillis) {
      return "출발 권장 시각 경과"
    }

    val minutes =
      ((departMillis - now) + 59_999L) / 60_000L
    val hours = minutes / 60L
    val rest = minutes % 60L

    return if (hours > 0L) {
      "${hours}시간 ${rest}분"
    } else {
      "${minutes}분"
    }
  }

  private fun renderClock() {
    val now = System.currentTimeMillis()

    if (::clockView.isInitialized) {
      clockView.text = format(now, "HH:mm:ss")
    }

    if (::remainingValueView.isInitialized) {
      val state = WakeAlarmScheduler.getState(this)
      remainingValueView.text =
        remainingText(state.departMillis)
    }
  }

  private fun dismissAlarm() {
    WakeAlarmScheduler.dismiss(this)
    // 끈 뒤 다음 일정의 알람을 다시 잡아 둔다.
    com.suin.pickledesk.data.WakeAlarmPlanner
      .rescheduleAsync(this)
    finish()
  }

  private fun snoozeAlarm() {
    WakeAlarmScheduler.snooze(this)
    finish()
  }

  private fun format(
    millis: Long,
    pattern: String
  ): String {
    return SimpleDateFormat(
      pattern,
      Locale.KOREA
    ).format(Date(millis))
  }
}
