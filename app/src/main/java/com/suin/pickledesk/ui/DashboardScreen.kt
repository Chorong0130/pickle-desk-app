package com.suin.pickledesk.ui


import android.content.Intent
import android.provider.Settings
import android.util.Log
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.suin.pickledesk.BuildConfig
import com.suin.pickledesk.R
import com.suin.pickledesk.data.CalendarRepository
import com.suin.pickledesk.data.CalendarSnapshot
import com.suin.pickledesk.data.CctvDevice
import com.suin.pickledesk.data.CctvRepository
import com.suin.pickledesk.data.CustomItemsRepository
import com.suin.pickledesk.data.DeviceRole
import com.suin.pickledesk.data.NowPlaying
import com.suin.pickledesk.data.NowPlayingSource
import com.suin.pickledesk.data.PlaybackControl
import com.suin.pickledesk.data.Prefs
import com.suin.pickledesk.data.SpotifyAuthManager
import com.suin.pickledesk.data.SpotifyPlaybackAction
import com.suin.pickledesk.data.SpotifyRepository
import com.suin.pickledesk.data.StatusRepository
import com.suin.pickledesk.data.StatusEditor
import com.suin.pickledesk.data.SaveOutcome
import com.suin.pickledesk.data.ScheduleItem
import com.suin.pickledesk.data.DataSource
import com.suin.pickledesk.data.setScheduleItem
import com.suin.pickledesk.data.removeScheduleItem
import com.suin.pickledesk.data.setWakeAlarm
import com.suin.pickledesk.data.setMoneyItem
import com.suin.pickledesk.data.MoneyItem
import org.json.JSONObject
import com.suin.pickledesk.data.UpdateState
import com.suin.pickledesk.data.NightDeparture
import com.suin.pickledesk.data.NightDeparturePrompt
import com.suin.pickledesk.data.WakeAlarmPlanner
import com.suin.pickledesk.data.WakeAlarmScheduler
import com.suin.pickledesk.data.WakeAlarmSync
import com.suin.pickledesk.data.WeatherRepository
import com.suin.pickledesk.data.WeatherState
import com.suin.pickledesk.media.LocalMediaRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull


private const val LOCAL_MEDIA_POLL_MS = 3_000L

/**
 * 화면에서 선택한 일정의 index를
 * 최신 서버 JSON 기준으로 다시 확인한다.
 */
private fun resolveRemoteScheduleIndex(
    root: JSONObject,
    original: ScheduleItem,
    preferredIndex: Int
): Int {

    val schedule = root.optJSONArray("schedule")

    requireNotNull(schedule) {
        "서버 일정 목록이 변경되었어요"
    }

    val matches = mutableListOf<Int>()

    for (index in 0 until schedule.length()) {

        val item =
            schedule.optJSONObject(index) ?: continue

        val sameDate =
            item.optString("date") == original.date

        val sameTitle =
            item.optString("title") == original.title

        val sameSub =
            item.optString("sub") == original.sub

        if (sameDate && sameTitle && sameSub) {
            matches.add(index)
        }
    }

    require(matches.isNotEmpty()) {
        "일정이 변경되었어요. 다시 선택해 주세요."
    }

    // 내용이 완전히 같은 일정이 여러 개면
    // 잘못된 항목을 고칠 수 있다.
    require(matches.size == 1) {
        "동일한 일정이 여러 개 있어요"
    }

    return if (matches.contains(preferredIndex)) {
        preferredIndex
    } else {
        matches.single()
    }
}

private const val SPOTIFY_POLL_MS = 15_000L

private const val PLAYBACK_CONTROL_REFRESH_MS = 400L

private const val CALENDAR_POLL_MS = 60_000L

private const val CALENDAR_DAYS_AHEAD = 30

private const val TAG = "DashboardScreen"


// -------------------------------------------------------------
// Dashboard navigation tabs
// -------------------------------------------------------------

private enum class DashboardTab(
    val labelResource: Int,
    val symbol: String
) {

    HOME(
        R.string.nav_home,
        "⌂"
    ),

    SCHEDULE(
        R.string.nav_schedule,
        "▤"
    ),

    TRANSIT(
        R.string.nav_transit,
        "⇄"
    ),

    MONEY(
        R.string.nav_money,
        "₩"
    ),

    MONITOR(
        R.string.nav_monitor,
        "◎"
    )
}


// -------------------------------------------------------------
// Main dashboard
// -------------------------------------------------------------

/**
 * Displays the main Pickle Desk dashboard.
 * 대시보드는 5개 탭으로 구성된다.
 *
 * HOME     : 시계와 오늘 날씨.
 * SCHEDULE : 기기 캘린더 일정.
 * TRANSIT  : 이동 브리핑과 즐겨찾기 교통 정보.
 * MONEY    : 금융 정보.
 * MONITOR  : 부재중 방범과 음악 재생.
 *
 * Network polling, media polling and calendar refreshes
 * are bound to Lifecycle.State.STARTED.
 */
