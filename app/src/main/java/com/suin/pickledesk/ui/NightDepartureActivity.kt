package com.suin.pickledesk.ui

import android.app.Activity
import android.app.TimePickerDialog
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.suin.pickledesk.data.NightDeparture
import com.suin.pickledesk.data.NightDeparturePrompt
import com.suin.pickledesk.data.Prefs
import com.suin.pickledesk.data.WakeAlarmScheduler
import com.suin.pickledesk.data.WakeAlarmSync
import kotlinx.coroutines.runBlocking
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * 밤 22:00 질문 알림(또는 이동 탭 카드)에서 여는 출발 시각 입력 화면.
 *
 * Compose 없이 순수 View 로 만든 간단한 다이얼로그형 액티비티다.
 * 큰 숫자의 시각 표시를 탭하면 시계 선택기가 열리고,
 * ±10분/±1시간 버튼으로도 바로 조절할 수 있다.
 *
 * - "알람 설정": 선택한 출발 시각에서 정확히 1시간 뺀 시각으로 알람을 예약한다.
 * - "내일 필요 없음": 그 다음 날 하루만 알람을 건너뛴다.
 */
class NightDepartureActivity : Activity() {

  companion object {

    fun intent(
      context: Context,
      targetDateMillis: Long,
      newTask: Boolean = true
    ): Intent {
      return Intent(
        context.applicationContext,
        NightDepartureActivity::class.java
      ).apply {
        putExtra(
          NightDeparturePrompt.EXTRA_TARGET_DATE,
          targetDateMillis
        )
        if (newTask) {
          addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or
              Intent.FLAG_ACTIVITY_CLEAR_TOP or
              Intent.FLAG_ACTIVITY_SINGLE_TOP
          )
        } else {
          addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
      }
    }

    private val BACKGROUND = Color.parseColor("#05070A")
    private val CARD = Color.parseColor("#161B22")
    private val BORDER = Color.parseColor("#30363D")
    private val TEXT = Color.parseColor("#F1F5F9")
    private val MUTED = Color.parseColor("#8B949E")
    private val GREEN = Color.parseColor("#3FB950")
    private val RED = Color.parseColor("#F85149")
    private val DARK = Color.parseColor("#0D1117")
  }

  private var targetDateMillis: Long = 0L
  private var hour: Int = 8
  private var minute: Int = 0
  private var applying: Boolean = false

