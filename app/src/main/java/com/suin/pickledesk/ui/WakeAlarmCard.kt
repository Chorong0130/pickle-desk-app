package com.suin.pickledesk.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.suin.pickledesk.data.NightDeparture
import com.suin.pickledesk.data.WakeAlarmScheduler
import com.suin.pickledesk.data.WakeAlarmSettings
import kotlinx.coroutines.delay

/**
 * 이동 탭의 기상 알람 카드.
 *
 * 매일 밤 10시 질문 알림(또는 아래 버튼)으로 입력한 출발 시각에서
 * 정확히 60분을 뺀 알람만 표시한다.
 * 80분 추정 같은 기본값으로 알람이 잡히지 않는다.
 */
@Composable
fun WakeAlarmCard(
  settings: WakeAlarmSettings,
  departure: NightDeparture.Info = NightDeparture.Info(),
  alarm: WakeAlarmScheduler.State = WakeAlarmScheduler.State(),
  onServerEnabledChange: (Boolean) -> Unit,
  onSetDeparture: () -> Unit,
  onSkipTomorrow: () -> Unit,
  onOpenSettings: () -> Unit,
  saving: Boolean = false,
  modifier: Modifier = Modifier
) {
  var now by remember { mutableStateOf(System.currentTimeMillis()) }
  LaunchedEffect(Unit) {
    while (true) {
      now = System.currentTimeMillis()
      delay(30_000L)
    }
  }

  val enabled = settings.enabled
  val targetKey = NightDeparture.targetDateKey(now)
  val targetWord = NightDeparture.targetWord(now)

  val ringing = alarm.phase == WakeAlarmScheduler.Phase.RINGING

  val skippedTarget =
    departure.skippedDate.isNotBlank() &&
      departure.skippedDate == targetKey

  // 토스 프론트든 S25U든 서버에서 받은 출발 시각으로 같은 문구를 보여 준다.
  val futureDeparture = departure.departMillis > now && !skippedTarget
  val wakeMillis = if (futureDeparture) {
    WakeAlarmScheduler.calculateWakeMillis(
      departure.departMillis,
      WakeAlarmScheduler.PREPARE_MINUTES
    )
  } else 0L

  val statusText = when {
    !enabled -> "자동 기상 알람이 꺼져 있어요"
    ringing ->
      "알람 울리는 중 (출발 ${deskClock(alarm.departMillis)})"
    futureDeparture && wakeMillis > now ->
      "다음 알람: ${formatWakeAlarm(wakeMillis, now)} " +
        "(출발 ${deskClock(departure.departMillis)})"
    futureDeparture ->
      "출발 ${deskClock(departure.departMillis)} · 알람 시각 지남"
    skippedTarget -> "${targetWord} 알람 건너뜀"
    else -> "출발 시각 미입력"
  }

  val statusColor = when {
    !enabled -> DeskColors.TextSecondary
    ringing -> DeskColors.Red
    futureDeparture && wakeMillis > now -> DeskColors.Green
    futureDeparture -> DeskColors.Red
    skippedTarget -> DeskColors.Yellow
    else -> DeskColors.TextSecondary
  }

  val nextPrompt = NightDeparture.nextPromptMillis(now)
  val promptWord =
    if (NightDeparture.dateKey(nextPrompt) == NightDeparture.dateKey(now)) {
      "오늘"
    } else {
      "내일"
    }

  DeskCard(
    title = "⏰ 자동 기상 알람",
    modifier = modifier,
    trailing = {
      TextButton(
        onClick = onOpenSettings,
        enabled = !saving
      ) {
        Text("⚙ 설정", fontSize = 12.sp)
      }
    }
  ) {
    Column(
      verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
      WakeAlarmSwitchRow(
        label = "자동 기상 알람",
        checked = enabled,
        enabled = !saving,
        onCheckedChange = onServerEnabledChange
      )

      Text(
        text = statusText,
        color = statusColor,
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Bold,
        fontSize = 14.sp
      )

      if (enabled) {
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
          Button(
            onClick = onSetDeparture,
            enabled = !saving,
            modifier = Modifier.weight(1f)
          ) {
            Text(
              if (futureDeparture) "출발 시각 변경" else "출발 시각 입력",
              fontSize = 13.sp
            )
          }

          OutlinedButton(
            onClick = onSkipTomorrow,
            enabled = !saving,
            modifier = Modifier.weight(1f)
          ) {
            Text(
              "${targetWord} 필요 없음",
              fontSize = 13.sp
            )
          }
        }
      }

      Text(
        text = "매일 밤 10시에 다음 날 출발 시각을 " +
          "물어봐요 · 입력한 시각 1시간 전에 알람 · 다음 질문 " +
          "${promptWord} ${deskClock(nextPrompt)}",
        color = DeskColors.TextSecondary,
        fontSize = 11.sp
      )

      if (saving) {
        SaveStatusBar(saving = true, message = null)
      }
    }
  }
}

@Composable
internal fun WakeAlarmSwitchRow(
  label: String,
  checked: Boolean,
  enabled: Boolean = true,
  onCheckedChange: (Boolean) -> Unit
) {
  Row(
    modifier = Modifier.fillMaxWidth(),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(12.dp)
  ) {
    Text(
      text = label,
      modifier = Modifier.weight(1f),
      color = DeskColors.TextPrimary,
      fontSize = 14.sp
    )

    Switch(
      checked = checked,
      enabled = enabled,
      onCheckedChange = onCheckedChange
    )
  }
}
