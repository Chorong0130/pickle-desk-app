package com.suin.pickledesk.ui

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Divider
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.suin.pickledesk.data.CalendarSnapshot
import com.suin.pickledesk.data.FavoriteTransit
import com.suin.pickledesk.data.Prefs
import com.suin.pickledesk.data.ScheduleItem
import com.suin.pickledesk.data.TransitProvider
import com.suin.pickledesk.data.TransitRepository
import com.suin.pickledesk.data.TransitStatus
import com.suin.pickledesk.data.TransitStopState
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

private const val TAG = "TransitSection"
private const val TRANSIT_REFRESH_MS = 60_000L

// ---------------------------------------------------------
// HOME: schedule-based transit briefings
// ---------------------------------------------------------

@Composable
fun TransitBriefingCard(
    calendar: CalendarSnapshot,
    schedule: List<ScheduleItem>,
    prefs: Prefs,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val repository = remember(prefs) {
        TransitRepository(context, prefs)
    }
    val favorites by repository.favorites.collectAsState()
    var now by remember { mutableStateOf(System.currentTimeMillis()) }

    LaunchedEffect(Unit) {
        repository.seedDefaultsIfNeeded()
    }

    LaunchedEffect(Unit) {
        while (isActive) {
            now = System.currentTimeMillis()
            delay(TRANSIT_REFRESH_MS)
        }
    }

    val briefings = remember(repository, calendar, schedule, favorites, now) {
        repository.buildBriefings(calendar, now).ifEmpty {
            repository.buildScheduleBriefings(schedule, now)
        }
    }
    val visibleBriefings = briefings.take(2)
    val trackedFavorites = visibleBriefings
        .mapNotNull { it.matched.firstOrNull() }
        .distinctBy { it.id }

    val arrivalStates = rememberTransitArrivals(
        repository = repository,
        favorites = trackedFavorites,
        refreshTick = 0,
        seoulApiKey = prefs.transitSubwayApiKey,
        publicApiKey = prefs.transitPublicApiKey
    )

    DeskCard(
        title = "이동 브리핑",
        modifier = modifier
    ) {
        if (visibleBriefings.isEmpty()) {
            Text(
                text = "다가오는 일정에 맞는 정류장이 없습니다. 정류장/노선을 추가하거나 일정 키워드를 맞춰 보세요.",
                fontSize = 13.sp,
                color = DeskColors.TextSecondary
            )
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                visibleBriefings.forEachIndexed { index, briefing ->
                    if (index > 0) {
                        Divider(color = DeskColors.Border)
                    }

                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        val briefingDate = SimpleDateFormat(
                            "M월 d일 (E)",
                            Locale.KOREAN
                        ).format(Date(briefing.eventStartMillis))

                        val destination = briefing.eventLocation.trim().ifBlank {
                            briefing.eventTitle
                                .substringBefore(" (")
                                .trim()
                        }.ifBlank {
                            "장소 미정"
                        }

                        Text(
                            text = "📅 $briefingDate · $destination 이동 브리핑",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            color = DeskColors.TextPrimary
                        )
                        Text(
                            text = briefing.eventTitle,
                            fontSize = 12.sp,
                            color = DeskColors.TextSecondary
                        )
                        Text(
                            text = "${formatTransitTime(briefing.eventStartMillis)} · " +
                                briefing.eventLocation.ifBlank {
                                    briefing.subtitle.ifBlank { "장소 미정" }
                                },
                            fontSize = 12.sp,
                            color = DeskColors.TextSecondary
                        )

                        val minutes = briefing.minutesUntilStart.coerceAtLeast(0L)
                        val countdownColor = when {
                            minutes < 30L -> DeskColors.Red
                            minutes < 60L -> DeskColors.Yellow
                            else -> DeskColors.TextSecondary
                        }
                        Text(
                            text = "출발까지 ${minutes}분",
                            fontSize = 13.sp,
                            color = countdownColor,
                            fontWeight = FontWeight.Medium
                        )

                        briefing.matched.forEachIndexed { favoriteIndex, favorite ->
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Text(
                                    text = favorite.label,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = DeskColors.TextPrimary
                                )
                                if (favoriteIndex == 0) {
                                    val state = arrivalStates[favorite.id]
                                    if (state?.status == TransitStatus.OK &&
                                        state.arrivals.isNotEmpty()
                                    ) {
                                        val arrival = state.arrivals.first()
                                        Text(
                                            text = listOf(
                                                arrival.routeName.ifBlank { favorite.routeName },
                                                arrival.direction.ifBlank { favorite.direction },
                                                arrival.firstMessage
                                            ).filter { it.isNotBlank() }.joinToString(" · "),
                                            fontSize = 13.sp,
                                            color = DeskColors.Green
                                        )
                                        if (arrival.secondMessage.isNotBlank()) {
                                            Text(
                                                text = arrival.secondMessage,
                                                fontSize = 12.sp,
                                                color = DeskColors.TextSecondary
                                            )
                                        }
                                    } else {
                                        TransitStatusText(state)
                                    }
                                }
                                TransitMapButtons(
                                    favorite = favorite,
                                    outlined = true
                                )
                            }
                        }
                    }
                }

                val remaining = briefings.size - visibleBriefings.size
                if (remaining > 0) {
                    Text(
                        text = "외 ${remaining}건",
                        fontSize = 12.sp,
                        color = DeskColors.TextSecondary
                    )
                }
            }
        }
    }
}

