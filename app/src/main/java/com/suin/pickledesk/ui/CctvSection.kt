package com.suin.pickledesk.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import android.graphics.Bitmap
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.key
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import com.suin.pickledesk.data.DeviceRole
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import com.suin.pickledesk.data.CctvRepository
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.suin.pickledesk.data.CctvDevice
import com.suin.pickledesk.data.CctvServerEvent
import com.suin.pickledesk.data.CctvState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * 부재중 방범 감시 카드.
 *
 * 기준 블루투스 기기 선택, 자동 전환 설정, 수동 감시
 * 스위치, 권한 안내, 최근 감지 로그를 표시한다.
 * 상태와 카메라 세션은 CctvRepository가 소유한다.
 */
@Composable
fun CctvSection(
    state: CctvState,
    devices: List<CctvDevice>,
    onAutoEnabledChange: (Boolean) -> Unit,
    onMonitoringChange: (Boolean) -> Unit,
    onSelectDevice: (CctvDevice) -> Unit,
    onClearDevice: () -> Unit,
    onRefreshDevices: () -> Unit,
    onRequestCameraPermission: () -> Unit,
    onRequestBluetoothPermission: () -> Unit,
    repository: CctvRepository? = null,
    localCaptureEnabled: Boolean = DeviceRole.isDocked
) {

    var showDeviceDialog by remember {

        mutableStateOf(false)
    }

    var showEventLogDialog by remember {

        mutableStateOf(false)
    }

    val canCapture = localCaptureEnabled && DeviceRole.isDocked
    var selectedSnapshot by remember { mutableStateOf<CctvServerEvent?>(null) }
    var showLive by remember { mutableStateOf(false) }
    val desk = state.deskState
    val thumbnails = remember(repository) { mutableMapOf<String, Bitmap>() }

    if (showLive && repository != null) {
        CctvLiveDialog(repository, state, onClose = { showLive = false })
    }
    DeskCard(
        title = "부재중 방범 감시",

        trailing = {

            CctvStatusBadge(
                text = when {
                    !canCapture -> if (desk == null) "상태 확인 중" else if (desk.monitoring) "거치대 감시 중" else "거치대 감시 중지"

                    !state.monitoring &&
                        state.liveActive &&
                        state.cameraRunning -> "라이브 송출 중"

                    !state.monitoring &&
                        state.liveActive -> "라이브 준비 중"

                    state.phoneAtHome == true &&
                        !state.monitoring -> "집 근처 · 감시 OFF"

                    state.monitoring &&
                        state.cameraRunning -> "움직임 감시 대기 중"

                    state.monitoring -> "준비 중"

                    else -> "감시 중지"
                },

                color = when {
                    !canCapture -> if (desk?.monitoring == true && desk.cameraRunning) DeskColors.Green else DeskColors.TextSecondary

                    !state.monitoring &&
                        state.liveActive &&
                        state.cameraRunning -> DeskColors.Green

                    !state.monitoring &&
                        state.liveActive -> DeskColors.Yellow

                    state.phoneAtHome == true &&
                        !state.monitoring -> DeskColors.TextSecondary

                    state.monitoring &&
                        state.cameraRunning -> DeskColors.Green

                    state.monitoring -> DeskColors.Yellow

                    else -> DeskColors.TextSecondary
                }
            )
        }
    ) {

        if (canCapture) {
            Text(
                text = "기준 블루투스 기기의 연결 상태를 " +
                    "확인하여 부재중 감시를 자동으로 실행합니다.",
                color = DeskColors.TextSecondary,
                fontSize = 13.sp,
                lineHeight = 19.sp
            )
        } else {
            DeskCctvStatusCard(state)
        }

        // -----------------------------------------------------
        // Permissions
        // -----------------------------------------------------

        if (repository != null) {
            OutlinedButton(onClick = { showLive = true }, modifier = Modifier.fillMaxWidth()) {
                Text("실시간 라이브 보기")
            }
            if (canCapture && state.liveActive) {
                Text(
                    text = when {
                        !state.cameraRunning -> "라이브 요청 수신 · 준비 중"
                        state.monitoring -> "라이브 요청 · 송출 ${state.liveFrames}장"
                        else -> "라이브 송출 중 · ${state.liveFrames}장"
                    },
                    color = if (state.cameraRunning) {
                        DeskColors.Green
                    } else {
                        DeskColors.Yellow
                    }
                )
            }
        }
        CctvNtfyCard(state.ntfyTopic)
        if (canCapture) {
        if (!state.cameraPermissionGranted) {

            CctvPermissionItem(
                title = "카메라 권한 필요",

                description = "움직임 분석 및 JPEG 사진 " +
                    "촬영을 위해 카메라 권한이 필요합니다.",

                buttonText = "카메라 권한 허용",

                onClick = onRequestCameraPermission
            )
        }

        if (
            state.bluetoothAvailable &&
            !state.bluetoothPermissionGranted
        ) {

            CctvPermissionItem(
                title = "블루투스 권한 필요",

                description = "페어링된 기준 기기 및 " +
                    "연결 상태를 확인하기 위한 권한입니다.",

                buttonText = "블루투스 권한 허용",

                onClick = onRequestBluetoothPermission
            )
        }

        if (!state.bluetoothAvailable) {

            Text(
                text = "이 기기에서는 블루투스 자동 전환을 " +
                    "사용할 수 없습니다. 수동 감시는 가능합니다.",

                color = DeskColors.Yellow,
                fontSize = 12.sp,
                lineHeight = 18.sp
            )
        }

        // -----------------------------------------------------
        // Automatic monitoring
        // -----------------------------------------------------

        HorizontalDivider(color = DeskColors.Border)

        Row(
            modifier = Modifier.fillMaxWidth(),

            verticalAlignment = Alignment.CenterVertically,

            horizontalArrangement =
                Arrangement.spacedBy(12.dp)
        ) {

            Column(
                modifier = Modifier.weight(1f),

                verticalArrangement =
                    Arrangement.spacedBy(4.dp)
            ) {

                Text(
                    text = "자동 전환",
                    color = DeskColors.TextPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold
                )

                Text(
                    text = "폰이 집 근처에 있지 않고 기준 기기 " +
                        "연결 해제 후 60초가 지나면 자동 감시합니다.",

                    color = DeskColors.TextSecondary,
                    fontSize = 12.sp,
                    lineHeight = 18.sp
                )
            }

            Switch(
                checked = state.autoEnabled,

                enabled = state.bluetoothAvailable ||
                    state.autoEnabled,

                onCheckedChange = { enabled ->

                    if (
                        enabled &&
                        !state.bluetoothPermissionGranted
                    ) {

                        onRequestBluetoothPermission()

                    } else if (
                        enabled &&
                        !state.cameraPermissionGranted
                    ) {

                        onRequestCameraPermission()

                    } else {

                        onAutoEnabledChange(enabled)
                    }
                },

                colors = cctvSwitchColors()
            )
        }

        // -----------------------------------------------------
        // Reference Bluetooth device
        // -----------------------------------------------------

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    color = DeskColors.SurfaceVariant,
                    shape = RoundedCornerShape(10.dp)
                )
                .border(
                    width = 1.dp,
                    color = DeskColors.Border,
                    shape = RoundedCornerShape(10.dp)
                )
                .padding(12.dp),

            verticalArrangement =
                Arrangement.spacedBy(8.dp)
        ) {

            Row(
                modifier = Modifier.fillMaxWidth(),

                verticalAlignment =
                    Alignment.CenterVertically
            ) {

                Text(
                    text = "기준 블루투스 기기",

                    modifier = Modifier.weight(1f),

                    color = DeskColors.TextPrimary,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 14.sp
                )

                if (
                    state.targetDeviceAddress.isNotBlank()
                ) {

                    val connectionUnknown =
                        !state.bluetoothPermissionGranted ||
                            state.lastError ==
                            "기준 기기의 연결 상태 확인 불가" ||
                            state.lastError ==
                            "기준 기기 연결 또는 페어링 확인 필요"

                    CctvStatusBadge(
                        text = when {

                            connectionUnknown -> "확인 필요"

                            state.targetConnected -> "연결됨"

                            state.targetNearby -> "감지됨"

                            else -> "연결 안 됨"
                        },

                        color = when {

                            connectionUnknown ->
                                DeskColors.Yellow

                            state.targetConnected ->
                                DeskColors.Green

                            state.targetNearby ->
                                DeskColors.Green

                            else ->
                                DeskColors.TextSecondary
                        }
                    )
                }
            }

            Text(
                text = state.targetDeviceName.ifBlank {
                    "선택된 기준 기기가 없습니다."
                },

                color = DeskColors.TextPrimary,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold
            )

            if (state.targetDeviceAddress.isNotBlank()) {

                Text(
                    text = state.targetDeviceAddress,

                    color = DeskColors.TextSecondary,
                    fontSize = 12.sp
                )
            }

            if (state.phoneAtHome == true) {

                Text(
                    text = if (state.monitoring) {
                        "집 근처 체류 중 · 수동 감시 중"
                    } else {
                        "집 근처 체류 중 · 감시 OFF"
                    },

                    color = DeskColors.TextSecondary,
                    fontSize = 12.sp
                )

            } else if (
                state.autoEnabled &&
                state.targetDeviceAddress.isNotBlank() &&
                !state.targetNearby &&
                state.disconnectedSeconds > 0L
            ) {

                val seconds = state.disconnectedSeconds

                val remaining =
                    (60L - seconds).coerceAtLeast(0L)

                Text(
                    text = when {

                        state.monitoring ->
                            "연결 해제 ${seconds}초 · " +
                                "움직임 감시 대기 중"

                        remaining > 0L ->
                            "연결 해제 ${seconds}초 · " +
                                "자동 전환까지 ${remaining}초"

                        else ->
                            "자동 감시 시작 조건 충족"
                    },

                    color = DeskColors.Yellow,
                    fontSize = 12.sp
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),

                horizontalArrangement =
                    Arrangement.spacedBy(8.dp)
            ) {

                OutlinedButton(
                    onClick = {

                        if (
                            !state.bluetoothPermissionGranted
                        ) {

                            onRequestBluetoothPermission()

                        } else {

                            onRefreshDevices()
                            showDeviceDialog = true
                        }
                    },

                    enabled = state.bluetoothAvailable,

                    modifier = Modifier.weight(1f)
                ) {

                    Text(text = "기준 기기 선택")
                }

                if (state.targetDeviceAddress.isNotBlank()) {

                    TextButton(
                        onClick = onClearDevice
                    ) {

                        Text(
                            text = "선택 해제",
                            color = DeskColors.Red
                        )
                    }
                }
            }
        }

        // -----------------------------------------------------
        // Manual monitoring
        // -----------------------------------------------------

        HorizontalDivider(color = DeskColors.Border)

        Row(
            modifier = Modifier.fillMaxWidth(),

            verticalAlignment = Alignment.CenterVertically,

            horizontalArrangement =
                Arrangement.spacedBy(12.dp)
        ) {

            Column(
                modifier = Modifier.weight(1f),

                verticalArrangement =
                    Arrangement.spacedBy(4.dp)
            ) {

                Text(
                    text = "감시 시작 / 중지",
                    color = DeskColors.TextPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold
                )

                Text(
                    text = when {

                        state.phoneAtHome == true &&
                            !state.monitoring ->
                            "집 근처 체류 중 · 감시 OFF " +
                                "(수동으로는 켤 수 있습니다)"

                        state.armedByAuto ->
                            "자동 전환 · 움직임 감시 대기 중"

                        state.monitoring ->
                            "수동 감시 모드"

                        else ->
                            "필요할 때 직접 감시를 시작할 수 있습니다."
                    },

                    color = DeskColors.TextSecondary,
                    fontSize = 12.sp,
                    lineHeight = 18.sp
                )
            }

            Switch(
                checked = state.monitoring,

                onCheckedChange = { enabled ->

                    if (
                        enabled &&
                        !state.cameraPermissionGranted
                    ) {

                        onRequestCameraPermission()

                    } else {

                        onMonitoringChange(enabled)
                    }
                },

                colors = cctvSwitchColors()
            )
        }

        if (state.armedByAuto) {

            OutlinedButton(
                onClick = {

                    onMonitoringChange(true)
                },

                modifier = Modifier.fillMaxWidth()
            ) {

                Text(text = "수동 감시로 전환")
            }
        }

        Button(
            onClick = {

                if (state.monitoring) {

                    onMonitoringChange(false)

                } else if (!state.cameraPermissionGranted) {

                    onRequestCameraPermission()

                } else {

                    onMonitoringChange(true)
                }
            },

            modifier = Modifier.fillMaxWidth(),

            colors = ButtonDefaults.buttonColors(
                containerColor = if (state.monitoring) {
                    DeskColors.Red
                } else {
                    DeskColors.Green
                },

                contentColor = DeskColors.Background
            )
        ) {

            Text(
                text = if (state.monitoring) {
                    "감시 중지"
                } else {
                    "감시 시작"
                },

                fontWeight = FontWeight.Bold
            )
        }

        // -----------------------------------------------------
        // Monitoring status
        // -----------------------------------------------------

        Row(
            modifier = Modifier.fillMaxWidth(),

            horizontalArrangement =
                Arrangement.spacedBy(8.dp)
        ) {

            Box(modifier = Modifier.weight(1f)) {

                CctvMetric(
                    title = "누적 감지",
                    value = "${state.detectionCount}건",
                    color = DeskColors.Green
                )
            }

            Box(modifier = Modifier.weight(1f)) {

                CctvMetric(
                    title = "전송 처리 중",
                    value = "${state.pendingUploads}건",
                    color = DeskColors.Blue
                )
            }

            Box(modifier = Modifier.weight(1f)) {

                CctvMetric(
                    title = "카메라",

                    value = if (state.cameraRunning) {
                        "작동 중"
                    } else {
                        "중지"
                    },

                    color = if (state.cameraRunning) {
                        DeskColors.Green
                    } else {
                        DeskColors.TextSecondary
                    }
                )
            }
        }

        if (state.lastUploadAt > 0L) {

            Text(
                text = "마지막 서버 저장: " +
                    formatCctvTime(state.lastUploadAt),

                color = DeskColors.TextSecondary,
                fontSize = 12.sp
            )
        }

        state.lastError?.let { error ->

            Text(
                text = error,
                color = DeskColors.Yellow,
                fontSize = 12.sp,
                lineHeight = 18.sp
            )
        }

        }

        // -----------------------------------------------------
        // Recent events
        // -----------------------------------------------------

        HorizontalDivider(color = DeskColors.Border)

        Row(
            modifier = Modifier.fillMaxWidth(),

            verticalAlignment = Alignment.CenterVertically,

            horizontalArrangement =
                Arrangement.spacedBy(8.dp)
        ) {

            Text(
                text = "최근 감지 로그",

                modifier = Modifier.weight(1f),

                color = DeskColors.TextPrimary,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold
            )

            Text(
                text = "${state.serverEvents.size} / 20",
                color = DeskColors.TextSecondary,
                fontSize = 12.sp
            )

            if (state.serverEvents.size > 3) {

                TextButton(
                    onClick = {

                        showEventLogDialog = true
                    }
                ) {

                    Text(
                        text = "상세 내역 보기",
                        color = DeskColors.Green,
                        fontSize = 12.sp,
                        maxLines = 1
                    )
                }
            }
        }

        if (state.serverEvents.isEmpty()) {

            Text(
                text = if (state.serverEventsLoadedAt == 0L) "서버 감지 로그를 불러오는 중…" else "아직 감지된 움직임이 없습니다.",

                color = DeskColors.TextSecondary,
                fontSize = 13.sp,

                modifier = Modifier.padding(
                    vertical = 12.dp
                )
            )

        } else {

            Column(
                verticalArrangement =
                    Arrangement.spacedBy(8.dp)
            ) {

                state.serverEvents.take(3).forEach { event ->

                    key(event.id, event.imageUrl) {
                        CctvEventItem(event, repository, thumbnails) {
                            selectedSnapshot = event
                        }
                    }
                }
            }
        }

        // -----------------------------------------------------
        // Privacy and lifecycle information
        // -----------------------------------------------------

        if (canCapture) {
        Text(
            text = "움직임 감지 시 사진과 로그를 홈서버에 " +
                "저장합니다. 앱 자체의 경고음이나 알림은 " +
                "사용하지 않습니다.",

            color = DeskColors.TextSecondary,
            fontSize = 11.sp,
            lineHeight = 17.sp
        )

        Text(
            text = "집(폰 위치) 근처에 있으면 자동 감시를 켜지 않고, " +
                "폰이 집을 벗어나 블루투스가 60초 이상 끊기면 " +
                "움직임 감시를 시작합니다. 실제 연속 움직임이 " +
                "확인될 때만 촬영·서버 저장합니다.",

            color = DeskColors.TextSecondary,
            fontSize = 11.sp,
            lineHeight = 17.sp
        )

        Text(
            text = "앱이 백그라운드로 전환되면 감시가 " +
                "일시 중지됩니다. 촬영되는 사람에게 감시 " +
                "및 사진 저장 사실을 안내하세요.",

            color = DeskColors.TextSecondary,
            fontSize = 11.sp,
            lineHeight = 17.sp
        )
        }
    }

    if (showEventLogDialog) {

        Dialog(
            onDismissRequest = {

                showEventLogDialog = false
            },

            properties = DialogProperties(
                usePlatformDefaultWidth = false
            )
        ) {

            Surface(
                modifier = Modifier.fillMaxSize(),

                color = DeskColors.Background,
                contentColor = DeskColors.TextPrimary
            ) {

                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(16.dp)
                ) {

                    Row(
                        modifier = Modifier.fillMaxWidth(),

                        verticalAlignment =
                            Alignment.CenterVertically,

                        horizontalArrangement =
                            Arrangement.spacedBy(12.dp)
                    ) {

                        Text(
                            text = "감시 로그 전체",

                            modifier = Modifier.weight(1f),

                            color = DeskColors.TextPrimary,
                            fontSize = 22.sp,
                            fontWeight = FontWeight.Bold
                        )

                        Text(
                            text = "${state.serverEvents.size} / 20",

                            color = DeskColors.TextSecondary,
                            fontSize = 13.sp
                        )

                        TextButton(
                            onClick = {

                                showEventLogDialog = false
                            }
                        ) {

                            Text(
                                text = "닫기",
                                color = DeskColors.Green,
                                fontSize = 14.sp,
                                fontWeight =
                                    FontWeight.SemiBold
                            )
                        }
                    }

                    HorizontalDivider(
                        color = DeskColors.Border
                    )

                    Spacer(
                        modifier = Modifier.height(12.dp)
                    )

                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .verticalScroll(
                                rememberScrollState()
                            ),

                        verticalArrangement =
                            Arrangement.spacedBy(8.dp)
                    ) {

                        if (state.serverEvents.isEmpty()) {

                            Text(
                                text =
                                    if (state.serverEventsLoadedAt == 0L) "서버 감지 로그를 불러오는 중…" else "아직 감지된 움직임이 없습니다.",

                                color =
                                    DeskColors.TextSecondary,

                                fontSize = 13.sp,

                                modifier = Modifier.padding(
                                    vertical = 12.dp
                                )
                            )

                        } else {

                            state.serverEvents.forEach { event ->

                                key(event.id, event.imageUrl) {
                                    CctvEventItem(event, repository, thumbnails) {
                                        selectedSnapshot = event
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    selectedSnapshot?.let { event ->
        if (repository != null) {
            CctvSnapshotDialog(repository, event) { selectedSnapshot = null }
        }
    }

    if (canCapture && showDeviceDialog) {

        CctvDeviceDialog(
            devices = devices,

            selectedAddress = state.targetDeviceAddress,

            onSelect = { device ->

                onSelectDevice(device)
                showDeviceDialog = false
            },

            onRefresh = onRefreshDevices,

            onDismiss = {

                showDeviceDialog = false
            }
        )
    }
}

// -------------------------------------------------------------
// CCTV 감지 알림 안내
// -------------------------------------------------------------

/**
 * 서버에서 발송하는 CCTV 감지 알림의 구독을 안내한다.
 *
 * 토픽은 인증된 서버 응답에서 전달받으며,
 * 관제탑 앱은 별도의 알림 수신 서비스를 실행하지 않는다.
 */
@Composable
private fun CctvNtfyCard(topic: String) {

    val context = LocalContext.current

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(
                color = DeskColors.SurfaceVariant,
                shape = RoundedCornerShape(10.dp)
            )
            .border(
                width = 1.dp,
                color = DeskColors.Border,
                shape = RoundedCornerShape(10.dp)
            )
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {

        Text(
            text = "CCTV 감지 알림",
            color = DeskColors.TextPrimary,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold
        )

        Text(
            text = "CCTV 감지 알림은 ntfy 앱으로 받습니다",
            color = DeskColors.TextSecondary,
            fontSize = 13.sp,
            lineHeight = 19.sp
        )

        if (topic.isNotBlank()) {

            Text(
                text = "토픽: $topic",
                color = DeskColors.TextSecondary,
                fontSize = 11.sp,
                lineHeight = 16.sp
            )

            OutlinedButton(
                onClick = {

                    val encodedTopic = Uri.encode(topic)
                    val appUri = Uri.parse(
                        "ntfy://ntfy.sh/$encodedTopic"
                    )
                    val webUri = Uri.parse(
                        "https://ntfy.sh/$encodedTopic"
                    )

                    try {
                        // ntfy 앱에서 해당 토픽을 연다.
                        context.startActivity(
                            Intent(
                                Intent.ACTION_VIEW,
                                appUri
                            )
                        )
                    } catch (_: ActivityNotFoundException) {
                        // ntfy 앱이 없으면 웹 페이지를 연다.
                        try {
                            context.startActivity(
                                Intent(
                                    Intent.ACTION_VIEW,
                                    webUri
                                )
                            )
                        } catch (_: ActivityNotFoundException) {
                            Toast.makeText(
                                context,
                                "ntfy 앱 또는 브라우저를 설치해 주세요.",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(text = "ntfy에서 열기")
            }

        } else {

            Text(
                text = "서버에서 토픽을 불러오는 중",
                color = DeskColors.Yellow,
                fontSize = 12.sp,
                lineHeight = 18.sp
            )
        }
    }
}

// -------------------------------------------------------------
// Bluetooth device selection dialog
// -------------------------------------------------------------

@Composable
private fun CctvDeviceDialog(
    devices: List<CctvDevice>,
    selectedAddress: String,
    onSelect: (CctvDevice) -> Unit,
    onRefresh: () -> Unit,
    onDismiss: () -> Unit
) {

    var pendingAddress by remember(selectedAddress) {

        mutableStateOf(selectedAddress)
    }

    val selectedDevice = devices.firstOrNull {

        it.address.equals(
            pendingAddress,
            ignoreCase = true
        )
    }

    AlertDialog(
        onDismissRequest = onDismiss,

        containerColor = DeskColors.Surface,
        titleContentColor = DeskColors.TextPrimary,
        textContentColor = DeskColors.TextSecondary,

        title = {

            Text(
                text = "기준 블루투스 기기 선택",
                fontWeight = FontWeight.Bold
            )
        },

        text = {

            Column(
                verticalArrangement =
                    Arrangement.spacedBy(12.dp)
            ) {

                Text(
                    text = "안드로이드 블루투스 설정에서 " +
                        "미리 페어링된 기기를 선택하세요.",

                    fontSize = 13.sp,
                    lineHeight = 19.sp
                )

                if (devices.isEmpty()) {

                    Text(
                        text = "페어링된 기기가 없습니다. " +
                            "블루투스 활성화 및 권한을 확인하세요.",

                        color = DeskColors.Yellow,
                        fontSize = 13.sp,
                        lineHeight = 19.sp
                    )

                } else {

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 280.dp)
                            .verticalScroll(
                                rememberScrollState()
                            ),

                        verticalArrangement =
                            Arrangement.spacedBy(6.dp)
                    ) {

                        devices.forEach { device ->

                            val selected =
                                device.address.equals(
                                    pendingAddress,
                                    ignoreCase = true
                                )

                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(
                                        DeskColors.SurfaceVariant,
                                        RoundedCornerShape(
                                            8.dp
                                        )
                                    )
                                    .clickable {
                                        pendingAddress =
                                            device.address
                                    }
                                    .padding(8.dp),

                                verticalAlignment =
                                    Alignment.CenterVertically
                            ) {

                                RadioButton(
                                    selected = selected,
                                    onClick = null,

                                    colors =
                                        RadioButtonDefaults
                                            .colors(
                                                selectedColor =
                                                    DeskColors.Green,

                                                unselectedColor =
                                                    DeskColors
                                                        .TextSecondary
                                            )
                                )

                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .padding(start = 10.dp)
                                ) {

                                    Text(
                                        text = device.name,

                                        color = DeskColors
                                            .TextPrimary,

                                        fontWeight =
                                            FontWeight.SemiBold,

                                        fontSize = 14.sp
                                    )

                                    Text(
                                        text = device.address,

                                        color = DeskColors
                                            .TextSecondary,

                                        fontSize = 11.sp
                                    )
                                }
                            }
                        }
                    }
                }

                OutlinedButton(
                    onClick = onRefresh,
                    modifier = Modifier.fillMaxWidth()
                ) {

                    Text(text = "기기 목록 새로고침")
                }
            }
        },

        confirmButton = {

            TextButton(
                enabled = selectedDevice != null,

                onClick = {

                    selectedDevice?.let(onSelect)
                }
            ) {

                Text(
                    text = "선택",

                    color = if (selectedDevice != null) {
                        DeskColors.Green
                    } else {
                        DeskColors.TextSecondary
                    }
                )
            }
        },

        dismissButton = {

            TextButton(onClick = onDismiss) {

                Text(
                    text = "취소",
                    color = DeskColors.TextSecondary
                )
            }
        }
    )
}

// -------------------------------------------------------------
// Event item
// -------------------------------------------------------------

@Composable
private fun CctvEventItem(
    event: CctvServerEvent,
    repository: CctvRepository?,
    thumbnails: MutableMap<String, Bitmap>,
    onClick: () -> Unit
) {
    val cacheKey = event.id + ":" + event.imageUrl
    var thumbnail by remember(cacheKey, repository) { mutableStateOf(thumbnails[cacheKey]) }
    LaunchedEffect(cacheKey, repository) {
        if (thumbnail == null && event.imageUrl.isNotBlank()) {
            val original = repository?.loadSnapshot(event)
            if (original != null) {
                val scale = minOf(1f, 160f / maxOf(original.width, original.height))
                val small = Bitmap.createScaledBitmap(original,
                    (original.width * scale).toInt().coerceAtLeast(1),
                    (original.height * scale).toInt().coerceAtLeast(1), true)
                if (small !== original) original.recycle()
                if (thumbnails.size >= 20) thumbnails.keys.firstOrNull()?.let { thumbnails.remove(it) }
                thumbnails[cacheKey] = small
                thumbnail = small
            }
        }
    }
    Row(
        modifier = Modifier.fillMaxWidth()
            .background(DeskColors.SurfaceVariant, RoundedCornerShape(8.dp))
            .clickable(enabled = repository != null, onClick = onClick)
            .padding(10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        thumbnail?.let {
            Image(it.asImageBitmap(), "감지 사진", Modifier.size(72.dp), contentScale = ContentScale.Crop)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(formatCctvTime(event.timestamp), color = DeskColors.TextPrimary,
                fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            Text(event.note, color = DeskColors.TextSecondary, fontSize = 12.sp)
            Text("감지 강도 " + String.format(Locale.KOREA, "%.1f%%", event.score * 100f),
                color = DeskColors.Yellow, fontSize = 12.sp)
        }
        CctvStatusBadge("서버 저장 완료", DeskColors.Green)
    }
}

@Composable
private fun DeskCctvStatusCard(state: CctvState) {
    val desk = state.deskState
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) { now = System.currentTimeMillis(); delay(1000L) }
    }
    Column(
        Modifier.fillMaxWidth().background(DeskColors.SurfaceVariant, RoundedCornerShape(10.dp)).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text("토스 프론트(거치대)", color = DeskColors.TextPrimary, fontWeight = FontWeight.Bold)
        if (desk == null) {
            Text("거치대 상태를 불러오는 중", color = DeskColors.TextSecondary)
        } else {
            if (now - desk.receivedAt > 90_000L) {
                Text("상태 갱신 지연 · 마지막 수신 기준", color = DeskColors.Yellow)
            }
            Text(if (desk.monitoring) "감시 중" else "감시 중지", color = if (desk.monitoring) DeskColors.Green else DeskColors.TextSecondary)
            Text(if (desk.cameraRunning) "카메라 작동 중" else "카메라 중지", color = DeskColors.TextPrimary)
            Text("마지막 갱신: ${formatCctvTime(desk.receivedAt)}", color = DeskColors.TextSecondary)
            Text("기준 기기: ${desk.targetDeviceName.ifBlank { "미설정" }}", color = DeskColors.TextSecondary)
        }
    }
}

// -------------------------------------------------------------
// UI helpers
// -------------------------------------------------------------

@Composable
private fun CctvStatusBadge(
    text: String,
    color: Color
) {

    Box(
        modifier = Modifier
            .background(
                color = color.copy(alpha = 0.12f),
                shape = RoundedCornerShape(6.dp)
            )
            .padding(
                horizontal = 8.dp,
                vertical = 4.dp
            )
    ) {

        Text(
            text = text,
            color = color,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold
        )
    }
}

@Composable
private fun CctvMetric(
    title: String,
    value: String,
    color: Color
) {

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(
                color = DeskColors.SurfaceVariant,
                shape = RoundedCornerShape(8.dp)
            )
            .padding(10.dp),

        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {

        Text(
            text = title,
            color = DeskColors.TextSecondary,
            fontSize = 11.sp
        )

        Text(
            text = value,
            color = color,
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold
        )
    }
}

@Composable
private fun CctvPermissionItem(
    title: String,
    description: String,
    buttonText: String,
    onClick: () -> Unit
) {

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(
                color = DeskColors.Yellow.copy(
                    alpha = 0.08f
                ),
                shape = RoundedCornerShape(8.dp)
            )
            .padding(12.dp)
    ) {

        Text(
            text = title,
            color = DeskColors.Yellow,
            fontWeight = FontWeight.Bold,
            fontSize = 14.sp
        )

        Spacer(modifier = Modifier.height(6.dp))

        Text(
            text = description,
            color = DeskColors.TextSecondary,
            fontSize = 12.sp,
            lineHeight = 18.sp
        )

        Spacer(modifier = Modifier.height(8.dp))

        Button(
            onClick = onClick,

            colors = ButtonDefaults.buttonColors(
                containerColor = DeskColors.Blue,
                contentColor = DeskColors.Background
            )
        ) {

            Text(text = buttonText)
        }
    }
}

@Composable
private fun cctvSwitchColors() = SwitchDefaults.colors(

    checkedThumbColor = DeskColors.Background,
    checkedTrackColor = DeskColors.Green,

    uncheckedThumbColor = DeskColors.TextSecondary,
    uncheckedTrackColor = DeskColors.SurfaceVariant,
    uncheckedBorderColor = DeskColors.Border
)

private fun formatCctvTime(timestamp: Long): String {

    val formatter = SimpleDateFormat(
        "MM/dd HH:mm:ss",
        Locale.KOREA
    ).apply {

        timeZone = TimeZone.getTimeZone("Asia/Seoul")
    }

    return formatter.format(Date(timestamp))
}


@Composable
private fun CctvLiveDialog(repository: CctvRepository, state: CctvState, onClose: () -> Unit) {
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    // The repository recycles its owned frames. Compose draws an independent copy.
    var displayed by remember { mutableStateOf<android.graphics.Bitmap?>(null) }
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    val close by androidx.compose.runtime.rememberUpdatedState(onClose)
    DisposableEffect(repository, owner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_PAUSE) close()
        }
        owner.lifecycle.addObserver(observer)
        repository.startLiveViewer()
        onDispose {
            owner.lifecycle.removeObserver(observer)
            repository.stopLiveViewer()
        }
    }
    LaunchedEffect(repository) {
        repository.liveFrame.collect { bitmap ->
            displayed = if (bitmap == null || bitmap.isRecycled) null else bitmap.copy(android.graphics.Bitmap.Config.ARGB_8888, false)
        }
    }
    LaunchedEffect(Unit) { while (true) { now = System.currentTimeMillis(); delay(1000L) } }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            val frame = displayed
            if (frame != null) {
                CctvZoomImage(frame, "실시간 CCTV", Modifier.fillMaxSize())
            } else {
                Text(state.liveError ?: "실시간 영상 연결 중…", color = Color.White,
                    modifier = Modifier.align(Alignment.Center))
            }
            Column(Modifier.align(Alignment.TopCenter).fillMaxWidth()
                .background(Color.Black.copy(alpha = 0.65f)).statusBarsPadding().padding(horizontal = 12.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("● LIVE · 실시간", color = Color.Red, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    Text(deskClock(now, "HH:mm:ss"), color = Color.White)
                    TextButton(onClick = onClose) { Text("닫기", color = Color.White) }
                }
                Text(if (state.lastLiveFrameAt > 0) "마지막 프레임 ${deskClock(state.lastLiveFrameAt, "HH:mm:ss")}" else "마지막 프레임 —", color = Color.LightGray)
                state.liveError?.let { Text(it, color = Color.Red) }
            }
        }
    }
}

@Composable
private fun CctvSnapshotDialog(
    repository: CctvRepository,
    event: CctvServerEvent,
    onClose: () -> Unit
) {
    var bitmap by remember(event.id, event.imageUrl) { mutableStateOf<Bitmap?>(null) }
    var loading by remember(event.id, event.imageUrl) { mutableStateOf(true) }
    LaunchedEffect(repository, event.id, event.imageUrl) {
        loading = true
        bitmap = repository.loadSnapshot(event)
        loading = false
    }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            val image = bitmap
            when {
                loading -> CircularProgressIndicator(Modifier.align(Alignment.Center), color = Color.White)
                image != null -> CctvZoomImage(image, "감지 스냅샷", Modifier.fillMaxSize())
                else -> Text("사진을 불러오지 못했습니다.", color = Color.White, modifier = Modifier.align(Alignment.Center))
            }
            Row(Modifier.align(Alignment.TopCenter).fillMaxWidth()
                .background(Color.Black.copy(alpha = 0.65f)).statusBarsPadding().padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text(formatCctvTime(event.timestamp), color = Color.White, modifier = Modifier.weight(1f))
                TextButton(onClick = onClose) { Text("닫기", color = Color.White) }
            }
        }
    }
}

