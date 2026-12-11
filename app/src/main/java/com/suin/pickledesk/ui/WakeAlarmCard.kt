package com.suin.pickledesk.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.suin.pickledesk.data.WakeAlarmScheduler
import com.suin.pickledesk.data.WakeAlarmSettings
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 이동 탭의 자동 기상 알람 카드.
 *
 * 이 기기 알람과 서버(토스 프론트) 알람을 따로 켜고 끄고,
 * 준비시간은 설정 다이얼로그에서 바꾼다.
 */
@Composable
fun WakeAlarmCard(
  state: WakeAlarmScheduler.State,
  localEnabled: Boolean,
  settings: WakeAlarmSettings,
  exactAlarmAllowed: Boolean,
  onLocalEnabledChange: (Boolean) -> Unit,
  onServerEnabledChange: (Boolean) -> Unit,
  onOpenSettings: () -> Unit,
  saving: Boolean = false,
  modifier: Modifier = Modifier
) {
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
        label = "이 기기 알람",
        checked = localEnabled,
        enabled = !saving,
        onCheckedChange = onLocalEnabledChange
      )

      WakeAlarmSwitchRow(
        label = "토스 프론트 알람",
        checked = settings.enabled,
        enabled = !saving,
        onCheckedChange = onServerEnabledChange
      )

      Text(
        text = "준비 ${settings.prepMinutes}분 · 30분 단위 내림",
        color = DeskColors.TextSecondary,
        fontSize = 12.sp
      )

      val active = localEnabled && settings.enabled

      val message = when {
        !active -> "자동 기상 알람이 꺼져 있어요"
        state.ringing -> "알람이 울리고 있어요"
        state.scheduled -> wakeCardFormat(
          state.triggerMillis,
          "M/d (E) HH:mm"
        )
        state.phase ==
          WakeAlarmScheduler.Phase.DISMISSED ->
          "알람을 종료했어요"
        else -> "예약된 기상 알람이 없어요"
      }

      Text(
        text = message,
        color = if (active && state.scheduled) {
          DeskColors.Green
        } else {
          DeskColors.TextSecondary
        },
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Bold,
        fontSize = if (active && state.scheduled) 26.sp else 14.sp
      )

      if (active && state.departMillis > 0L) {
        Text(
          text = "출발 권장 " +
            wakeCardFormat(state.departMillis, "HH:mm"),
          color = DeskColors.TextSecondary,
          fontSize = 13.sp
        )
      }

      if (active && state.snoozed && state.scheduled) {
        Text(
          text = "10분 뒤 다시 울리기 예약",
          color = DeskColors.Blue,
          fontSize = 12.sp
        )
      }

      if (active && !exactAlarmAllowed) {
        Text(
          text = "정확한 알람 권한이 필요해요. " +
            "현재 대체 알람을 사용해요.",
          color = DeskColors.Red,
          fontSize = 12.sp
        )
      }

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

private fun wakeCardFormat(
  millis: Long,
  pattern: String
): String = SimpleDateFormat(
  pattern,
  Locale.KOREA
).format(Date(millis))
