package com.suin.pickledesk.ui

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Divider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.suin.pickledesk.data.CalendarSnapshot
import com.suin.pickledesk.data.FavoriteTransit
import com.suin.pickledesk.data.Prefs
import com.suin.pickledesk.data.ScheduleItem
import com.suin.pickledesk.data.TransitNextSchedule
import com.suin.pickledesk.data.TransitProvider
import com.suin.pickledesk.data.TransitRepository
import com.suin.pickledesk.data.TransitSearchResult
import com.suin.pickledesk.data.TransitStatus
import com.suin.pickledesk.data.TransitStopState
import com.suin.pickledesk.data.TransitTripBriefing
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive

private const val TAG = "TransitSection"
private const val TRANSIT_REFRESH_MS = 60_000L
private const val TRANSIT_CLOCK_MS = 30_000L

private const val TRANSIT_FAVORITES_REFRESH_MS = 600_000L
private const val TRANSIT_WINDOW_BEFORE_MS = 90L * 60_000L
private const val TRANSIT_WINDOW_AFTER_MS = 5L * 60_000L
private const val TRANSIT_DAILY_AUTO_LIMIT = 450

private const val TRANSIT_LIMIT_MESSAGE =
    "오늘 자동 조회 한도에 도달했어요 · 새로고침 버튼으로 확인할 수 있어요"

private object TransitAutoQuota {

    private var dateKey: Int = -1
    private var count: Int = 0

    private fun resetIfNeeded() {
        val calendar = Calendar.getInstance()
        val today = calendar.get(Calendar.YEAR) * 1000 +
            calendar.get(Calendar.DAY_OF_YEAR)

        if (dateKey != today) {
            dateKey = today
            count = 0
        }
    }

    @Synchronized
    fun isLimitReached(): Boolean {
        resetIfNeeded()
        return count >= TRANSIT_DAILY_AUTO_LIMIT
    }

    @Synchronized
    fun tryAcquire(): Boolean {
        resetIfNeeded()

        if (count >= TRANSIT_DAILY_AUTO_LIMIT) {
            return false
        }

        count += 1
        return true
    }
}

// Shared by the three cards within the TRANSIT tab only.
private data class TransitUiState(
    val repository: TransitRepository,
    val favorites: List<FavoriteTransit>,
    val arrivals: Map<String, TransitStopState>,
    val missingApiKey: Boolean,
    val onRefresh: () -> Unit,
    val autoLimitReached: Boolean = false
)

private data class TransitPollingState(
    val arrivals: Map<String, TransitStopState>,
    val autoLimitReached: Boolean
)

private val LocalTransitUiState = compositionLocalOf<TransitUiState?> { null }

@Composable
private fun rememberTransitRepository(prefs: Prefs): TransitRepository {
    val context = LocalContext.current.applicationContext
    val repository = remember(context, prefs) {
        TransitRepository(context, prefs)
    }
    LaunchedEffect(repository) {
        repository.seedDefaultsIfNeeded()
    }
    return repository
}

@Composable
private fun rememberTransitNow(): Long {
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (isActive) {
            now = System.currentTimeMillis()
            delay(TRANSIT_CLOCK_MS)
        }
    }
    return now
}

// Keep the existing calendar-first, status.json fallback policy.
@Composable
private fun rememberTransitBriefings(
    repository: TransitRepository,
    calendar: CalendarSnapshot,
    schedule: List<ScheduleItem>,
    favorites: List<FavoriteTransit>,
    now: Long
): List<TransitTripBriefing> {
    return remember(repository, calendar, schedule, favorites, now) {
        repository.buildBriefings(calendar, now).ifEmpty {
            repository.buildScheduleBriefings(schedule, now)
        }.sortedBy { it.eventStartMillis }
    }
}

@Composable
private fun rememberTransitScreenInteractive(): Boolean {
    val context = LocalContext.current.applicationContext
    val powerManager = remember(context) {
        context.getSystemService(Context.POWER_SERVICE) as PowerManager
    }

    var interactive by remember(powerManager) {
        mutableStateOf(powerManager.isInteractive)
    }

    DisposableEffect(context, powerManager) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(
                context: Context?,
                intent: Intent?
            ) {
                when (intent?.action) {
                    Intent.ACTION_SCREEN_OFF -> {
                        interactive = false
                    }

                    Intent.ACTION_SCREEN_ON -> {
                        interactive = powerManager.isInteractive
                    }
                }
            }
        }

        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.registerReceiver(
                receiver,
                filter,
                Context.RECEIVER_NOT_EXPORTED
            )
        } else {
            context.registerReceiver(receiver, filter)
        }

        interactive = powerManager.isInteractive

        onDispose {
            context.unregisterReceiver(receiver)
        }
    }

    return interactive
}