@Composable
private fun CctvZoomImage(bitmap: Bitmap, description: String, modifier: Modifier = Modifier) {
    var scale by remember { mutableStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    fun clamp(value: Offset, zoom: Float, width: Int, height: Int): Offset {
        val x = width * (zoom - 1f) / 2f
        val y = height * (zoom - 1f) / 2f
        return Offset(value.x.coerceIn(-x, x), value.y.coerceIn(-y, y))
    }
    Box(modifier.clipToBounds()
        .pointerInput(Unit) {
            detectTransformGestures { centroid, pan, zoom, _ ->
                val previous = scale
                val next = (previous * zoom).coerceIn(1f, 5f)
                val center = Offset(size.width / 2f, size.height / 2f)
                val ratio = next / previous
                offset = clamp((offset + center - centroid) * ratio + centroid - center + pan,
                    next, size.width, size.height)
                scale = next
            }
        }
        .pointerInput(Unit) {
            detectTapGestures(onDoubleTap = { tap ->
                val next = if (scale > 1f) 1f else 2.5f
                val center = Offset(size.width / 2f, size.height / 2f)
                offset = if (next == 1f) Offset.Zero else clamp((center - tap) * (next - 1f), next, size.width, size.height)
                scale = next
            })
        }) {
        Image(bitmap.asImageBitmap(), contentDescription = description,
            modifier = Modifier.fillMaxSize().graphicsLayer {
                scaleX = scale; scaleY = scale
                translationX = offset.x; translationY = offset.y
            }, contentScale = ContentScale.Fit)
    }
}
