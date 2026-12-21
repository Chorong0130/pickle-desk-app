package com.suin.pickledesk.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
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
import com.suin.pickledesk.data.WakeAlarmScheduler
import com.suin.pickledesk.data.WakeAlarmSettings
import kotlinx.coroutines.delay

/**
 * 이동 탭의 자동 기상 알람 카드.
 *
 * 서버(토스 프론트) 자동 알람만 켜고 끄며,
 * 준비시간은 설정 다이얼로그에서 바꾼다.
 */
@Composable
fun WakeAlarmCard(
  settings: WakeAlarmSettings,
  onServerEnabledChange: (Boolean) -> Unit,
  onOpenSettings: () -> Unit,
  saving: Boolean = false,
  alarm: WakeAlarmScheduler.State = WakeAlarmScheduler.State(),
  modifier: Modifier = Modifier
) {
  var now by remember { mutableStateOf(System.currentTimeMillis()) }
  LaunchedEffect(Unit) {
    while (true) {
      now = System.currentTimeMillis()
      delay(30_000L)
    }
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
        checked = settings.enabled,
        enabled = !saving,
        onCheckedChange = onServerEnabledChange
      )

      Text(
        text = "준비 ${settings.prepMinutes}분 · 30분 단위 내림",
        color = DeskColors.TextSecondary,
        fontSize = 12.sp
      )

      Text(
        text = when {
          !settings.enabled -> "자동 기상 알람이 꺼져 있어요"
          alarm.scheduled && alarm.triggerMillis > 0L ->
            "다음 알람: ${formatWakeAlarm(alarm.triggerMillis, now)}"
          else -> "자동 기상 알람 켜짐 · 예정된 알람 없음"
        },
        color = if (settings.enabled) {
          DeskColors.Green
        } else {
          DeskColors.TextSecondary
        },
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Bold,
        fontSize = 14.sp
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
