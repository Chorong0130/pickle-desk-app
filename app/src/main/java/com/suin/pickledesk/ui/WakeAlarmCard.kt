package com.suin.pickledesk.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.suin.pickledesk.data.WakeAlarmScheduler
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 이동 탭 맨 위에 붙는 자동 기상 알람 카드.
 *
 * 지금 맞춰져 있는 기상 시각과 출발 시각,
 * 준비시간(60분)과 켜기/끄기를 한눈에 보여준다.
 */
@Composable
fun WakeAlarmCard(
    state: WakeAlarmScheduler.State,
    enabled: Boolean,
    exactAlarmAllowed: Boolean,
    onEnabledChange: (Boolean) -> Unit,
    onOpenExactAlarmSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    DeskCard(
        title = "⏰ 자동 기상 알람",
        modifier = modifier,
        trailing = {
            Switch(
                checked = enabled,
                onCheckedChange = onEnabledChange,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = DeskColors.Background,
                    checkedTrackColor = DeskColors.Green,
                    uncheckedThumbColor = DeskColors.TextSecondary,
                    uncheckedTrackColor = DeskColors.SurfaceVariant
                )
            )
        }
    ) {
        if (!enabled) {
            Text(
                text = "꺼져 있어요. 켜면 다음 이동 일정에 맞춰 자동으로 알람이 잡혀요.",
                color = DeskColors.TextSecondary,
                fontSize = 13.sp
            )
        } else if (state.triggerMillis > 0L) {
            Text(
                text = formatAlarmTime(state.triggerMillis),
                color = DeskColors.Green,
                fontSize = 26.sp,
                fontWeight = FontWeight.Bold
            )

            Text(
                text = "출발 ${formatClock(state.departMillis)} · " +
                    "준비 ${WakeAlarmScheduler.PREPARE_MINUTES}분",
                color = DeskColors.TextPrimary,
                fontSize = 13.sp
            )

            Text(
                text = "출발 시각에서 ${WakeAlarmScheduler.PREPARE_MINUTES}분을 빼고 " +
                    "${WakeAlarmScheduler.ROUND_MINUTES}분 단위로 내림",
                color = DeskColors.TextSecondary,
                fontSize = 11.sp
            )

            if (state.snoozed) {
                Text(
                    text = "10분 뒤 다시 울리도록 맞춰져 있어요.",
                    color = DeskColors.Yellow,
                    fontSize = 12.sp
                )
            }
        } else {
            Text(
                text = "지금은 잡을 이동 일정이 없어요. 일정이 생기면 자동으로 맞춰요.",
                color = DeskColors.TextSecondary,
                fontSize = 13.sp
            )
        }

        if (!exactAlarmAllowed) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = "정확한 알람 권한이 없어 예약 시각이 밀릴 수 있어요.",
                    color = DeskColors.Yellow,
                    fontSize = 12.sp
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(
                        onClick = onOpenExactAlarmSettings,
                        modifier = Modifier.padding(0.dp)
                    ) {
                        Text(
                            text = "권한 설정 열기",
                            color = DeskColors.Blue,
                            fontSize = 12.sp
                        )
                    }
                }
            }
        }
    }
}

private fun formatAlarmTime(millis: Long): String {
    return SimpleDateFormat(
        "M/d (E) HH:mm",
        Locale.KOREAN
    ).format(Date(millis))
}

private fun formatClock(millis: Long): String {
    return SimpleDateFormat(
        "HH:mm",
        Locale.KOREA
    ).format(Date(millis))
}