@Composable
private fun rememberTransitUiState(
    repository: TransitRepository,
    favorites: List<FavoriteTransit>,
    tracked: List<FavoriteTransit>,
    prefs: Prefs,
    isActive: Boolean = false,
    departMillis: Long? = null,
    allowManual: Boolean = true
): TransitUiState {
    var refreshTick by remember(repository) {
        mutableStateOf(0)
    }

    val seoulApiKey = prefs.transitSubwayApiKey
    val publicApiKey = prefs.transitPublicApiKey

    val polling = rememberTransitArrivals(
        repository = repository,
        favorites = favorites,
        tracked = tracked,
        refreshTick = refreshTick,
        seoulApiKey = seoulApiKey,
        publicApiKey = publicApiKey,
        isActive = isActive,
        departMillis = departMillis,
        allowManual = allowManual
    )

    return TransitUiState(
        repository = repository,
        favorites = favorites,
        arrivals = polling.arrivals,
        missingApiKey = seoulApiKey.isBlank() ||
            publicApiKey.isBlank(),
        onRefresh = { refreshTick += 1 },
        autoLimitReached = polling.autoLimitReached
    )
}

// Owns one repository, one favorite subscription and one polling effect.
// The trailing content receives the same state via CompositionLocal.
@Composable
fun TransitTripBriefingSection(
    calendar: CalendarSnapshot,
    schedule: List<ScheduleItem>,
    prefs: Prefs,
    modifier: Modifier = Modifier,
    isActive: Boolean = false,
    favoritesContent: @Composable () -> Unit = {
        TransitFavoritesSection(calendar = calendar, prefs = prefs)
    }
) {
    val repository = rememberTransitRepository(prefs)
    val favorites by repository.favorites.collectAsState()
    val now = rememberTransitNow()

    val briefings = rememberTransitBriefings(
        repository = repository,
        calendar = calendar,
        schedule = schedule,
        favorites = favorites,
        now = now
    )

    val primary = briefings.firstOrNull()

    val nextSchedule = remember(
        repository,
        schedule,
        primary,
        now,
        briefings.size
    ) {
        if (briefings.size > 1) null
        else repository.nextScheduleAfter(
            schedule = schedule,
            afterMillis = primary?.eventStartMillis ?: now,
            now = now
        )
    }

    val tracked = remember(repository, primary, favorites) {
        primary?.let {
            repository.trackingStopsFor(it, favorites)
                .distinctBy { favorite -> favorite.id }
                .take(2)
        }.orEmpty()
    }

    val uiState = rememberTransitUiState(
        repository = repository,
        favorites = favorites,
        tracked = tracked,
        prefs = prefs,
        isActive = isActive,
        departMillis = primary?.departMillis,
        allowManual = isActive
    )

    TransitScheduleCard(
        briefings = briefings,
        nextSchedule = nextSchedule,
        now = now,
        modifier = modifier
    )

    TransitRealtimeCard(
        tracked = tracked,
        arrivalStates = uiState.arrivals,
        onRefresh = uiState.onRefresh,
        autoLimitReached = uiState.autoLimitReached
    )

    CompositionLocalProvider(LocalTransitUiState provides uiState) {
        favoritesContent()
    }
}

// Compatibility entry point for any remaining older call sites.
// The TRANSIT tab must use TransitTripBriefingSection instead.
@Composable
fun TransitBriefingCard(
    calendar: CalendarSnapshot,
    schedule: List<ScheduleItem>,
    prefs: Prefs,
    modifier: Modifier = Modifier
) {
    val repository = rememberTransitRepository(prefs)
    val favorites by repository.favorites.collectAsState()
    val now = rememberTransitNow()
    val briefings = rememberTransitBriefings(
        repository, calendar, schedule, favorites, now
    )
    TransitScheduleCard(
        briefings = briefings,
        nextSchedule = null,
        now = now,
        modifier = modifier
    )
}

// ---------------------------------------------------------
// Card 1: schedule and recommended departure
// ---------------------------------------------------------