@Composable
fun DashboardScreen(
    prefs: Prefs,
    statusRepository: StatusRepository,
    weatherRepository: WeatherRepository,
    spotifyAuth: SpotifyAuthManager,
    spotifyRepository: SpotifyRepository,
    localMediaRepository: LocalMediaRepository,
    onRequestCameraPermission: () -> Unit,
    cctvRepository: CctvRepository,
    hasBluetoothPermission: Boolean,
    onRequestBluetoothPermission: () -> Unit,
    calendarRepository: CalendarRepository,
    @Suppress("UNUSED_PARAMETER")
    customItemsRepository: CustomItemsRepository,
    hasCalendarPermission: Boolean,
    onRequestCalendarPermissions: () -> Unit,
    openMonitorRequest: Int = 0,
    nightSleeping: Boolean = false,
    updateState: UpdateState,
    onCheckUpdate: () -> Unit,
    onUpdateAction: () -> Unit
) {

    val context =
        LocalContext.current

    val view =
        LocalView.current

    val lifecycleOwner =
        LocalLifecycleOwner.current


    // ---------------------------------------------------------
    // Keep the dashboard display awake
    // ---------------------------------------------------------

    DisposableEffect(view) {

        view.keepScreenOn = true

        onDispose {

            view.keepScreenOn = false
        }
    }


    // ---------------------------------------------------------
    // Navigation state
    // ---------------------------------------------------------

    var selectedTab by rememberSaveable {

        mutableStateOf(
            DashboardTab.HOME
        )
    }
    LaunchedEffect(openMonitorRequest) {
        if (openMonitorRequest > 0) selectedTab = DashboardTab.MONITOR
    }
    val pcRepository = remember(prefs) { com.suin.pickledesk.data.PcStatusRepository(prefs) }



    // ---------------------------------------------------------
    // Existing dashboard state
    // ---------------------------------------------------------

    var snapshot by remember(
        statusRepository
    ) {

        mutableStateOf(
            statusRepository.loadLocal()
        )
    }

    LaunchedEffect(snapshot.data.phoneAtHome) {
        cctvRepository.setPhoneAtHome(
            snapshot.data.phoneAtHome
        )
    }

    var weatherState by remember {

        mutableStateOf<WeatherState>(
            WeatherState.Loading
        )
    }

    var now by remember {

        mutableStateOf(
            System.currentTimeMillis()
        )
    }

    var refreshing by remember {

        mutableStateOf(false)
    }

    var settingsVisible by remember {

        mutableStateOf(false)
    }

    var statusUrl by remember {

        mutableStateOf(
            prefs.statusUrl
        )
    }

    var localNowPlaying by remember {

        mutableStateOf<NowPlaying?>(null)
    }

    var spotifyNowPlaying by remember {

        mutableStateOf<NowPlaying?>(null)
    }

    var notificationAccess by remember {

        mutableStateOf(false)
    }


    // ---------------------------------------------------------
    // 자동 기상 알람 상태
    // ---------------------------------------------------------

    var wakeAlarmEnabled by remember {
        mutableStateOf(
            DeviceRole.isDocked &&
                WakeAlarmScheduler.isEnabled(context)
        )
    }

    var wakeAlarmState by remember {
        mutableStateOf(
            WakeAlarmScheduler.getState(context)
        )
    }

    var wakeDepartureInfo by remember {
        mutableStateOf(
            NightDeparture.read(context)
        )
    }

    var exactAlarmAllowed by remember {
        mutableStateOf(
            DeviceRole.isDocked &&
                WakeAlarmScheduler.canScheduleExactAlarms(context)
        )
    }

    val wakeAlarmScope =
        rememberCoroutineScope()


    // ---------------------------------------------------------
    // Absence guard (CCTV) state
    // ---------------------------------------------------------

    val cctvState by
        cctvRepository.state.collectAsState()

    var cctvDevices by remember {

        mutableStateOf<List<CctvDevice>>(
            emptyList()
        )
    }

    LaunchedEffect(
        hasBluetoothPermission,
        cctvState.bluetoothPermissionGranted
    ) {

        cctvDevices =
            cctvRepository.bondedDevices()
    }


    // ---------------------------------------------------------
    // Playback control state
    // ---------------------------------------------------------

    val playbackScope =
        rememberCoroutineScope()

    var playbackControlBusy by remember {

        mutableStateOf(false)
    }

    // Prevent local media polling and playback commands
    // from modifying playback state concurrently.
    val localPlaybackMutex = remember(
        localMediaRepository
    ) {

        Mutex()
    }

    // Prevent Spotify polling and playback commands
    // from issuing overlapping HTTP requests.
    val spotifyPlaybackMutex = remember(
        spotifyRepository
    ) {

        Mutex()
    }

    val spotifyAuthStatus by spotifyAuth.status
        .collectAsState()


    // ---------------------------------------------------------
    // Manual refresh channel
    // ---------------------------------------------------------

    val refreshRequests = remember {

        Channel<Unit>(
            Channel.CONFLATED
        )
    }






    // ---------------------------------------------------------
    // Device calendar state
    // ---------------------------------------------------------

    var calendar by remember(
        calendarRepository
    ) {

        mutableStateOf(
            CalendarSnapshot(
                permissionGranted =
                    hasCalendarPermission
            )
        )
    }

    val calendarScope =
        rememberCoroutineScope()

    // Serializes calendar refreshes and event insertion.
    //
    // Prevents an older load result from overwriting
    // a more recent result produced after event insertion.
    val calendarMutex = remember(
        calendarRepository
    ) {

        Mutex()
    }


    // ---------------------------------------------------------
    // Remote status.json editor state
    // ---------------------------------------------------------

    val statusEditor = remember(prefs) {

        StatusEditor(prefs)
    }

    val statusEditorScope =
        rememberCoroutineScope()

    // 저장과 자동 갱신 사이의 경쟁 조건 방지.
    val statusEditMutex = remember {

        Mutex()
    }

    var savingStatus by remember {

        mutableStateOf(false)
    }

    var statusSaveMessage by remember {

        mutableStateOf<String?>(null)
    }

    var scheduleDialogVisible by remember {

        mutableStateOf(false)
    }

    var editingSchedule by remember {

        mutableStateOf<ScheduleItem?>(null)
    }

    var wakeAlarmRefreshVersion by remember {

        mutableStateOf(0)
    }

    var wakeSettingsVisible by remember {

        mutableStateOf(false)
    }

    var editingMoneyIndex by remember {

        mutableStateOf<Int?>(null)
    }

    var editingMoneyItem by remember {

        mutableStateOf<MoneyItem?>(null)
    }

    val data =
        snapshot.data


    // ---------------------------------------------------------
    // Playback refresh helpers
    // ---------------------------------------------------------

    /**
     * Refreshes local MediaSession playback information.
     *
     * Blocking MediaSession and artwork operations execute
     * on Dispatchers.IO.
     *
     * Must be called while holding localPlaybackMutex.
     */
    suspend fun refreshLocalNowPlaying() {

        try {

            val result = withContext(
                Dispatchers.IO
            ) {

                val access =
                    localMediaRepository
                        .hasNotificationAccess()

                val next = if (access) {

                    localMediaRepository
                        .readNowPlaying()

                } else {

                    null
                }

                access to next
            }

            notificationAccess =
                result.first

            val next =
                result.second

            if (
                next == null ||
                !next.sameContentAs(
                    localNowPlaying
                )
            ) {

                localNowPlaying = next
            }

        } catch (e: CancellationException) {

            throw e

        } catch (e: Exception) {

            Log.w(
                TAG,
                "Local media refresh failed",
                e
            )
        }
    }


    /**
     * Refreshes Spotify playback information.
     *
     * SpotifyRepository performs HTTP operations
     * on Dispatchers.IO internally.
     *
     * Must be called while holding spotifyPlaybackMutex.
     */
    suspend fun refreshSpotifyNowPlaying() {

        try {

            if (!spotifyAuth.hasSession()) {

                spotifyNowPlaying = null

                return
            }

            val next =
                spotifyRepository.fetchNowPlaying()

            // The account may have been disconnected
            // while the HTTP request was running.
            if (!spotifyAuth.hasSession()) {

                spotifyNowPlaying = null

                return
            }

            if (
                next == null ||
                !next.sameContentAs(
                    spotifyNowPlaying
                )
            ) {

                spotifyNowPlaying = next
            }

        } catch (e: CancellationException) {

            throw e

        } catch (e: Exception) {

            Log.w(
                TAG,
                "Spotify playback refresh failed",
                e
            )
        }
    }


    // ---------------------------------------------------------
    // Calendar refresh helper
    // ---------------------------------------------------------

    suspend fun refreshCalendar() {

        calendarMutex.withLock {

            try {

                calendar = if (
                    calendarRepository.hasPermission()
                ) {

                    calendarRepository.load(
                        CALENDAR_DAYS_AHEAD
                    )

                } else {

                    CalendarSnapshot(
                        permissionGranted = false
                    )
                }

            } catch (e: CancellationException) {

                throw e

            } catch (e: Exception) {

                Log.w(
                    TAG,
                    "Calendar refresh failed",
                    e
                )

                val permissionGranted =
                    calendarRepository.hasPermission()

                calendar = if (
                    permissionGranted
                ) {

                    calendar.copy(
                        permissionGranted = true,

                        error = context.getString(
                            R.string.calendar_load_failed
                        )
                    )

                } else {

                    CalendarSnapshot(
                        permissionGranted = false
                    )
                }
            }
        }
    }


    // ---------------------------------------------------------
    // 거치대 기상 알람 동기화
    //
    // 거치대만 서버 자동 알람 설정에 따라 예약한다.
    // 일반 기기는 로컬 알람을 비활성화한다.
    // ---------------------------------------------------------

    suspend fun refreshWakeAlarm() {

        val settings = snapshot.data.wakeAlarm
        val schedule = snapshot.data.schedule
        val calendarSnapshot = calendar

        if (DeviceRole.isDocked) {

            wakeAlarmState = withContext(Dispatchers.IO) {

                // Planner.sync는 로컬 활성화 여부도 확인한다.
                // 서버 토글을 거치대의 로컬 설정에 먼저 반영한다.
                if (WakeAlarmScheduler.isEnabled(context) != settings.enabled) {
                    WakeAlarmScheduler.setEnabled(
                        context,
                        settings.enabled
                    )
                }

                WakeAlarmPlanner.sync(
                    context = context,
                    prefs = prefs,
                    calendar = calendarSnapshot,
                    schedule = schedule,
                    settings = settings
                )
            }

            wakeAlarmEnabled =
                WakeAlarmScheduler.isEnabled(context)

            exactAlarmAllowed =
                WakeAlarmScheduler.canScheduleExactAlarms(context)

        } else {

            withContext(Dispatchers.IO) {

                // Planner.sync 안에서 서버 출발 시각을 로컬 캐시로 맞추고,
                // 거치대가 아닌 기기의 로컬 예약은 취소한다.
                WakeAlarmPlanner.sync(
                    context = context,
                    prefs = prefs,
                    calendar = calendarSnapshot,
                    schedule = schedule,
                    settings = settings
                )

                WakeAlarmScheduler.setEnabled(context, false)
                WakeAlarmScheduler.cancel(context)
                NightDeparturePrompt.cancel(context)
                NightDeparturePrompt.cancelNotification(context)
            }

            wakeAlarmState = WakeAlarmScheduler.getState(context)
            wakeAlarmEnabled = false
            exactAlarmAllowed = false
        }

        // 로컬에만 저장되고 아직 서버에 못 올린 출발 시각·건너뛰기를 지금 올린다.
        var local = NightDeparture.read(context)

        if (local.pendingSync) {

            val result = withContext(Dispatchers.IO) {
                WakeAlarmSync.push(
                    context,
                    prefs,
                    local,
                    context.packageName
                )
            }

            if (result is WakeAlarmSync.Result.Success) {

                NightDeparture.markSynced(context, result.info)

                val synced = result.info

                // 서버에서 받은 최신 상태로 스냅샷을 먼저 맞춘다.
                snapshot = snapshot.copy(
                    data = snapshot.data.copy(
                        wakeAlarm = snapshot.data.wakeAlarm.copy(
                            departureDate = synced.departureDate,
                            departureTime = synced.departureTime,
                            departMillis = synced.departMillis,
                            skippedDate = if (synced.skipped) {
                                synced.skippedDate
                            } else "",
                            updatedAt = result.updatedAt,
                            updatedAtMillis = synced.updatedAtMillis
                        )
                    )
                )

                refreshRequests.trySend(Unit)
                local = NightDeparture.read(context)
            }
        }

        wakeDepartureInfo = NightDeparture.effective(
            context,
            snapshot.data.wakeAlarm
        )
    }


    // ---------------------------------------------------------
    // Lifecycle-bound dashboard polling
    // ---------------------------------------------------------

    LaunchedEffect(
        lifecycleOwner,
        statusRepository,
        weatherRepository,
        localMediaRepository,
        spotifyRepository,
        spotifyAuth,
        calendarRepository,
        localPlaybackMutex,
        spotifyPlaybackMutex,
        calendarMutex
    ) {

        lifecycleOwner.lifecycle.repeatOnLifecycle(
            Lifecycle.State.STARTED
        ) {

            // -------------------------------------------------
            // Digital clock
            // -------------------------------------------------

            launch {

                while (true) {

                    now =
                        System.currentTimeMillis()

                    delay(
                        1000L - (now % 1000L)
                    )
                }
            }


            // -------------------------------------------------
            // Status JSON refresh
            // -------------------------------------------------

            launch {

                while (true) {

                    statusEditMutex.withLock {

                        refreshing = true

                        try {

                            snapshot =
                                statusRepository.refresh()

                        } finally {

                            refreshing = false
                        }
                    }

                    withTimeoutOrNull(
                        StatusRepository.REFRESH_INTERVAL_MS
                    ) {

                        refreshRequests.receive()
                    }
                }
            }


            // -------------------------------------------------
            // Independent weather refresh
            // -------------------------------------------------

            launch {

                while (true) {

                    weatherState =
                        weatherRepository.refresh()

                    delay(
                        WeatherRepository.REFRESH_INTERVAL_MS
                    )
                }
            }


            // -------------------------------------------------
            // Local MediaSession polling
            // -------------------------------------------------

            launch {

                while (true) {

                    localPlaybackMutex.withLock {

                        refreshLocalNowPlaying()
                    }

                    delay(
                        LOCAL_MEDIA_POLL_MS
                    )
                }
            }


            // -------------------------------------------------
            // Spotify Web API polling
            // -------------------------------------------------

            launch {

                while (true) {

                    spotifyPlaybackMutex.withLock {

                        refreshSpotifyNowPlaying()
                    }

                    delay(
                        SPOTIFY_POLL_MS
                    )
                }
            }


            // -------------------------------------------------
            // Device calendar polling
            //
            // Runs immediately when STARTED is entered,
            // and subsequently once every minute.
            // -------------------------------------------------

            launch {

                while (true) {

                    refreshCalendar()

                    delay(
                        CALENDAR_POLL_MS
                    )
                }
            }
        }
    }


    // ---------------------------------------------------------
    // Reload calendar when runtime permission changes
    // ---------------------------------------------------------

    LaunchedEffect(
        hasCalendarPermission,
        calendarRepository
    ) {

        refreshCalendar()
    }


    // ---------------------------------------------------------
    // 일정 또는 이동 탭 진입 시 캘린더 즉시 갱신
    // ---------------------------------------------------------

    LaunchedEffect(
        selectedTab,
        calendarRepository
    ) {

        if (
            selectedTab == DashboardTab.SCHEDULE ||
            selectedTab == DashboardTab.TRANSIT
        ) {

            refreshCalendar()
        }
    }


    // ---------------------------------------------------------
    // 거치대 기상 알람 동기화
    //
    // 캘린더 스냅샷이나 일정, 서버 알람 설정이 갱신되면
    // 거치대의 예약을 다시 맞추고 일반 기기의 예약은 취소한다.
    // ---------------------------------------------------------

    LaunchedEffect(
        calendar,
        data.schedule,
        data.wakeAlarm
    ) {

        refreshWakeAlarm()
    }


    // ---------------------------------------------------------
    // Select currently displayed playback source
    // ---------------------------------------------------------

    val displayedNowPlaying = when {

        localNowPlaying?.isPlaying == true ->

            localNowPlaying

        spotifyNowPlaying?.isPlaying == true ->

            spotifyNowPlaying

        spotifyNowPlaying != null ->

            spotifyNowPlaying

        else -> localNowPlaying
    }


    // ---------------------------------------------------------
    // Open Spotify from track information
    // ---------------------------------------------------------

    val onNowPlayingClick: (NowPlaying) -> Unit = { item ->

        openSpotify(
            context = context,

            url = item.webUrl.ifBlank {

                "https://open.spotify.com/"
            }
        )
    }


    // ---------------------------------------------------------
    // Dispatch playback controls
    // ---------------------------------------------------------

    val onPlaybackControl: (
        NowPlaying,
        PlaybackControl
    ) -> Unit = { item, control ->

        val lifecycleStarted =
            lifecycleOwner.lifecycle.currentState
                .isAtLeast(
                    Lifecycle.State.STARTED
                )

        if (
            !playbackControlBusy &&
            lifecycleStarted
        ) {

            // Lock immediately to prevent repeated taps.
            playbackControlBusy = true

            playbackScope.launch {

                try {

                    val success = when (
                        item.source
                    ) {

                        // -------------------------------------
                        // Local Android MediaSession
                        // -------------------------------------

                        NowPlayingSource.LOCAL -> {

                            localPlaybackMutex.withLock {

                                val result = withContext(
                                    Dispatchers.IO
                                ) {

                                    when (control) {

                                        PlaybackControl.PREVIOUS ->

                                            localMediaRepository
                                                .skipToPrevious()

                                        PlaybackControl.TOGGLE ->

                                            localMediaRepository
                                                .togglePlayPause()

                                        PlaybackControl.NEXT ->

                                            localMediaRepository
                                                .skipToNext()
                                    }
                                }

                                // Give the target application
                                // time to publish updated state.
                                delay(
                                    PLAYBACK_CONTROL_REFRESH_MS
                                )

                                refreshLocalNowPlaying()

                                result
                            }
                        }


                        // -------------------------------------
                        // Spotify Connect / Web API
                        // -------------------------------------

                        NowPlayingSource.SPOTIFY -> {

                            spotifyPlaybackMutex.withLock {

                                val previous = spotifyNowPlaying
                                val current = previous ?: item

                                val action = when (control) {
                                    PlaybackControl.PREVIOUS ->
                                        SpotifyPlaybackAction.PREVIOUS
                                    PlaybackControl.NEXT ->
                                        SpotifyPlaybackAction.NEXT
                                    PlaybackControl.TOGGLE ->
                                        if (current.isPlaying) {
                                            SpotifyPlaybackAction.PAUSE
                                        } else {
                                            SpotifyPlaybackAction.PLAY
                                        }
                                }

                                // 폴링과 같은 mutex 안에서 낙관적으로 반영한다.
                                val optimistic = when (action) {
                                    SpotifyPlaybackAction.PLAY ->
                                        current.copy(isPlaying = true)
                                    SpotifyPlaybackAction.PAUSE ->
                                        current.copy(isPlaying = false)
                                    else -> null
                                }
                                if (optimistic != null) {
                                    spotifyNowPlaying = optimistic
                                }

                                val result = try {
                                    spotifyRepository.controlPlayback(action)
                                } catch (e: CancellationException) {
                                    if (optimistic != null &&
                                        spotifyNowPlaying === optimistic
                                    ) {
                                        spotifyNowPlaying = previous
                                    }
                                    throw e
                                } catch (e: Exception) {
                                    if (optimistic != null &&
                                        spotifyNowPlaying === optimistic
                                    ) {
                                        spotifyNowPlaying = previous
                                    }
                                    throw e
                                }

                                if (!result && optimistic != null &&
                                    spotifyNowPlaying === optimistic
                                ) {
                                    spotifyNowPlaying = previous
                                }

                                delay(PLAYBACK_CONTROL_REFRESH_MS)
                                refreshSpotifyNowPlaying()
                                result
                            }
                        }
                    }

                    if (!success) {

                        Log.w(
                            TAG,
                            "Playback control rejected: " +
                                "${item.source}, ${control.name}"
                        )

                        if (
                            lifecycleOwner.lifecycle
                                .currentState
                                .isAtLeast(
                                    Lifecycle.State.STARTED
                                )
                        ) {

                            Toast.makeText(
                                context,

                                R.string.playback_control_failed,

                                Toast.LENGTH_SHORT

                            ).show()
                        }
                    }

                } catch (e: CancellationException) {

                    throw e

                } catch (e: Exception) {

                    Log.w(
                        TAG,
                        "Playback command failed: " +
                            control.name,
                        e
                    )

                    if (
                        lifecycleOwner.lifecycle
                            .currentState
                            .isAtLeast(
                                Lifecycle.State.STARTED
                            )
                    ) {

                        Toast.makeText(
                            context,

                            R.string.playback_control_failed,

                            Toast.LENGTH_SHORT

                        ).show()
                    }

                } finally {

                    // Always unlock playback controls,
                    // including on failure and cancellation.
                    playbackControlBusy = false
                }
            }
        }
    }


    // ---------------------------------------------------------
    // Open Spotify
    // ---------------------------------------------------------

    val onSpotifyClick: () -> Unit = {

        openSpotify(
            context = context,

            url = "https://open.spotify.com/"
        )
    }


    // ---------------------------------------------------------
    // Notification listener settings
    // ---------------------------------------------------------

    val onOpenNotificationSettings: () -> Unit = {

        val opened = try {

            context.startActivity(
                Intent(
                    Settings
                        .ACTION_NOTIFICATION_LISTENER_SETTINGS
                ).apply {

                    addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK
                    )
                }
            )

            true

        } catch (e: Exception) {

            Log.w(
                TAG,
                "No notification listener settings",
                e
            )

            false
        }

        if (!opened) {

            try {

                context.startActivity(
                    Intent(
                        Settings.ACTION_SETTINGS
                    ).apply {

                        addFlags(
                            Intent.FLAG_ACTIVITY_NEW_TASK
                        )
                    }
                )

            } catch (e: Exception) {

                Log.w(
                    TAG,
                    "No settings screen",
                    e
                )
            }
        }
    }


    // ---------------------------------------------------------
    // Add an event to the actual Android device calendar
    // ---------------------------------------------------------

    val onAddCalendarEvent: (
        String,
        Long,
        Long,
        Boolean,
        String,
        Long?
    ) -> Unit = {
        title,
        beginMillis,
        endMillis,
        allDay,
        notes,
        calendarId ->

        calendarScope.launch {

            try {

                val eventId =
                    calendarMutex.withLock {

                        val insertedId =
                            calendarRepository.addEvent(
                                title = title,

                                beginMillis = beginMillis,

                                endMillis = endMillis,

                                allDay = allDay,

                                notes = notes,

                                calendarId = calendarId
                            )

                        // Reload before releasing the lock,
                        // so other refreshes cannot overwrite
                        // the newly inserted event state.
                        if (insertedId != null) {

                            calendar =
                                calendarRepository.load(
                                    CALENDAR_DAYS_AHEAD
                                )
                        }

                        insertedId
                    }

                if (eventId != null) {

                    Toast.makeText(
                        context,

                        R.string.calendar_saved,

                        Toast.LENGTH_SHORT

                    ).show()

                } else {

                    if (
                        !calendarRepository.hasPermission()
                    ) {

                        refreshCalendar()
                    }

                    Toast.makeText(
                        context,

                        R.string.calendar_add_failed,

                        Toast.LENGTH_SHORT

                    ).show()
                }

            } catch (e: CancellationException) {

                throw e

            } catch (e: Exception) {

                Log.w(
                    TAG,
                    "Calendar event creation failed",
                    e
                )

                Toast.makeText(
                    context,

                    R.string.calendar_add_failed,

                    Toast.LENGTH_SHORT

                ).show()
            }
        }
    }


    // ---------------------------------------------------------
    // Dashboard UI
    // ---------------------------------------------------------

    // ---------------------------------------------------------
    // Remote schedule mutation
    // ---------------------------------------------------------

    fun submitRemoteSchedule(
        original: ScheduleItem?,
        replacement: ScheduleItem?
    ) {

        if (savingStatus) {
            return
        }

        if (original == null && replacement == null) {

            statusSaveMessage = "잘못된 일정 요청이에요"
            return
        }

        // 코루틴 시작 전에 즉시 설정해 연속 터치를 막는다.
        savingStatus = true
        statusSaveMessage = null

        statusEditorScope.launch {

            try {

                statusEditMutex.withLock {

                    val originalIndex = original?.let { target ->

                        val schedules =
                            snapshot.data.schedule

                        val referenceIndex =
                            schedules.indexOfFirst {
                                it === target
                            }

                        if (referenceIndex >= 0) {
                            referenceIndex
                        } else {
                            schedules.indexOf(target)
                        }
                    }

                    if (
                        originalIndex != null &&
                        originalIndex < 0
                    ) {

                        statusSaveMessage =
                            "일정이 변경되었어요. " +
                                "다시 선택해 주세요."

                        return@withLock
                    }

                    val outcome = statusEditor.edit { root ->

                        val serverIndex = if (original != null) {

                            resolveRemoteScheduleIndex(
                                root = root,
                                original = original,
                                preferredIndex =
                                    originalIndex ?: -1
                            )

                        } else {

                            null
                        }

                        if (replacement == null) {

                            removeScheduleItem(
                                root = root,
                                index = requireNotNull(serverIndex)
                            )

                        } else {

                            setScheduleItem(
                                root = root,
                                index = serverIndex,
                                date = replacement.date,
                                title = replacement.title,
                                sub = replacement.sub,
                                keepTransit = original != null
                            )
                        }
                    }

                    when (outcome) {

                        is SaveOutcome.Success -> {

                            snapshot = snapshot.copy(
                                data = outcome.data,
                                source = DataSource.REMOTE,
                                fetchedAt =
                                    System.currentTimeMillis()
                            )

                            wakeAlarmRefreshVersion += 1

                            statusSaveMessage = when {

                                replacement == null ->
                                    "일정을 삭제했어요"

                                original == null ->
                                    "일정을 추가했어요"

                                else ->
                                    "일정을 수정했어요"
                            }
                        }

                        is SaveOutcome.Failure -> {

                            statusSaveMessage = outcome.message
                        }
                    }
                }

            } catch (e: CancellationException) {

                throw e

            } catch (e: Exception) {

                statusSaveMessage =
                    "일정을 저장하지 못했어요"

            } finally {

                savingStatus = false
            }
        }
    }

    // snapshot 변경이 Compose에 반영된 뒤
    // 기기 역할에 따라 기상 알람 예약을 갱신한다.
    LaunchedEffect(wakeAlarmRefreshVersion) {

        if (wakeAlarmRefreshVersion > 0) {

            try {

                refreshWakeAlarm()

            } catch (e: CancellationException) {

                throw e

            } catch (e: Exception) {

                statusSaveMessage =
                    "${statusSaveMessage.orEmpty()} · " +
                        "기상 알람 갱신 실패"
            }
        }
    }

    // ---------------------------------------------------------
    // 기상 알람 설정 저장 (status.json)
    // ---------------------------------------------------------

    fun saveWakeAlarmSettings(
        deviceEnabled: Boolean,
        serverEnabled: Boolean,
        prepMinutes: Int
    ) {

        require(!deviceEnabled)

        if (savingStatus) {
            return
        }

        savingStatus = true
        statusSaveMessage = null

        statusEditorScope.launch {

            try {

                statusEditMutex.withLock {

                    val outcome = statusEditor.edit { root ->

                        setWakeAlarm(
                            root = root,
                            enabled = serverEnabled,
                            prepMinutes = prepMinutes,
                            updatedBy = context.packageName
                        )
                    }

                    when (outcome) {

                        is SaveOutcome.Success -> {

                            snapshot = snapshot.copy(
                                data = outcome.data,
                                source = DataSource.REMOTE,
                                fetchedAt =
                                    System.currentTimeMillis()
                            )

                            statusSaveMessage =
                                "기상 알람 설정을 저장했어요"

                            refreshWakeAlarm()
                        }

                        is SaveOutcome.Failure -> {

                            statusSaveMessage = outcome.message
                        }
                    }
                }

            } catch (e: CancellationException) {

                throw e

            } catch (e: Exception) {

                statusSaveMessage =
                    "기상 알람 설정을 저장하지 못했어요"

            } finally {

                savingStatus = false
            }
        }
    }

    // ---------------------------------------------------------
    // 화면이 다시 보일 때마다 기기 역할에 따라 알람 예약을 갱신
    // ---------------------------------------------------------

    DisposableEffect(lifecycleOwner) {

        val observer = androidx.lifecycle
            .LifecycleEventObserver { source, event ->

                if (
                    event == androidx.lifecycle
                        .Lifecycle.Event.ON_RESUME &&
                    source.lifecycle
                        .currentState.isAtLeast(
                            androidx.lifecycle.Lifecycle
                                .State.STARTED
                        )
                ) {

                    wakeAlarmScope.launch {

                        refreshWakeAlarm()
                    }
                }
            }

        lifecycleOwner.lifecycle
            .addObserver(observer)

        onDispose {

            lifecycleOwner.lifecycle
                .removeObserver(observer)
        }
    }

    // ---------------------------------------------------------
    // 출발 시각 입력 화면에서 돌아오면 즉시 반영
    // ---------------------------------------------------------

    val departureLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {

        wakeAlarmScope.launch {

            refreshWakeAlarm()
            refreshRequests.trySend(Unit)
        }
    }

    // ---------------------------------------------------------
    // 금전 항목 저장 (status.json)
    // ---------------------------------------------------------

    fun saveMoneyItem(
        index: Int,
        updated: MoneyItem
    ) {

        if (savingStatus) {
            return
        }

        savingStatus = true
        statusSaveMessage = null

        statusEditorScope.launch {

            try {

                statusEditMutex.withLock {

                    val outcome = statusEditor.edit { root ->

                        setMoneyItem(
                            root = root,
                            index = index,
                            label = updated.label,
                            value = updated.value
                        )
                    }

                    when (outcome) {

                        is SaveOutcome.Success -> {

                            snapshot = snapshot.copy(
                                data = outcome.data,
                                source = DataSource.REMOTE,
                                fetchedAt =
                                    System.currentTimeMillis()
                            )

                            statusSaveMessage =
                                "금전 항목을 저장했어요"
                        }

                        is SaveOutcome.Failure -> {

                            statusSaveMessage = outcome.message
                        }
                    }
                }

            } catch (e: CancellationException) {

                throw e

            } catch (e: Exception) {

                statusSaveMessage =
                    "금전 항목을 저장하지 못했어요"

            } finally {

                savingStatus = false
            }
        }
    }

    Scaffold(
        containerColor =
            DeskColors.Background,

        contentWindowInsets =
            WindowInsets(
                0,
                0,
                0,
                0
            ),

        bottomBar = {

            DashboardBottomNavigation(
                selectedTab = selectedTab,

                onTabSelected = { tab ->

                    selectedTab = tab
                }
            )
        }
    ) { innerPadding ->

        // A separate composition key prevents one tab's
        // scroll position from being reused by another tab.
        key(selectedTab) {

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(
                        innerPadding
                    )
                    .verticalScroll(
                        rememberScrollState()
                    )
                    .padding(
                        horizontal = 20.dp,

                        vertical = 12.dp
                    ),

                verticalArrangement =
                    Arrangement.spacedBy(12.dp)
            ) {

                when (selectedTab) {

                    // =========================================
                    // HOME
                    // =========================================

                    DashboardTab.HOME -> {

                        UpdateBanner(
                            state = updateState,
                            onAction = onUpdateAction
                        )

                        HeroSection(
                            now = now,

                            snapshot = snapshot,

                            refreshing = refreshing,

                            onSettingsClick = {

                                settingsVisible = true
                            }
                        )


                        // -------------------------------------
                        // Weather
                        // -------------------------------------

                        TodayWeatherCard(
                            state = weatherState
                        )
                    }


                    // =========================================
                    // SCHEDULE
                    // =========================================

                    DashboardTab.SCHEDULE -> {

                        DashboardTabHeader(
                            tab = DashboardTab.SCHEDULE,

                            onSettingsClick = {

                                settingsVisible = true
                            }
                        )


                        // -------------------------------------
                        // Remote + device calendar schedules
                        // -------------------------------------

                        ScheduleCalendarSection(
                            remoteItems =
                                data.schedule,

                            deviceScheduleItems = data.deviceSchedule,

                            calendar =
                                calendar,

                            onRequestPermission =
                                onRequestCalendarPermissions,

                            onAddEvent =
                                onAddCalendarEvent,

                            onAddRemote = {

                                if (!savingStatus) {

                                    editingSchedule = null
                                    statusSaveMessage = null
                                    scheduleDialogVisible = true
                                }
                            },

                            onEditRemote = { item ->

                                if (!savingStatus) {

                                    editingSchedule = item
                                    statusSaveMessage = null
                                    scheduleDialogVisible = true
                                }
                            }
                        )

                        SaveStatusBar(
                            saving = savingStatus,
                            message = statusSaveMessage
                        )

                    }


                    // =========================================
                    // TRANSIT
                    // =========================================

                    DashboardTab.TRANSIT -> {

                        DashboardTabHeader(
                            tab = DashboardTab.TRANSIT,

                            onSettingsClick = {

                                settingsVisible = true
                            }
                        )


                        // -------------------------------------
                        // 자동 기상 알람
                        // -------------------------------------

                        WakeAlarmCard(
                            settings = data.wakeAlarm,

                            departure = wakeDepartureInfo,

                            alarm = wakeAlarmState,

                            saving = savingStatus,

                            onServerEnabledChange = { enabled ->

                                saveWakeAlarmSettings(
                                    deviceEnabled = false,
                                    serverEnabled = enabled,
                                    prepMinutes =
                                        WakeAlarmScheduler.PREPARE_MINUTES
                                )
                            },

                            onSetDeparture = {

                                departureLauncher.launch(
                                    NightDepartureActivity.intent(
                                        context,
                                        NightDeparture.targetDateMillis(),
                                        newTask = false
                                    )
                                )
                            },

                            onSkipTomorrow = {

                                wakeAlarmScope.launch {

                                    val info = withContext(Dispatchers.IO) {

                                        NightDeparture.skipTargetDate(
                                            context,
                                            System.currentTimeMillis()
                                        )

                                        NightDeparture.read(context)
                                    }

                                    // 로컬 건너뛰기를 화면에 먼저 반영한다.
                                    wakeDepartureInfo = info

                                    val result = withContext(Dispatchers.IO) {
                                        WakeAlarmSync.push(
                                            context,
                                            prefs,
                                            info,
                                            context.packageName
                                        )
                                    }

                                    if (result is WakeAlarmSync.Result.Success) {

                                        NightDeparture.markSynced(
                                            context,
                                            result.info
                                        )

                                        val synced = result.info

                                        snapshot = snapshot.copy(
                                            data = snapshot.data.copy(
                                                wakeAlarm =
                                                    snapshot.data.wakeAlarm.copy(
                                                        departureDate = synced.departureDate,
                                                        departureTime = synced.departureTime,
                                                        departMillis = synced.departMillis,
                                                        skippedDate = if (synced.skipped) {
                                                            synced.skippedDate
                                                        } else "",
                                                        updatedAt = result.updatedAt,
                                                        updatedAtMillis = synced.updatedAtMillis
                                                    )
                                            )
                                        )
                                    }

                                    refreshWakeAlarm()
                                    refreshRequests.trySend(Unit)
                                }
                            },

                            onOpenSettings = {

                                wakeSettingsVisible = true
                            }
                        )

                        SaveStatusBar(
                            saving = savingStatus,
                            message = statusSaveMessage
                        )


                        // -------------------------------------
                        // Schedule transit briefing + live bus + favorites
                        // (shares one repository and one polling effect)
                        // -------------------------------------

                        TransitTripBriefingSection(
                            calendar = calendar,

                            schedule = data.schedule,

                            prefs = prefs,

                            isActive = selectedTab == DashboardTab.TRANSIT
                        )
                    }


                    // =========================================
                    // MONEY
                    // =========================================

                    DashboardTab.MONEY -> {

                        DashboardTabHeader(
                            tab = DashboardTab.MONEY,

                            onSettingsClick = {

                                settingsVisible = true
                            }
                        )


                        // -------------------------------------
                        // Financial information
                        // -------------------------------------

                        MoneySection(
                            items = data.money,

                            onEdit = { index ->

                                if (!savingStatus) {

                                    val item =
                                        data.money.getOrNull(index)

                                    if (item != null) {

                                        editingMoneyIndex = index
                                        editingMoneyItem = item
                                        statusSaveMessage = null
                                    }
                                }
                            }
                        )

                        SaveStatusBar(
                            saving = savingStatus,
                            message = statusSaveMessage
                        )
                    }


                    // =========================================
                    // MONITOR
                    // =========================================

                    DashboardTab.MONITOR -> {

                        DashboardTabHeader(
                            tab = DashboardTab.MONITOR,

                            onSettingsClick = {

                                settingsVisible = true
                            }
                        )

                        // -------------------------------------
                        // Absence guard (CCTV)
                        // -------------------------------------

                        CctvSection(
                            state = cctvState,

                            localCaptureEnabled = DeviceRole.isDocked,

                            devices = cctvDevices,

                            onAutoEnabledChange = {
                                enabled ->

                                cctvRepository.setAutoEnabled(
                                    enabled
                                )
                            },

                            onMonitoringChange = {
                                enabled ->

                                cctvRepository.setMonitoring(
                                    enabled
                                )
                            },

                            onSelectDevice = { device ->

                                cctvRepository.selectDevice(
                                    device
                                )

                                cctvDevices =
                                    cctvRepository
                                        .bondedDevices()
                            },

                            onClearDevice = {

                                cctvRepository.selectDevice(
                                    null
                                )
                            },

                            onRefreshDevices = {

                                cctvDevices =
                                    cctvRepository
                                        .refreshBondedDevices()
                            },

                            onRequestCameraPermission =
                                onRequestCameraPermission,

                            onRequestBluetoothPermission = onRequestBluetoothPermission,
                            repository = cctvRepository
                        )
                        if (!nightSleeping) PcControlCard(pcRepository)


                        // -------------------------------------
                        // Music and playback controls
                        // -------------------------------------

                        MusicSection(
                            items =
                                data.music,

                            nowPlaying =
                                displayedNowPlaying,

                            onMusicClick = { item ->

                                openSpotify(
                                    context = context,

                                    url = item.spotifyUrl
                                )
                            },

                            onNowPlayingClick =
                                onNowPlayingClick,

                            onSpotifyClick =
                                onSpotifyClick,

                            playbackControlEnabled =
                                !playbackControlBusy,

                            onPlaybackControl =
                                onPlaybackControl
                        )



                    }
                }


                // ---------------------------------------------
                // Existing dashboard footer
                // ---------------------------------------------

                DashboardFooter()
            }
        }
    }


    // ---------------------------------------------------------
    // Existing settings dialog
    // ---------------------------------------------------------

    // ---------------------------------------------------------
    // Remote schedule add/edit dialog
    // ---------------------------------------------------------

    if (scheduleDialogVisible) {

        val original = editingSchedule

        val deleteAction: (() -> Unit)? =
            original?.let { item ->

                {
                    submitRemoteSchedule(
                        original = item,
                        replacement = null
                    )
                }
            }

        ScheduleItemDialog(
            initial = original,

            onDismiss = {

                scheduleDialogVisible = false
                editingSchedule = null
            },

            onSave = { updated ->

                submitRemoteSchedule(
                    original = original,
                    replacement = updated
                )
            },

            onDelete = deleteAction
        )
    }

    // ---------------------------------------------------------
    // 기상 알람 설정 다이얼로그
    // ---------------------------------------------------------

    if (wakeSettingsVisible) {

        WakeAlarmSettingsDialog(
            settings = data.wakeAlarm,

            onDismiss = {

                wakeSettingsVisible = false
            },

            onSave = { serverEnabled ->

                saveWakeAlarmSettings(
                    deviceEnabled = false,
                    serverEnabled = serverEnabled,
                    prepMinutes =
                        WakeAlarmScheduler.PREPARE_MINUTES
                )
            }
        )
    }

    // ---------------------------------------------------------
    // 금전 항목 편집 다이얼로그
    // ---------------------------------------------------------

    val moneyTarget = editingMoneyItem
    val moneyIndex = editingMoneyIndex

    if (moneyTarget != null && moneyIndex != null) {

        MoneyItemDialog(
            initial = moneyTarget,

            onDismiss = {

                editingMoneyItem = null
                editingMoneyIndex = null
            },

            onSave = { updated ->

                saveMoneyItem(
                    index = moneyIndex,
                    updated = updated
                )
            }
        )
    }

    if (settingsVisible) {

        SettingsDialog(
            currentUrl =
                statusUrl,

            snapshot =
                snapshot,

            refreshing =
                refreshing,

            notificationAccess =
                notificationAccess,

            spotifyAuthStatus =
                spotifyAuthStatus,

            spotifyClientId =
                prefs.spotifyClientId,

            transitSubwayApiKey =
                prefs.transitSubwayApiKey,

            transitPublicApiKey =
                prefs.transitPublicApiKey,

            onOpenNotificationSettings =
                onOpenNotificationSettings,

            onSpotifyLogin = { clientId ->

                prefs.spotifyClientId =
                    clientId

                if (
                    spotifyAuth.startLogin(
                        clientId
                    )
                ) {

                    settingsVisible = false
                }
            },

            onSpotifyDisconnect = {

                spotifyAuth.disconnect()

                spotifyNowPlaying = null
            },

            onSave = {
                newUrl,
                clientId,
                seoulKey,
                publicKey ->

                prefs.statusUrl =
                    newUrl

                prefs.spotifyClientId =
                    clientId

                prefs.transitSubwayApiKey =
                    seoulKey

                prefs.transitPublicApiKey =
                    publicKey

                statusUrl =
                    newUrl

                settingsVisible = false

                refreshRequests.trySend(
                    Unit
                )
            },

            onRefresh = {

                refreshRequests.trySend(
                    Unit
                )
            },

            onDismiss = {

                settingsVisible = false
            },

            updateState = updateState,
            onCheckUpdate = onCheckUpdate,
            onUpdateAction = onUpdateAction
        )
    }
}


