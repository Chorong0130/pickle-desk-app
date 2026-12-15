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
import com.suin.pickledesk.data.WakeAlarmSettings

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
        text = if (settings.enabled) {
          "토스 프론트 자동 기상 알람이 켜져 있어요"
        } else {
          "자동 기상 알람이 꺼져 있어요"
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
