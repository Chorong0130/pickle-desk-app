package com.suin.pickledesk.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.suin.pickledesk.data.MoneyItem

/**
 * 금전 항목 수정 다이얼로그.
 */
@Composable
fun MoneyItemDialog(
  initial: MoneyItem,
  onDismiss: () -> Unit,
  onSave: (MoneyItem) -> Unit
) {
  var label by remember(initial) {
    mutableStateOf(initial.label)
  }

  var value by remember(initial) {
    mutableStateOf(initial.value)
  }

  val valid = label.isNotBlank() && value.isNotBlank()

  AlertDialog(
    onDismissRequest = onDismiss,

    containerColor = DeskColors.Surface,

    title = {
      Text("금전 항목 수정")
    },

    text = {
      Column(
        verticalArrangement = Arrangement.spacedBy(12.dp)
      ) {
        OutlinedTextField(
          value = label,
          onValueChange = {
            label = it
          },
          modifier = Modifier.fillMaxWidth(),
          label = {
            Text("항목 이름")
          },
          singleLine = true
        )

        OutlinedTextField(
          value = value,
          onValueChange = {
            value = it
          },
          modifier = Modifier.fillMaxWidth(),
          label = {
            Text("항목 값")
          },
          singleLine = true
        )
      }
    },

    confirmButton = {
      Button(
        enabled = valid,
        onClick = {
          onSave(
            MoneyItem(
              label = label.trim(),
              value = value.trim()
            )
          )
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