// ---------------------------------------------------------
// WATCH: favorites and real-time arrivals
// ---------------------------------------------------------

@Suppress("UNUSED_PARAMETER")
@Composable
fun TransitFavoritesSection(
    calendar: CalendarSnapshot,
    prefs: Prefs,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val repository = remember(prefs) {
        TransitRepository(context, prefs)
    }
    val favorites by repository.favorites.collectAsState()
    var transitRefreshTick by remember { mutableStateOf(0) }
    var dialogVisible by remember { mutableStateOf(false) }
    var editingFavorite by remember { mutableStateOf<FavoriteTransit?>(null) }

    LaunchedEffect(Unit) {
        repository.seedDefaultsIfNeeded()
    }

    val seoulApiKey = prefs.transitSubwayApiKey
    val publicApiKey = prefs.transitPublicApiKey
    val arrivalStates = rememberTransitArrivals(
        repository = repository,
        favorites = favorites,
        refreshTick = transitRefreshTick,
        seoulApiKey = seoulApiKey,
        publicApiKey = publicApiKey
    )

    DeskCard(
        title = "자주 타는 정류장·노선",
        modifier = modifier,
        trailing = {
            TextButton(onClick = { transitRefreshTick += 1 }) {
                Text(text = "새로고침", fontSize = 12.sp)
            }
        }
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (favorites.isEmpty()) {
                Text(
                    text = "등록된 정류장·노선이 없습니다. 자주 이용하는 정류장이나 노선을 추가해 보세요.",
                    fontSize = 13.sp,
                    color = DeskColors.TextSecondary
                )
            } else {
                favorites.forEachIndexed { index, favorite ->
                    if (index > 0) {
                        Divider(color = DeskColors.Border)
                    }

                    TransitFavoriteRow(
                        favorite = favorite,
                        state = arrivalStates[favorite.id],
                        onEdit = {
                            editingFavorite = favorite
                            dialogVisible = true
                        },
                        onRemove = { repository.removeFavorite(favorite.id) }
                    )
                }
            }

            OutlinedButton(
                onClick = {
                    editingFavorite = null
                    dialogVisible = true
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(text = "+ 정류장/노선 추가", fontSize = 13.sp)
            }

            if (seoulApiKey.isBlank() || publicApiKey.isBlank()) {
                Text(
                    text = "설정(⚙)에서 서울시/공공데이터 API 키를 입력하면 실시간 도착이 표시됩니다.",
                    fontSize = 11.sp,
                    color = DeskColors.TextSecondary
                )
            }
        }
    }

    if (dialogVisible) {
        val original = editingFavorite
        TransitFavoriteDialog(
            initial = original,
            onSave = { favorite ->
                if (original == null) {
                    repository.addFavorite(favorite)
                } else {
                    repository.updateFavorite(favorite)
                }
                dialogVisible = false
                editingFavorite = null
            },
            onDismiss = {
                dialogVisible = false
                editingFavorite = null
            }
        )
    }
}