// -------------------------------------------------------------
// Bottom navigation
// -------------------------------------------------------------

@Composable
private fun DashboardBottomNavigation(
    selectedTab: DashboardTab,
    onTabSelected: (DashboardTab) -> Unit
) {

    Column(
        modifier =
            Modifier.fillMaxWidth()
    ) {

        HorizontalDivider(
            color =
                DeskColors.Border,

            thickness =
                1.dp
        )

        NavigationBar(
            modifier =
                Modifier.fillMaxWidth(),

            containerColor =
                DeskColors.Surface,

            contentColor =
                DeskColors.TextPrimary,

            tonalElevation =
                0.dp,

            windowInsets =
                WindowInsets(
                    0,
                    0,
                    0,
                    0
                )
        ) {

            DashboardTab.values().forEach { tab ->

                val selected =
                    selectedTab == tab

                NavigationBarItem(
                    selected =
                        selected,

                    onClick = {

                        onTabSelected(
                            tab
                        )
                    },

                    icon = {

                        Text(
                            text =
                                tab.symbol,

                            fontSize =
                                22.sp,

                            fontWeight =
                                if (selected) {

                                    FontWeight.Bold

                                } else {

                                    FontWeight.Normal
                                }
                        )
                    },

                    label = {

                        Text(
                            text = stringResource(
                                tab.labelResource
                            ),

                            fontSize =
                                10.sp,

                            fontWeight =
                                if (selected) {

                                    FontWeight.SemiBold

                                } else {

                                    FontWeight.Normal
                                },

                            maxLines = 1,

                            overflow =
                                TextOverflow.Ellipsis
                        )
                    },

                    alwaysShowLabel =
                        true,

                    colors =
                        NavigationBarItemDefaults.colors(
                            selectedIconColor =
                                DeskColors.Background,

                            selectedTextColor =
                                DeskColors.Green,

                            indicatorColor =
                                DeskColors.Green,

                            unselectedIconColor =
                                DeskColors.TextSecondary,

                            unselectedTextColor =
                                DeskColors.TextSecondary
                        )
                )
            }
        }
    }
}


