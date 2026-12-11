package com.suin.pickledesk.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.suin.pickledesk.data.WakeAlarmSettings

/**
 * 기상 알람 설정 다이얼로그.
 */
@Composable
fun WakeAlarmSettingsDialog(
  localEnabled: Boolean,
  settings: WakeAlarmSettings,
  onDismiss: () -> Unit,
  onSave: (
    localEnabled: Boolean,
    serverEnabled: Boolean,
    prepMinutes: Int
  ) -> Unit
) {
  var local by remember {
    mutableStateOf(localEnabled)
  }

  var server by remember {
    mutableStateOf(settings.enabled)
  }

  var prepText by remember {
    mutableStateOf(settings.prepMinutes.toString())
  }

  val prep = prepText.toIntOrNull()

  val valid = prep != null && prep in 1..240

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
          label = "이 기기 알람",
          checked = local,
          onCheckedChange = {
            local = it
          }
        )

        WakeAlarmSwitchRow(
          label = "토스 프론트 알람",
          checked = server,
          onCheckedChange = {
            server = it
          }
        )

        Text(
          text = "준비시간",
          color = DeskColors.TextPrimary,
          fontSize = 14.sp
        )

        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
          listOf(30, 45, 60, 90).forEach { minutes ->
            FilterChip(
              selected = prep == minutes,
              onClick = {
                prepText = minutes.toString()
              },
              label = {
                Text("${minutes}분")
              }
            )
          }
        }

        OutlinedTextField(
          value = prepText,
          onValueChange = {
            prepText = it.filter(Char::isDigit).take(3)
          },
          label = {
            Text("직접 입력")
          },
          suffix = {
            Text("분")
          },
          singleLine = true,
          isError = !valid,
          modifier = Modifier.fillMaxWidth(),
          keyboardOptions = KeyboardOptions(
            keyboardType = KeyboardType.Number
          ),
          supportingText = {
            Text("1~240분")
          }
        )

        Text(
          text = "출발 권장 시각에서 준비시간을 빼고 " +
            "30분 단위로 내림해요.",
          color = DeskColors.TextSecondary,
          fontSize = 12.sp
        )
      }
    },

    confirmButton = {
      Button(
        enabled = valid,
        onClick = {
          val minutes = prep ?: return@Button
          onSave(local, server, minutes)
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
