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
import android.widget.LinearLayout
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

    val BACKGROUND = Color.parseColor("#05070A")
    val TEXT = Color.parseColor("#F1F5F9")
    val MUTED = Color.parseColor("#94A3B8")
    val RED = Color.parseColor("#DC4545")
  }

  private val handler = Handler(Looper.getMainLooper())

  private lateinit var clockView: TextView
  private lateinit var remainingValueView: TextView

  private val tick = object : Runnable {
    override fun run() {
      if (!WakeAlarmScheduler.getState(this@WakeAlarmActivity).ringing) {
        finish()
        return
      }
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
    configureWindow()

    if (!WakeAlarmScheduler.getState(this).ringing) {
      finish()
    }
  }

  override fun onWindowFocusChanged(hasFocus: Boolean) {
    super.onWindowFocusChanged(hasFocus)
    if (hasFocus) configureWindow()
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
    configureWakeAlarmWindow(this)
  }

  private fun buildContent(
    state: WakeAlarmScheduler.State
  ): View {
    val density = resources.displayMetrics.density
    fun dp(value: Int): Int = (value * density).toInt()

    val root = LinearLayout(this).apply {
      orientation = LinearLayout.VERTICAL
      gravity = Gravity.CENTER
      setBackgroundColor(BACKGROUND)
      setPadding(dp(24), dp(16), dp(24), dp(16))
    }

    clockView = text(
      format(System.currentTimeMillis(), "HH:mm:ss"),
      56f, TEXT, bold = true, mono = true
    )
    root.addView(clockView)
    root.addView(space(dp(16)))

    root.addView(text(
      "출발 권장 시각 ${format(state.departMillis, "HH:mm")}",
      24f, TEXT, bold = true
    ))
    remainingValueView = text(
      remainingText(state.departMillis),
      18f, MUTED
    )
    root.addView(remainingValueView)
    root.addView(space(dp(24)))

    val dismiss = Button(this).apply {
      text = "알람 끄기"
      textSize = 24f
      setTypeface(null, Typeface.BOLD)
      setTextColor(Color.WHITE)
      setBackgroundColor(RED)
      setOnClickListener { dismissAlarm() }
    }
    root.addView(dismiss, LinearLayout.LayoutParams(
      LinearLayout.LayoutParams.MATCH_PARENT,
      dp(76)
    ))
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
    if (!WakeAlarmScheduler.getState(this).ringing) {
      finish()
      return
    }
    WakeAlarmScheduler.dismiss(this)
    // 끈 뒤 다음 일정의 알람을 다시 잡아 둔다.
    com.suin.pickledesk.data.WakeAlarmPlanner
      .rescheduleAsync(this)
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