@Composable
private fun TransitFavoriteRow(
    favorite: FavoriteTransit,
    state: TransitStopState?,
    onEdit: () -> Unit,
    onRemove: () -> Unit
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = favorite.label,
                modifier = Modifier.weight(1f),
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                color = DeskColors.TextPrimary
            )
            TextButton(
                onClick = onRemove,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
            ) {
                Text(text = "✕", color = DeskColors.Red, fontSize = 14.sp)
            }
        }
        Text(
            text = listOf(favorite.stopName, favorite.routeName, favorite.direction)
                .filter { it.isNotBlank() }
                .joinToString(" · "),
            fontSize = 12.sp,
            color = DeskColors.TextSecondary
        )

        if (state?.status == TransitStatus.OK && state.arrivals.isNotEmpty()) {
            state.arrivals.forEach { arrival ->
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    val routeAndDirection = listOf(arrival.routeName, arrival.direction)
                        .filter { it.isNotBlank() }
                        .joinToString(" · ")
                    if (routeAndDirection.isNotBlank()) {
                        Text(
                            text = routeAndDirection,
                            fontSize = 12.sp,
                            color = DeskColors.TextSecondary
                        )
                    }
                    Text(
                        text = arrival.firstMessage.ifBlank { "도착 시간 정보 없음" },
                        fontSize = 14.sp,
                        color = DeskColors.Green
                    )
                    if (arrival.secondMessage.isNotBlank()) {
                        Text(
                            text = arrival.secondMessage,
                            fontSize = 12.sp,
                            color = DeskColors.TextSecondary
                        )
                    }
                    arrival.remainingStops?.let { count ->
                        Text(
                            text = "남은 정거장 $count",
                            fontSize = 12.sp,
                            color = DeskColors.TextSecondary
                        )
                    }
                }
            }
        } else {
            TransitStatusText(state)
        }

        TransitMapButtons(
            favorite = favorite,
            outlined = false,
            onEdit = onEdit
        )
    }
}

@Composable
private fun TransitStatusText(state: TransitStopState?) {
    val status = state?.status ?: TransitStatus.IDLE
    val fallback = when (status) {
        TransitStatus.IDLE -> "실시간 도착 정보를 조회할 준비 중입니다."
        TransitStatus.LOADING -> "실시간 도착 정보를 불러오는 중입니다."
        TransitStatus.OK -> "도착 예정 차량이 없습니다."
        TransitStatus.NO_KEY -> "설정에서 API 키를 입력하면 실시간 도착 시간이 표시됩니다."
        TransitStatus.NO_DATA -> "도착 예정 차량이 없습니다."
        TransitStatus.ERROR -> "실시간 정보를 불러오지 못했습니다. 잠시 후 다시 시도해 주세요."
    }
    val color = when (status) {
        TransitStatus.NO_KEY, TransitStatus.ERROR -> DeskColors.Yellow
        else -> DeskColors.TextSecondary
    }
    Text(
        text = state?.message?.takeIf { it.isNotBlank() } ?: fallback,
        fontSize = 12.sp,
        color = color
    )
}

// ---------------------------------------------------------
// Sequential initial, manual and periodic refresh
// ---------------------------------------------------------

@Composable
private fun rememberTransitArrivals(
    repository: TransitRepository,
    favorites: List<FavoriteTransit>,
    refreshTick: Int,
    seoulApiKey: String,
    publicApiKey: String
): Map<String, TransitStopState> {
    var states by remember(repository, favorites, seoulApiKey, publicApiKey) {
        mutableStateOf<Map<String, TransitStopState>>(emptyMap())
    }

    LaunchedEffect(repository, favorites, refreshTick, seoulApiKey, publicApiKey) {
        if (favorites.isEmpty()) {
            states = emptyMap()
            return@LaunchedEffect
        }

        while (isActive) {
            states = favorites.associate { favorite ->
                favorite.id to TransitStopState(
                    favoriteId = favorite.id,
                    status = TransitStatus.LOADING
                )
            }

            for (favorite in favorites) {
                ensureActive()
                val result = repository.loadArrivals(favorite)
                // The repository converts exceptions into states. Do not
                // publish a late result after this effect has been cancelled.
                ensureActive()
                states = states + (favorite.id to result)
            }

            delay(TRANSIT_REFRESH_MS)
        }
    }

    return states
}

