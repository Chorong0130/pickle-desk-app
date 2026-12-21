package com.suin.pickledesk.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.suin.pickledesk.data.WakeAlarmScheduler
import com.suin.pickledesk.data.WakeAlarmSettings

/**
 * 기상 알람 설정 다이얼로그.
 *
 * 준비시간은 항상 60분으로 고정이다.
 * (출발 시각은 매일 밤 22:00 질문 또는 이동 탭 카드에서 입력한다.)
 */
@Composable
fun WakeAlarmSettingsDialog(
  settings: WakeAlarmSettings,
  onDismiss: () -> Unit,
  onSave: (serverEnabled: Boolean) -> Unit
) {
  var server by remember {
    mutableStateOf(settings.enabled)
  }

  AlertDialog(
    onDismissRequest = onDismiss,

    containerColor = DeskColors.Surface,

    title = {
      Text("기상 알람 설정")
    },

    text = {
      Column(
        modifier = Modifier
          .fillMaxWidth()
          .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
      ) {
        WakeAlarmSwitchRow(
          label = "자동 기상 알람",
          checked = server,
          onCheckedChange = {
            server = it
          }
        )

        Text(
          text = "매일 밤 10시에 다음 날 출발 시각을 물어봐요.\n" +
            "입력한 출발 시각에서 정확히 " +
            "${WakeAlarmScheduler.PREPARE_MINUTES}분 전 시각을 알람으로 " +
            "설정해요.\n" +
            "다음 날 출근·외출이 없으면 질문 알림이나 이동 탭 " +
            "카드에서 '필요 없음'을 누르면 그날 하루만 건너뛰어요.",
          color = DeskColors.TextSecondary,
          fontSize = 12.sp
        )
      }
    },

    confirmButton = {
      Button(
        onClick = {
          onSave(server)
          onDismiss()
        }
      ) {
        Text("저장")
      }
    },

    dismissButton = {
      TextButton(onClick = onDismiss) {
        Text("취소")
      }
    }
  )
}