// -------------------------------------------------------------
// Header for non-home tabs
//
// HOME uses HeroSection instead of this compact header.
// -------------------------------------------------------------

@Composable
private fun DashboardTabHeader(
    tab: DashboardTab,
    onSettingsClick: () -> Unit
) {

    Column(
        modifier =
            Modifier.fillMaxWidth(),

        verticalArrangement =
            Arrangement.spacedBy(4.dp)
    ) {

        Row(
            modifier =
                Modifier.fillMaxWidth(),

            horizontalArrangement =
                Arrangement.SpaceBetween,

            verticalAlignment =
                Alignment.CenterVertically
        ) {

            Text(
                text = stringResource(
                    tab.labelResource
                ),

                modifier =
                    Modifier.weight(1f),

                color =
                    DeskColors.TextPrimary,

                fontSize =
                    20.sp,

                fontWeight =
                    FontWeight.Bold
            )

            IconButton(
                onClick =
                    onSettingsClick
            ) {

                Icon(
                    painter = painterResource(
                        id = R.drawable.ic_settings
                    ),

                    contentDescription =
                        stringResource(
                            R.string.settings
                        ),

                    modifier =
                        Modifier.size(24.dp),

                    tint =
                        DeskColors.TextSecondary
                )
            }
        }

        HorizontalDivider(
            color =
                DeskColors.Border,

            thickness =
                1.dp
        )
    }
}


// -------------------------------------------------------------
// Existing dashboard footer
// -------------------------------------------------------------

@Composable
private fun DashboardFooter() {

    HorizontalDivider(
        color =
            DeskColors.Border
    )

    Row(
        modifier =
            Modifier.fillMaxWidth(),

        horizontalArrangement =
            Arrangement.SpaceBetween,

        verticalAlignment =
            Alignment.CenterVertically
    ) {

        Text(
            text = "PICKLE DESK · v" + BuildConfig.VERSION_NAME,

            color =
                DeskColors.TextSecondary,

            fontSize =
                11.sp
        )

        Text(
            text = stringResource(
                R.string.footer_refresh
            ),

            color =
                DeskColors.TextSecondary,

            fontSize =
                11.sp
        )
    }
}