  private var timeView: TextView? = null
  private var previewView: TextView? = null
  private var errorView: TextView? = null

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)

    targetDateMillis =
      intent.getLongExtra(
        NightDeparturePrompt.EXTRA_TARGET_DATE,
        0L
      ).takeIf { it > 0L }
        ?: NightDeparture.targetDateMillis()

    // 마지막으로 입력했던 출발 시각을 기본 선택으로 둔다.
    // 이미 지난 시각이면 지금부터 1시간 뒤를 기본값으로 보여 준다.
    var candidate = parseDefaultTime(
      NightDeparture.read(this).departureTime
    ) ?: (8 to 0)

    hour = candidate.first
    minute = candidate.second

    if (departMillis() <= System.currentTimeMillis()) {
      val next = Calendar.getInstance().apply {
        timeInMillis = System.currentTimeMillis() + 60L * 60_000L
      }
      hour = next.get(Calendar.HOUR_OF_DAY)
      minute = next.get(Calendar.MINUTE)
    }

    setContentView(buildContent())
    render()
  }

  private fun parseDefaultTime(
    value: String
  ): Pair<Int, Int>? {
    if (!value.matches(Regex("[0-9]{2}:[0-9]{2}"))) return null
    val h = value.substring(0, 2).toInt()
    val m = value.substring(3, 5).toInt()
    return if (h in 0..23 && m in 0..59) h to m else null
  }

  private fun dp(value: Int): Int =
    (value * resources.displayMetrics.density).toInt()

  private fun buildContent(): View {
    val root = LinearLayout(this).apply {
      orientation = LinearLayout.VERTICAL
      gravity = Gravity.CENTER_HORIZONTAL
      setBackgroundColor(BACKGROUND)
      setPadding(dp(20), dp(24), dp(20), dp(24))
    }

    val word = if (
      NightDeparture.dateKey(targetDateMillis) ==
      NightDeparture.dateKey(System.currentTimeMillis())
    ) "오늘" else "내일"

    val label = NightDeparture.dateLabel(targetDateMillis)

    root.addView(text(
      "⏰ 출발 시각 입력",
      16f, GREEN, bold = true
    ))

    root.addView(space(dp(8)))

    root.addView(text(
      "${word}($label) 몇 시에 출발하시나요?",
      26f, TEXT, bold = true
    ))

    root.addView(space(dp(6)))

    root.addView(text(
      "${formatDate(targetDateMillis, "M/d(E)")} · 출발 시각",
      14f, MUTED
    ))

    root.addView(space(dp(16)))

    timeView = TextView(this).apply {
      textSize = 68f
      setTextColor(TEXT)
      typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
      gravity = Gravity.CENTER
      setPadding(dp(12), dp(8), dp(12), dp(8))
      background = rounded(CARD, 18, BORDER, 2)
      setOnClickListener { openTimePicker() }
    }
    root.addView(
      timeView,
      LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        LinearLayout.LayoutParams.WRAP_CONTENT
      )
    )

    root.addView(space(dp(4)))

    root.addView(text(
      "시각을 탭하면 시계 선택기가 열려요",
      12f, MUTED
    ))

    root.addView(space(dp(12)))

    // ±10분 / ±1시간 빠른 조절
    val quickRow = LinearLayout(this).apply {
      orientation = LinearLayout.HORIZONTAL
      gravity = Gravity.CENTER
    }

    listOf(
      "-1시간" to -60,
      "-10분" to -10,
      "+10분" to 10,
      "+1시간" to 60
    ).forEach { (title, delta) ->
      val button = Button(this).apply {
        text = title
        textSize = 14f
        setTextColor(TEXT)
        isAllCaps = false
        background = rounded(CARD, 12, BORDER, 2)
        setOnClickListener { adjustMinutes(delta) }
      }
      quickRow.addView(
        button,
        LinearLayout.LayoutParams(0, dp(48), 1f).apply {
          marginStart = dp(3)
          marginEnd = dp(3)
        }
      )
    }

    root.addView(
      quickRow,
      LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        LinearLayout.LayoutParams.WRAP_CONTENT
      )
    )

    root.addView(space(dp(16)))

    previewView = text("", 20f, GREEN, bold = true, mono = true)
    root.addView(previewView)

    root.addView(space(dp(4)))

    errorView = text("", 14f, RED, bold = true).apply {
      visibility = View.GONE
    }
    root.addView(errorView)

    root.addView(space(dp(18)))

    val setButton = Button(this).apply {
      text = "알람 설정"
      textSize = 22f
      setTypeface(null, Typeface.BOLD)
      setTextColor(DARK)
      background = rounded(GREEN, 16, GREEN, 0)
      setOnClickListener { applySelection() }
    }
    root.addView(
      setButton,
      LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        dp(72)
      )
    )

    root.addView(space(dp(10)))

    val skipButton = Button(this).apply {
      text = "${word} 필요 없음"
      textSize = 18f
      setTypeface(null, Typeface.BOLD)
      setTextColor(TEXT)
      background = rounded(CARD, 16, BORDER, 2)
      setOnClickListener { skipTargetDay() }
    }
    root.addView(
      skipButton,
      LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        dp(60)
      )
    )

    root.addView(space(dp(10)))

    val closeButton = TextView(this).apply {
      text = "닫기"
      textSize = 14f
      setTextColor(MUTED)
      gravity = Gravity.CENTER
      setPadding(dp(16), dp(10), dp(16), dp(10))
      setOnClickListener { finish() }
    }
    root.addView(closeButton)

    val scroll = ScrollView(this).apply {
      setBackgroundColor(BACKGROUND)
      isFillViewport = true
      addView(root)
    }

    return scroll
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
      gravity = Gravity.CENTER

      when {
        mono -> typeface =
          Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        bold -> setTypeface(null, Typeface.BOLD)
      }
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

  private fun rounded(
    fill: Int,
    radiusDp: Int,
    stroke: Int,
    strokeDp: Int
  ): GradientDrawable {
    return GradientDrawable().apply {
      shape = GradientDrawable.RECTANGLE
      setColor(fill)
      cornerRadius = dp(radiusDp).toFloat()
      if (strokeDp > 0) {
        setStroke(dp(strokeDp), stroke)
      }
    }
  }

  private fun formatDate(millis: Long, pattern: String): String =
    SimpleDateFormat(pattern, Locale.KOREA).format(Date(millis))

  private fun departMillis(): Long {
    return Calendar.getInstance().apply {
      timeInMillis = targetDateMillis
      set(Calendar.HOUR_OF_DAY, hour)
      set(Calendar.MINUTE, minute)
      set(Calendar.SECOND, 0)
      set(Calendar.MILLISECOND, 0)
    }.timeInMillis
  }

  private fun render() {
    timeView?.text = String.format(
      Locale.KOREA, "%02d:%02d", hour, minute
    )

    val depart = departMillis()
    val wake = depart - WakeAlarmScheduler.PREPARE_MINUTES * 60_000L

    previewView?.text =
      "알람 ${formatDate(wake, "HH:mm")} · 출발 1시간 전"

    previewView?.setTextColor(
      if (wake <= System.currentTimeMillis()) RED else GREEN
    )
  }

  private fun adjustMinutes(delta: Int) {
    val total = ((hour * 60 + minute + delta) % 1440 + 1440) % 1440
    hour = total / 60
    minute = total % 60
    errorView?.visibility = View.GONE
    render()
  }

  private fun openTimePicker() {
    TimePickerDialog(
      this,
      { _, selectedHour, selectedMinute ->
        hour = selectedHour
        minute = selectedMinute
        errorView?.visibility = View.GONE
        render()
      },
      hour,
      minute,
      true
    ).show()
  }

  private fun applySelection() {
    if (applying) return

    val depart = departMillis()
    val now = System.currentTimeMillis()

    if (depart <= now) {
      showError("이미 지난 시각이에요. 다시 선택해 주세요.")
      return
    }

    val state = NightDeparture.applyDeparture(this, depart, now)

    if (state == null) {
      showError("알람을 설정하지 못했어요. 다시 시도해 주세요.")
      return
    }

    applying = true
    showSyncing("서버에 출발 시각을 저장하는 중…")

    val info = NightDeparture.read(this)
    val word = if (
      NightDeparture.dateKey(depart) ==
      NightDeparture.dateKey(now)
    ) "오늘" else "내일"

    val appContext = applicationContext

    Thread {
      val prefs = Prefs(appContext)
      val result = runBlocking {
        WakeAlarmSync.push(
          appContext,
          prefs,
          info,
          packageName
        )
      }

      var synced = false

      if (result is WakeAlarmSync.Result.Success) {
        NightDeparture.markSynced(appContext, result.info)
        synced = true
      }

      runOnUiThread {
        applying = false

        val baseMessage =
          "${word} ${formatDate(state.triggerMillis, "HH:mm")} 알람 설정 " +
            "(출발 ${formatDate(state.departMillis, "HH:mm")})"

        val message = if (synced) {
          "$baseMessage\n서버에 동기화했어요"
        } else {
          "$baseMessage\n서버 동기화 실패 — 이 기기에만 저장했어요"
        }

        Toast.makeText(this, message, Toast.LENGTH_LONG).show()

        setResult(RESULT_OK)
        finish()
      }
    }.start()
  }

  private fun skipTargetDay() {
    if (applying) return

    val now = System.currentTimeMillis()
    val word = if (
      NightDeparture.dateKey(targetDateMillis) ==
      NightDeparture.dateKey(now)
    ) "오늘" else "내일"

    NightDeparture.skipTargetDate(
      this,
      now,
      explicitTargetMillis = targetDateMillis
    )

    applying = true
    showSyncing("서버에 건너뛰기를 저장하는 중…")

    val info = NightDeparture.read(this)
    val appContext = applicationContext

    Thread {
      val prefs = Prefs(appContext)
      val result = runBlocking {
        WakeAlarmSync.push(
          appContext,
          prefs,
          info,
          packageName
        )
      }

      var synced = false

      if (result is WakeAlarmSync.Result.Success) {
        NightDeparture.markSynced(appContext, result.info)
        synced = true
      }

      runOnUiThread {
        applying = false

        val message = if (synced) {
          "${word} 알람을 건너뛰었어요"
        } else {
          "${word} 알람을 건너뛰었어요\n서버 동기화 실패 — 이 기기에만 저장됐어요"
        }

        Toast.makeText(this, message, Toast.LENGTH_LONG).show()

        setResult(RESULT_OK)
        finish()
      }
    }.start()
  }

  private fun showSyncing(message: String) {
    errorView?.text = message
    errorView?.setTextColor(MUTED)
    errorView?.visibility = View.VISIBLE
  }

  private fun showError(message: String) {
    errorView?.text = message
    errorView?.setTextColor(RED)
    errorView?.visibility = View.VISIBLE
  }
}