@Composable
private fun TransitScheduleCard(
    briefings: List<TransitTripBriefing>,
    nextSchedule: TransitNextSchedule?,
    now: Long,
    modifier: Modifier = Modifier
) {
    DeskCard(
        title = "📅 일정 이동 브리핑",
        modifier = modifier
    ) {
        val primary = briefings.firstOrNull()
        if (primary == null) {
            Text(
                text = "다가오는 이동 일정이 없습니다.",
                fontSize = 13.sp,
                color = DeskColors.TextSecondary
            )
        } else {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(IntrinsicSize.Min)
            ) {
                Column(
                    modifier = Modifier
                        .weight(0.6f)
                        .padding(end = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    TransitPrimaryBriefing(primary, now)
                }
                Box(
                    Modifier
                        .width(1.dp)
                        .fillMaxHeight()
                        .background(DeskColors.Border)
                )
                Column(
                    modifier = Modifier
                        .weight(0.4f)
                        .padding(start = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    TransitNextBriefing(
                        briefing = briefings.getOrNull(1),
                        fallback = nextSchedule
                    )
                }
            }
        }
    }
}

private fun briefingDestination(briefing: TransitTripBriefing): String {
    return briefing.eventLocation.trim().ifBlank {
        briefing.eventTitle.substringBefore(" (").trim()
    }
}

private fun formatTransitDate(millis: Long): String {
    return SimpleDateFormat("M월 d일 (E)", Locale.KOREAN)
        .format(Date(millis))
}

private fun transitBreakdownText(briefing: TransitTripBriefing): String {
    val plan = briefing.plan
    if (plan != null && plan.hasBreakdown) {
        return buildList {
            add("총 ${plan.totalMinutes}분")
            if (plan.walkMinutes > 0) add("도보 ${plan.walkMinutes}분")
            if (plan.transferMinutes > 0) add("환승 ${plan.transferMinutes}분")
            if (plan.rideMinutes > 0) add("탑승 ${plan.rideMinutes}분")
            if (plan.bufferMinutes > 0) add("여유 ${plan.bufferMinutes}분")
        }.joinToString(" · ")
    }
    val source = if (briefing.matched.any { it.travelMinutes > 0 }) {
        "즐겨찾기 설정"
    } else {
        "기본값"
    }
    return "이동 약 ${briefing.travelMinutes}분($source)"
}

@Composable
private fun TransitPrimaryBriefing(
    briefing: TransitTripBriefing,
    now: Long
) {
    val destination = briefingDestination(briefing)
    val minutes = briefing.minutesUntilDeparture
    val departureColor = if (briefing.departMillis > now) {
        DeskColors.Green
    } else {
        DeskColors.Red
    }
    val countdownColor = when {
        minutes < 15L -> DeskColors.Red
        minutes < 40L -> DeskColors.Yellow
        else -> DeskColors.TextSecondary
    }
    Text(
        text = formatTransitDate(briefing.eventStartMillis),
        fontSize = 11.sp,
        color = DeskColors.TextSecondary
    )
    Text(
        text = destination.ifBlank { "장소 미정" },
        fontSize = 14.sp,
        fontWeight = FontWeight.Bold,
        color = DeskColors.TextPrimary,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis
    )
    Text(
        text = buildAnnotatedString {
            withStyle(SpanStyle(color = departureColor)) {
                append("${formatTransitTime(briefing.departMillis)} 출발")
            }
            append(" → ${formatTransitTime(briefing.eventStartMillis)} 도착")
        },
        fontSize = 15.sp,
        fontWeight = FontWeight.Bold,
        color = DeskColors.TextPrimary
    )
    Text(
        text = if (minutes > 0L) {
            "출발까지 ${minutes}분"
        } else {
            "출발 시각이 ${-minutes}분 지났어요"
        },
        fontSize = 13.sp,
        color = countdownColor
    )
    if (!briefing.hasExplicitTime) {
        Text(
            text = "시간 미정 · ${formatTransitTime(briefing.eventStartMillis)} 기준",
            fontSize = 10.sp,
            color = DeskColors.TextSecondary
        )
    }
    Text(
        text = transitBreakdownText(briefing),
        fontSize = 10.sp,
        color = DeskColors.TextSecondary
    )
    if (briefing.subtitle.isNotBlank()) {
        Text(
            text = briefing.subtitle,
            fontSize = 10.sp,
            color = DeskColors.TextSecondary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
    TransitMapButtons(destination = destination, outlined = true)
}

@Composable
private fun TransitNextBriefing(
    briefing: TransitTripBriefing?,
    fallback: TransitNextSchedule?
) {
    Text(
        text = "다음 일정",
        fontSize = 10.sp,
        color = DeskColors.TextSecondary
    )
    if (briefing == null) {
        if (fallback == null) {
            Text(text = "없음", fontSize = 11.sp, color = DeskColors.TextSecondary)
            return
        }
        Text(
            text = fallback.dateLabel,
            fontSize = 10.sp,
            color = DeskColors.TextSecondary
        )
        Text(
            text = fallback.title,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            color = DeskColors.TextPrimary,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis
        )
        if (fallback.hasExplicitTime) {
            Text(
                text = fallback.timeLabel,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                color = DeskColors.TextPrimary
            )
        } else {
            Text(
                text = "시각 미정",
                fontSize = 11.sp,
                color = DeskColors.TextSecondary
            )
        }
        if (fallback.memo.isNotBlank()) {
            Text(
                text = fallback.memo,
                fontSize = 10.sp,
                color = DeskColors.TextSecondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
        return
    }
    Text(
        text = formatTransitDate(briefing.eventStartMillis),
        fontSize = 10.sp,
        color = DeskColors.TextSecondary
    )
    Text(
        text = briefing.eventTitle.ifBlank { "제목 없음" },
        fontSize = 12.sp,
        fontWeight = FontWeight.Bold,
        color = DeskColors.TextPrimary,
        maxLines = 3,
        overflow = TextOverflow.Ellipsis
    )
    Text(
        text = formatTransitTime(briefing.eventStartMillis),
        fontSize = 13.sp,
        fontWeight = FontWeight.Bold,
        color = DeskColors.TextPrimary
    )
    if (!briefing.hasExplicitTime) {
        Text(text = "기본 시각", fontSize = 10.sp, color = DeskColors.TextSecondary)
    }
    if (briefing.subtitle.isNotBlank()) {
        Text(
            text = briefing.subtitle,
            fontSize = 10.sp,
            color = DeskColors.TextSecondary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}

// ---------------------------------------------------------
// Card 2: real-time vehicles for the primary briefing
// ---------------------------------------------------------

@Composable
private fun TransitRealtimeCard(
    tracked: List<FavoriteTransit>,
    arrivalStates: Map<String, TransitStopState>,
    onRefresh: () -> Unit,
    autoLimitReached: Boolean = false
) {
    DeskCard(
        title = "🚌 실시간 버스",
        trailing = {
            TextButton(onClick = onRefresh) {
                Text(
                    text = "새로고침",
                    fontSize = 12.sp
                )
            }
        }
    ) {
        if (autoLimitReached) {
            Text(
                text = TRANSIT_LIMIT_MESSAGE,
                fontSize = 11.sp,
                color = DeskColors.Yellow
            )
        }

        if (tracked.isEmpty()) {
            Text(
                text = "이동 브리핑에 연결된 노선이 없습니다. 일정에 구간 정보를 넣으면 자동으로 표시됩니다.",
                fontSize = 11.sp,
                color = DeskColors.TextSecondary
            )
        } else {
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                tracked.take(2).forEachIndexed { index, favorite ->
                    if (index > 0) {
                        Divider(color = DeskColors.Border)
                    }

                    TransitTrackedRow(
                        favorite,
                        arrivalStates[favorite.id]
                    )
                }
            }
        }
    }
}

private fun transitLocationText(last: String, next: String, section: String): String {
    val base = when {
        last.isNotBlank() -> "지금 $last 통과"
        section.isNotBlank() -> section
        else -> return ""
    }
    return if (next.isNotBlank()) "$base → 다음 $next" else base
}

@Composable
private fun TransitTrackedRow(favorite: FavoriteTransit, state: TransitStopState?) {
    val arrival = if (state?.status == TransitStatus.OK) {
        state.arrivals.firstOrNull()
    } else {
        null
    }
    val stops = arrival?.stopsBefore
    val header = listOf(
        favorite.routeName.ifBlank { arrival?.routeName.orEmpty() },
        favorite.stopName.ifBlank { favorite.stopId }
    ).filter { it.isNotBlank() }.joinToString(" · ")
        .ifBlank { favorite.label }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = header,
                modifier = Modifier.weight(1f),
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                color = DeskColors.TextPrimary
            )
            if (stops != null) {
                Box(
                    modifier = Modifier
                        .background(DeskColors.SurfaceVariant)
                        .padding(horizontal = 6.dp, vertical = 3.dp)
                ) {
                    Text(
                        text = if (stops == 0) "곧 도착" else "${stops}정거장 전",
                        fontSize = 11.sp,
                        color = DeskColors.Yellow
                    )
                }
            }
        }

        // 동일 노선의 양방향 정류장을 구분하기 위해 방면을 표시한다.
        if (favorite.direction.isNotBlank()) {
            val direction = favorite.direction.trim()
            val directionText = if (direction.endsWith("방면")) {
                direction
            } else {
                "$direction 방면"
            }

            Text(
                text = if (directionText.length > 20) {
                    directionText.take(19) + "…"
                } else {
                    directionText
                },
                fontSize = 11.sp,
                color = DeskColors.TextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        if (arrival == null || state == null) {
            TransitStatusText(state)
        } else {
            Text(
                text = arrival.minutesUntil?.let { minutes ->
                    if (minutes == 0L) "곧 도착" else "${minutes}분 후 도착"
                } ?: arrival.firstMessage.ifBlank { "도착 시간 정보 없음" },
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                color = DeskColors.Green
            )
            if (arrival.secondMessage.isNotBlank()) {
                val second = arrival.secondMessage.replace(
                    Regex("""(\d+)\s*분\s*후"""),
                    "$1분 후"
                )
                Text(
                    text = "다음 $second",
                    fontSize = 11.sp,
                    color = DeskColors.TextSecondary
                )
            }
            val location = transitLocationText(
                arrival.lastStationName,
                arrival.nextStationName,
                arrival.sectionName
            )
            if (location.isNotBlank()) {
                Text(text = location, fontSize = 11.sp, color = DeskColors.TextSecondary)
            }
            if (stops != null) {
                LinearProgressIndicator(
                    progress = 1f - (stops.coerceIn(0, 10) / 10f),
                    modifier = Modifier.fillMaxWidth().height(4.dp),
                    color = DeskColors.Green,
                    trackColor = DeskColors.SurfaceVariant
                )
            }
            val metadata = buildList {
                if (arrival.vehicleLabel.isNotBlank()) {
                    add("차량 ${arrival.vehicleLabel}")
                }
                if (state.updatedAt > 0L) {
                    add("${formatTransitTime(state.updatedAt)} 기준")
                }
            }.joinToString(" · ")
            if (metadata.isNotBlank()) {
                Text(text = metadata, fontSize = 10.sp, color = DeskColors.TextSecondary)
            }
        }
    }
}

// ---------------------------------------------------------
// Card 3: registered favorites and management
// ---------------------------------------------------------

@Suppress("UNUSED_PARAMETER")
@Composable
fun TransitFavoritesSection(
    calendar: CalendarSnapshot,
    prefs: Prefs,
    modifier: Modifier = Modifier
) {
    val shared = LocalTransitUiState.current
    if (shared != null) {
        TransitFavoritesCard(shared, modifier)
    } else {
        // Supports a standalone call outside the TRANSIT tab.
        val repository = rememberTransitRepository(prefs)
        val favorites by repository.favorites.collectAsState()
        val uiState = rememberTransitUiState(repository, favorites, emptyList(), prefs)
        TransitFavoritesCard(uiState, modifier)
    }
}

@Composable
private fun TransitFavoritesCard(
    uiState: TransitUiState,
    modifier: Modifier = Modifier
) {
    val repository = uiState.repository
    val favorites = uiState.favorites
    val arrivalStates = uiState.arrivals
    var dialogVisible by remember(repository) { mutableStateOf(false) }
    var editingFavorite by remember(repository) { mutableStateOf<FavoriteTransit?>(null) }
    var searchDialogVisible by remember(repository) { mutableStateOf(false) }

    DeskCard(
        title = "⭐ 자주 타는 정류장·노선",
        modifier = modifier,
        trailing = {
            TextButton(onClick = uiState.onRefresh) {
                Text(text = "새로고침", fontSize = 12.sp)
            }
        }
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = "등록한 정류장·노선",
                fontSize = 11.sp,
                color = DeskColors.TextSecondary
            )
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
                    searchDialogVisible = true
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(text = "+ 정류장/노선 추가", fontSize = 13.sp)
            }

            if (uiState.missingApiKey) {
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
            repository = repository,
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

    if (searchDialogVisible) {
        TransitSearchDialog(
            repository = repository,
            favorites = favorites,
            onSave = { favorite -> repository.addFavorite(favorite) },
            onManualInput = {
                searchDialogVisible = false
                editingFavorite = null
                dialogVisible = true
            },
            onDismiss = { searchDialogVisible = false }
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
    tracked: List<FavoriteTransit>,
    refreshTick: Int,
    seoulApiKey: String,
    publicApiKey: String,
    isActive: Boolean,
    departMillis: Long?,
    allowManual: Boolean
): TransitPollingState {
    val lifecycleOwner = LocalLifecycleOwner.current
    val screenInteractive = rememberTransitScreenInteractive()

    val targets = remember(tracked, favorites) {
        (tracked + favorites).distinctBy { it.id }
    }

    val currentTargets by rememberUpdatedState(targets)
    val currentTracked by rememberUpdatedState(tracked)
    val currentFavorites by rememberUpdatedState(favorites)
    val currentDepartMillis by rememberUpdatedState(departMillis)

    var states by remember(
        repository,
        seoulApiKey,
        publicApiKey
    ) {
        mutableStateOf<Map<String, TransitStopState>>(emptyMap())
    }

    var autoLimitReached by remember(repository) {
        mutableStateOf(false)
    }

    var handledRefreshTick by remember(repository) {
        mutableStateOf(0)
    }

    var entryPending by remember(repository, isActive) {
        mutableStateOf(isActive)
    }

    var lastTrackedRefresh by remember(repository, isActive) {
        mutableStateOf<Long?>(null)
    }

    var lastFavoritesRefresh by remember(repository, isActive) {
        mutableStateOf<Long?>(null)
    }

    LaunchedEffect(
        repository,
        lifecycleOwner,
        isActive,
        allowManual,
        screenInteractive,
        refreshTick,
        targets.isEmpty(),
        seoulApiKey,
        publicApiKey
    ) {
        if (!screenInteractive || (!isActive && !allowManual)) {
            return@LaunchedEffect
        }

        lifecycleOwner.lifecycle.repeatOnLifecycle(
            Lifecycle.State.STARTED
        ) {
            fun isAutoWindow(): Boolean {
                val departure = currentDepartMillis ?: return false

                if (departure <= 0L) {
                    return false
                }

                val now = System.currentTimeMillis()

                return now >= departure - TRANSIT_WINDOW_BEFORE_MS &&
                    now <= departure + TRANSIT_WINDOW_AFTER_MS
            }

            fun isDue(
                lastRefresh: Long?,
                now: Long,
                interval: Long
            ): Boolean {
                return lastRefresh == null ||
                    now - lastRefresh >= interval
            }

            suspend fun refresh(
                items: List<FavoriteTransit>,
                manual: Boolean,
                requireWindow: Boolean
            ) {
                for (favorite in items.distinctBy { it.id }) {
                    currentCoroutineContext().ensureActive()

                    if (!manual) {
                        if (requireWindow && !isAutoWindow()) {
                            break
                        }

                        if (!TransitAutoQuota.tryAcquire()) {
                            autoLimitReached = true
                            break
                        }

                        autoLimitReached =
                            TransitAutoQuota.isLimitReached()
                    }

                    val previous = states[favorite.id]

                    val loading = if (previous == null) {
                        TransitStopState(
                            favoriteId = favorite.id,
                            status = TransitStatus.LOADING
                        )
                    } else {
                        null
                    }

                    if (loading != null) {
                        states = states + (favorite.id to loading)
                    }

                    try {
                        val result = repository.loadArrivals(favorite)

                        currentCoroutineContext().ensureActive()

                        states = states + (favorite.id to result)
                    } finally {
                        if (
                            loading != null &&
                            states[favorite.id] === loading
                        ) {
                            states = states - favorite.id
                        }
                    }
                }
            }

            autoLimitReached = TransitAutoQuota.isLimitReached()

            // Manual refresh is independent of the time window and quota.
            if (allowManual && refreshTick != handledRefreshTick) {
                handledRefreshTick = refreshTick

                if (currentTargets.isNotEmpty()) {
                    refresh(
                        items = currentTargets,
                        manual = true,
                        requireWindow = false
                    )

                    val refreshedAt = SystemClock.elapsedRealtime()

                    lastTrackedRefresh = refreshedAt
                    lastFavoritesRefresh = refreshedAt
                    entryPending = false
                }
            }

            if (!isActive) {
                return@repeatOnLifecycle
            }

            while (true) {
                currentCoroutineContext().ensureActive()

                val cycleStartedAt = SystemClock.elapsedRealtime()

                autoLimitReached =
                    TransitAutoQuota.isLimitReached()

                if (currentTargets.isEmpty()) {
                    states = emptyMap()
                } else if (entryPending) {
                    // One immediate refresh when entering the TRANSIT tab.
                    // This refresh is also subject to the daily quota.
                    refresh(
                        items = currentTargets,
                        manual = false,
                        requireWindow = false
                    )

                    lastTrackedRefresh = cycleStartedAt
                    lastFavoritesRefresh = cycleStartedAt
                    entryPending = false
                } else if (!autoLimitReached && isAutoWindow()) {
                    val trackedDue = isDue(
                        lastRefresh = lastTrackedRefresh,
                        now = cycleStartedAt,
                        interval = TRANSIT_REFRESH_MS
                    )

                    val favoritesDue = isDue(
                        lastRefresh = lastFavoritesRefresh,
                        now = cycleStartedAt,
                        interval = TRANSIT_FAVORITES_REFRESH_MS
                    )

                    val dueTargets = buildList<FavoriteTransit> {
                        if (trackedDue) {
                            addAll(currentTracked)
                        }

                        if (favoritesDue) {
                            addAll(currentFavorites)
                        }
                    }.distinctBy { it.id }

                    if (dueTargets.isNotEmpty()) {
                        refresh(
                            items = dueTargets,
                            manual = false,
                            requireWindow = true
                        )
                    }

                    if (trackedDue) {
                        lastTrackedRefresh = cycleStartedAt
                    }

                    if (favoritesDue) {
                        lastFavoritesRefresh = cycleStartedAt
                    }
                }

                val elapsed =
                    SystemClock.elapsedRealtime() - cycleStartedAt

                delay(
                    (TRANSIT_REFRESH_MS - elapsed)
                        .coerceAtLeast(1L)
                )
            }
        }
    }

    return TransitPollingState(
        arrivals = states,
        autoLimitReached = autoLimitReached
    )
}

// ---------------------------------------------------------
// Add/edit favorite dialog
// ---------------------------------------------------------

@Composable
private fun TransitFavoriteDialog(
    initial: FavoriteTransit?,
    repository: TransitRepository,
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
    var travelMinutes by remember(initial) {
        mutableStateOf(initial?.travelMinutes?.takeIf { it > 0 }?.toString().orEmpty())
    }

    val searchScope = rememberCoroutineScope()
    var query by remember(initial) { mutableStateOf("") }
    var byRoute by remember(initial) { mutableStateOf(false) }
    var searching by remember(initial) { mutableStateOf(false) }
    var searchResults by remember(initial) { mutableStateOf<List<TransitSearchResult>>(emptyList()) }
    var searchMessage by remember(initial) { mutableStateOf<String?>(null) }
    var resultPage by remember(initial) { mutableStateOf(0) }
    var advanced by remember(initial) { mutableStateOf(initial != null) }

    fun clearResults() {
        searchResults = emptyList()
        searchMessage = null
        resultPage = 0
    }

    fun saveFavorite() {
        val cleanStopName = stopName.trim()
        val cleanRouteName = routeName.trim()
        val cleanLabel = label.trim().ifBlank {
            "$cleanStopName $cleanRouteName".trim()
        }
        onSave(FavoriteTransit(
            id = initial?.id ?: UUID.randomUUID().toString(),
            label = cleanLabel,
            provider = provider,
            stopId = stopId.trim(),
            stopName = cleanStopName,
            routeName = cleanRouteName,
            direction = direction.trim(),
            keywords = keywords.split(",").map { it.trim() }.filter { it.isNotEmpty() },
            destination = destination.trim(),
            cityCode = cityCode.trim().ifBlank { "25" },
            travelMinutes = travelMinutes.trim().toIntOrNull()?.coerceAtLeast(0) ?: 0
        ))
    }

    val stopIdLabel = when (provider) {
        TransitProvider.SEOUL_BUS -> "정류장 ID (arsId, 5자리)"
        TransitProvider.TAGO_BUS -> "정류장 ID (nodeId)"
        TransitProvider.SEOUL_SUBWAY -> "역명 (예: 시청)"
        TransitProvider.GYEONGGI_BUS -> "정류소 ID (stationId)"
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
                    .heightIn(max = 420.dp)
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
                                enabled = !searching,
                                onClick = {
                                    if (provider != option) {
                                        provider = option
                                        stopId = ""
                                        stopName = ""
                                        routeName = ""
                                        clearResults()
                                    }
                                },
                                role = Role.RadioButton
                            ),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(
                            selected = provider == option,
                            onClick = null,
                            enabled = !searching
                        )
                        Text(
                            text = transitProviderLabel(option),
                            fontSize = 13.sp,
                            color = DeskColors.TextPrimary
                        )
                    }
                }

                if (provider != TransitProvider.SEOUL_SUBWAY) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = { byRoute = false; clearResults() }, enabled = !searching) {
                            Text(if (!byRoute) "✓ 정류장명" else "정류장명")
                        }
                        TextButton(onClick = { byRoute = true; clearResults() }, enabled = !searching) {
                            Text(if (byRoute) "✓ 노선명" else "노선명")
                        }
                    }
                }
                if (provider == TransitProvider.TAGO_BUS || provider == TransitProvider.GYEONGGI_BUS) {
                    OutlinedTextField(
                        value = cityCode,
                        onValueChange = { cityCode = it; clearResults() },
                        enabled = !searching,
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("TAGO 도시코드") },
                        singleLine = true
                    )
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it; clearResults() },
                        enabled = !searching,
                        modifier = Modifier.weight(1f),
                        label = { Text(when {
                            provider == TransitProvider.SEOUL_SUBWAY -> "역명 검색"
                            byRoute -> "노선명 검색 (예: 1120)"
                            else -> "정류장명 검색"
                        }) },
                        placeholder = { Text(when {
                            provider == TransitProvider.SEOUL_SUBWAY -> "예: 창동"
                            byRoute -> "예: 1120"
                            else -> "예: 창5동현대1차"
                        }) },
                        singleLine = true
                    )
                    Button(
                        enabled = !searching && query.isNotBlank(),
                        onClick = {
                            val selectedProvider = provider
                            val term = query.trim()
                            val selectedCity = cityCode
                            val routeSearch = byRoute
                            clearResults()
                            searching = true
                            searchScope.launch {
                                try {
                                    searchResults = repository.searchStops(
                                        provider = selectedProvider,
                                        query = term,
                                        cityCode = selectedCity,
                                        byRoute = routeSearch
                                    )
                                    if (searchResults.isEmpty()) {
                                        searchMessage = "결과 없음 · 직접 입력을 사용하세요"
                                    }
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    searchMessage = e.message ?: "검색에 실패했습니다."
                                } finally {
                                    searching = false
                                }
                            }
                        }
                    ) { Text("검색") }
                }
                if (searching) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    Text("검색 중…", fontSize = 12.sp)
                }
                searchMessage?.let { Text(it, fontSize = 12.sp, color = DeskColors.TextSecondary) }
                searchResults.drop(resultPage * 8).take(8).forEach { result ->
                    OutlinedButton(
                        modifier = Modifier.fillMaxWidth(),
                        onClick = {
                            provider = result.provider
                            stopId = result.stopId
                            stopName = result.stopName
                            routeName = result.routeName.ifBlank { routeName }
                            if (label.isBlank()) {
                                label = "$stopName $routeName".trim()
                            }
                            clearResults()
                            // New favorites can be saved with a single result tap.
                            if (initial == null) saveFavorite() else advanced = true
                        }
                    ) {
                        Text(listOf(result.label, result.detail)
                            .filter { it.isNotBlank() }.joinToString(" · "))
                    }
                }
                if (searchResults.size > 8) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(enabled = resultPage > 0, onClick = { resultPage-- }) { Text("이전") }
                        Text("${resultPage + 1} / ${(searchResults.size + 7) / 8}")
                        TextButton(enabled = (resultPage + 1) * 8 < searchResults.size,
                            onClick = { resultPage++ }) { Text("다음") }
                    }
                }
                if (initial == null && searchResults.isNotEmpty()) {
                    Text("검색 결과를 누르면 바로 저장됩니다.", fontSize = 11.sp,
                        color = DeskColors.TextSecondary)
                }
                if (stopId.isNotBlank()) {
                    Text("선택: $stopName $routeName · $stopId", fontSize = 12.sp)
                }
                TextButton(onClick = { advanced = !advanced }) {
                    Text(if (advanced) "▾ 고급: 직접 입력" else "▸ 고급: 직접 입력")
                }
                if (advanced) {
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
                }
                TransitTextField(direction, { direction = it }, "방향/메모")
                TransitTextField(keywords, { keywords = it }, "매칭 키워드 (쉼표 구분)")
                TransitTextField(destination, { destination = it }, "목적지 (길찾기)")
                OutlinedTextField(
                    value = travelMinutes,
                    onValueChange = { travelMinutes = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(text = "이동 소요 시간(분, 비우면 80분)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true
                )
            }
        },
        confirmButton = {
            Button(
                enabled = !searching,
                onClick = { saveFavorite() }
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
    TransitProvider.GYEONGGI_BUS -> "경기버스(GBIS)"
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
    TransitMapButtons(
        destination = favorite.destination.ifBlank { favorite.stopName },
        outlined = outlined,
        onEdit = onEdit
    )
}

@Composable
private fun TransitMapButtons(
    destination: String,
    outlined: Boolean,
    onEdit: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val padding = if (outlined) {
        PaddingValues(6.dp)
    } else {
        PaddingValues(horizontal = 8.dp, vertical = 4.dp)
    }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        if (outlined) {
            OutlinedButton(
                onClick = { openNaverMap(context, destination) },
                contentPadding = padding
            ) {
                Text(text = "네이버지도", fontSize = 11.sp)
            }
        } else {
            TextButton(
                onClick = { openNaverMap(context, destination) },
                contentPadding = padding
            ) {
                Text(text = "네이버지도", fontSize = 12.sp)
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