// ---------------------------------------------------------
// Add/edit favorite dialog
// ---------------------------------------------------------

@Composable
private fun TransitFavoriteDialog(
    initial: FavoriteTransit?,
    onSave: (FavoriteTransit) -> Unit,
    onDismiss: () -> Unit
) {
    var label by remember(initial) { mutableStateOf(initial?.label.orEmpty()) }
    var provider by remember(initial) {
        mutableStateOf(initial?.provider ?: TransitProvider.SEOUL_BUS)
    }
    var stopId by remember(initial) { mutableStateOf(initial?.stopId.orEmpty()) }
    var stopName by remember(initial) { mutableStateOf(initial?.stopName.orEmpty()) }
    var routeName by remember(initial) { mutableStateOf(initial?.routeName.orEmpty()) }
    var direction by remember(initial) { mutableStateOf(initial?.direction.orEmpty()) }
    var keywords by remember(initial) {
        mutableStateOf(initial?.keywords?.joinToString(", ").orEmpty())
    }
    var destination by remember(initial) { mutableStateOf(initial?.destination.orEmpty()) }
    var cityCode by remember(initial) { mutableStateOf(initial?.cityCode ?: "25") }

    val stopIdLabel = when (provider) {
        TransitProvider.SEOUL_BUS -> "정류장 ID (arsId, 5자리)"
        TransitProvider.TAGO_BUS -> "정류장 ID (nodeId)"
        TransitProvider.SEOUL_SUBWAY -> "역명 (예: 시청)"
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(text = if (initial == null) "정류장/노선 추가" else "정류장/노선 수정")
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                TransitTextField(label, { label = it }, "이름")

                Text(
                    text = "교통 정보 제공 기관",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = DeskColors.TextPrimary
                )
                TransitProvider.values().forEach { option ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .selectable(
                                selected = provider == option,
                                onClick = { provider = option },
                                role = Role.RadioButton
                            ),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(
                            selected = provider == option,
                            onClick = null
                        )
                        Text(
                            text = transitProviderLabel(option),
                            fontSize = 13.sp,
                            color = DeskColors.TextPrimary
                        )
                    }
                }

                TransitTextField(stopId, { stopId = it }, stopIdLabel)
                if (stopId.isBlank()) {
                    Text(
                        text = "ID가 없어도 저장할 수 있지만 실시간 조회에는 ID 또는 역명이 필요합니다.",
                        fontSize = 11.sp,
                        color = DeskColors.TextSecondary
                    )
                }
                TransitTextField(stopName, { stopName = it }, "정류장명")
                TransitTextField(routeName, { routeName = it }, "노선명")
                TransitTextField(direction, { direction = it }, "방향/메모")
                TransitTextField(keywords, { keywords = it }, "매칭 키워드 (쉼표 구분)")
                TransitTextField(destination, { destination = it }, "목적지 (길찾기)")
                if (provider == TransitProvider.TAGO_BUS) {
                    TransitTextField(cityCode, { cityCode = it }, "TAGO 도시코드")
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val cleanStopName = stopName.trim()
                    val cleanRouteName = routeName.trim()
                    val cleanLabel = label.trim().ifBlank {
                        "$cleanStopName $cleanRouteName".trim()
                    }
                    onSave(
                        FavoriteTransit(
                            id = initial?.id ?: UUID.randomUUID().toString(),
                            label = cleanLabel,
                            provider = provider,
                            stopId = stopId.trim(),
                            stopName = cleanStopName,
                            routeName = cleanRouteName,
                            direction = direction.trim(),
                            keywords = keywords.split(",")
                                .map { it.trim() }
                                .filter { it.isNotEmpty() },
                            destination = destination.trim(),
                            cityCode = cityCode.trim().ifBlank { "25" }
                        )
                    )
                }
            ) {
                Text(text = "저장")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = "취소")
            }
        }
    )
}

