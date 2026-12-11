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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.suin.pickledesk.data.TransitStatusSettings

/**
 * 이동 탭의 출발지·메모 카드. 값은 status.json에 저장된다.
 */
@Composable
fun TransitMemoCard(
    settings: TransitStatusSettings,
    saving: Boolean = false,
    onSave: (String, String) -> Unit,
    modifier: Modifier = Modifier
) {
    var editing by remember { mutableStateOf(false) }

    DeskCard(
        title = "🏠 이동 메모",
        modifier = modifier,
        trailing = {
            TextButton(
                enabled = !saving,
                onClick = { editing = true }
            ) {
                Text("수정", fontSize = 12.sp)
            }
        }
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "출발지 / 집",
                fontSize = 12.sp,
                color = DeskColors.TextSecondary
            )

            Text(
                text = settings.home.ifBlank {
                    "등록된 출발지가 없어요"
                },
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                color = DeskColors.TextPrimary
            )

            Text(
                text = "이동 메모",
                fontSize = 12.sp,
                color = DeskColors.TextSecondary
            )

            Text(
                text = settings.memo.ifBlank {
                    "등록된 이동 메모가 없어요"
                },
                fontSize = 14.sp,
                color = DeskColors.TextPrimary
            )
        }
    }

    if (editing) {
        TransitMemoDialog(
            settings = settings,
            onDismiss = { editing = false },
            onSave = { home, memo ->
                onSave(home, memo)
                editing = false
            }
        )
    }
}

@Composable
private fun TransitMemoDialog(
    settings: TransitStatusSettings,
    onDismiss: () -> Unit,
    onSave: (String, String) -> Unit
) {
    var home by remember {
        mutableStateOf(settings.home)
    }

    var memo by remember {
        mutableStateOf(settings.memo)
    }

    AlertDialog(
        onDismissRequest = onDismiss,

        containerColor = DeskColors.Surface,

        title = { Text("이동 메모 수정") },

        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                OutlinedTextField(
                    value = home,
                    onValueChange = { home = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("출발지 / 집") },
                    singleLine = true
                )

                OutlinedTextField(
                    value = memo,
                    onValueChange = { memo = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("이동 메모") },
                    minLines = 3,
                    maxLines = 6
                )
            }
        },

        confirmButton = {
            Button(
                onClick = {
                    onSave(home.trim(), memo.trim())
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
