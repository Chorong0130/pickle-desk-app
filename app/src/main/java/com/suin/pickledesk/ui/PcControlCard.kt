package com.suin.pickledesk.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.suin.pickledesk.data.PcStatusRepository
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Locale

@Composable
fun PcControlCard(repository: PcStatusRepository) {
    val state by repository.state.collectAsState()
    val owner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    var confirm by remember { mutableStateOf(0) }
    var dryRun by remember { mutableStateOf(true) }
    LaunchedEffect(repository, owner) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (isActive) { repository.refresh(); delay(15_000L) }
        }
    }
    fun number(value: Double?, suffix: String): String = value?.let { String.format(Locale.KOREA, "%.1f%s", it, suffix) } ?: "—"
    DeskCard(title = "집 PC", trailing = {
        Text(if (state.online) "온라인" else "오프라인", color = if (state.online) DeskColors.Green else DeskColors.TextSecondary)
    }) {
        Text(state.hostname.ifBlank { "홈 PC" }, color = DeskColors.TextPrimary)
        Text("CPU ${number(state.cpuPercent, "%")} · RAM ${number(state.ramUsedPercent, "%")}", color = DeskColors.TextPrimary)
        Text("RAM 여유 ${number(state.ramFreeMb, " MB")} / ${number(state.ramTotalMb, " MB")}", color = DeskColors.TextSecondary)
        Text("C: 여유 ${number(state.diskFreeGb, " GB")} · 사용 ${number(state.diskUsedPercent, "%")}", color = DeskColors.TextPrimary)
        Text("가동시간 ${state.uptimeSeconds?.let { "${it / 86400}일 ${it / 3600 % 24}시간 ${it / 60 % 60}분" } ?: "—"}", color = DeskColors.TextSecondary)
        state.lastError?.let { Text(it, color = DeskColors.Red) }
        state.message?.let { Text(it, color = DeskColors.Green) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(onClick = { scope.launch { repository.refresh() } }, enabled = !state.busy && !state.loading, modifier = Modifier.weight(1f)) { Text("새로고침") }
            OutlinedButton(onClick = { confirm = 1 }, enabled = state.online && !state.busy, modifier = Modifier.weight(1f)) { Text("화면 끄기") }
            OutlinedButton(onClick = { dryRun = true; confirm = 2 }, enabled = state.online && !state.busy, modifier = Modifier.weight(1f)) { Text("재부팅") }
        }
    }
    if (confirm != 0) {
        val restart = confirm == 2
        AlertDialog(onDismissRequest = { confirm = 0 }, title = { Text(if (restart) "PC 재부팅" else "PC 화면 끄기") }, text = {
            Column {
                Text(if (restart) "실제 재부팅 시 저장하지 않은 작업이 손실될 수 있습니다." else "집 PC의 모니터를 끌까요?")
                if (restart) Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = dryRun, onCheckedChange = { dryRun = it }); Text("테스트(모의실행)")
                }
            }
        }, confirmButton = {
            TextButton(onClick = { confirm = 0; scope.launch { if (restart) repository.restart(dryRun) else repository.monitorOff() } }) { Text(if (restart && dryRun) "테스트" else "실행") }
        }, dismissButton = { TextButton(onClick = { confirm = 0 }) { Text("취소") } })
    }
}