@Composable
private fun TransitTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = Modifier.fillMaxWidth(),
        label = { Text(text = label) },
        singleLine = true
    )
}

private fun transitProviderLabel(provider: TransitProvider): String = when (provider) {
    TransitProvider.SEOUL_BUS -> "서울버스"
    TransitProvider.TAGO_BUS -> "공공데이터 버스(TAGO)"
    TransitProvider.SEOUL_SUBWAY -> "서울 지하철"
}

// ---------------------------------------------------------
// Map search intents and formatting
// ---------------------------------------------------------

@Composable
private fun TransitMapButtons(
    favorite: FavoriteTransit,
    outlined: Boolean,
    onEdit: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val destination = favorite.destination.ifBlank { favorite.stopName }
    val padding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        if (outlined) {
            OutlinedButton(
                onClick = { openNaverMap(context, destination) },
                contentPadding = padding
            ) {
                Text(text = "네이버지도", fontSize = 12.sp)
            }
            OutlinedButton(
                onClick = { openKakaoMap(context, destination) },
                contentPadding = padding
            ) {
                Text(text = "카카오맵", fontSize = 12.sp)
            }
        } else {
            TextButton(
                onClick = { openNaverMap(context, destination) },
                contentPadding = padding
            ) {
                Text(text = "네이버지도", fontSize = 12.sp)
            }
            TextButton(
                onClick = { openKakaoMap(context, destination) },
                contentPadding = padding
            ) {
                Text(text = "카카오맵", fontSize = 12.sp)
            }
        }
        if (onEdit != null) {
            TextButton(onClick = onEdit, contentPadding = padding) {
                Text(text = "수정", fontSize = 12.sp)
            }
        }
    }
}

private fun openNaverMap(context: Context, destination: String) {
    try {
        if (destination.isBlank()) {
            showMapError(context)
            return
        }
        val encoded = URLEncoder.encode(destination.trim(), "UTF-8")
        val pathEncoded = encoded.replace("+", "%20")
        openTransitMap(
            context = context,
            appUrl = "nmap://search?query=$encoded",
            webUrl = "https://map.naver.com/p/search/$pathEncoded"
        )
    } catch (e: Exception) {
        Log.w(TAG, "네이버지도 실행 실패: ${e.javaClass.simpleName}")
        showMapError(context)
    }
}

private fun openKakaoMap(context: Context, destination: String) {
    try {
        if (destination.isBlank()) {
            showMapError(context)
            return
        }
        val encoded = URLEncoder.encode(destination.trim(), "UTF-8")
        openTransitMap(
            context = context,
            appUrl = "kakaomap://search?q=$encoded",
            webUrl = "https://map.kakao.com/?q=$encoded"
        )
    } catch (e: Exception) {
        Log.w(TAG, "카카오맵 실행 실패: ${e.javaClass.simpleName}")
        showMapError(context)
    }
}

private fun openTransitMap(context: Context, appUrl: String, webUrl: String) {
    try {
        launchTransitMapIntent(context, appUrl)
    } catch (_: ActivityNotFoundException) {
        launchTransitMapIntent(context, webUrl)
    }
}

private fun launchTransitMapIntent(context: Context, url: String) {
    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
    if (context !is Activity) {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    context.startActivity(intent)
}

private fun showMapError(context: Context) {
    try {
        Toast.makeText(context, "지도 앱을 열 수 없습니다.", Toast.LENGTH_SHORT).show()
    } catch (e: Exception) {
        Log.w(TAG, "지도 오류 안내 실패: ${e.javaClass.simpleName}")
    }
}

private fun formatTransitTime(millis: Long): String {
    return SimpleDateFormat("HH:mm", Locale.KOREA).format(Date(millis))
}
