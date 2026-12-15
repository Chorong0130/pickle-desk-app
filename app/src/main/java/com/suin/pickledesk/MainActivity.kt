package com.suin.pickledesk

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.suin.pickledesk.data.AppUpdater
import com.suin.pickledesk.data.CctvRepository
import com.suin.pickledesk.data.CalendarRepository
import com.suin.pickledesk.data.CustomItemsRepository
import com.suin.pickledesk.data.Prefs
import com.suin.pickledesk.data.SpotifyAuthManager
import com.suin.pickledesk.data.SpotifyRepository
import com.suin.pickledesk.data.StatusRepository
import com.suin.pickledesk.data.WeatherRepository
import com.suin.pickledesk.media.LocalMediaRepository
import com.suin.pickledesk.ui.DashboardScreen
import com.suin.pickledesk.ui.PickleDeskTheme


class MainActivity : ComponentActivity() {

    private companion object {

        const val TAG = "MainActivity"
    }


    // ---------------------------------------------------------
    // Application repositories
    // ---------------------------------------------------------

    private lateinit var prefs: Prefs
    private var openMonitorRequest by mutableStateOf(0)


    private lateinit var statusRepository: StatusRepository

    private lateinit var weatherRepository: WeatherRepository

    private lateinit var spotifyAuth: SpotifyAuthManager

    private lateinit var spotifyRepository: SpotifyRepository

    private lateinit var localMediaRepository: LocalMediaRepository

    private lateinit var calendarRepository: CalendarRepository

    private lateinit var customItemsRepository: CustomItemsRepository


    // ---------------------------------------------------------
    // Immersive fullscreen controller
    // ---------------------------------------------------------

    private lateinit var insetsController:
        WindowInsetsControllerCompat


    // ---------------------------------------------------------
    // 기기 판별
    //
    // 거치대(토스 프론트)만 풀스크린으로 쓴다. 일반 폰에서는 시스템
    // 내비게이션바를 그대로 두어 뒤로가기·홈 제스처를 가리지 않는다.
    //
    // 토스 프론트 실측값: BRAND=Phh, MODEL=Phh-Treble vanilla,
    // PRODUCT=lineage_arm64_bvS (MANUFACTURER 는 unknown 으로 나온다).
    // ---------------------------------------------------------

    private val isDockedDevice: Boolean by lazy {
        val brand = Build.BRAND.orEmpty()
        val model = Build.MODEL.orEmpty()
        val product = Build.PRODUCT.orEmpty()

        val trebleGsi =
            brand.equals("Phh", ignoreCase = true) ||
                model.startsWith(
                    "Phh-Treble",
                    ignoreCase = true
                ) ||
                model.startsWith(
                    "Phh_Treble",
                    ignoreCase = true
                )

        val dockProduct =
            product.equals(
                "lineage_arm64_bvS",
                ignoreCase = true
            )

        trebleGsi || dockProduct
    }


    // ---------------------------------------------------------
    // Calendar permission state
    //
    // Compose observes this state and automatically recomposes
    // DashboardScreen when the permission result changes.
    // ---------------------------------------------------------

    private var hasCalendarPermission by mutableStateOf(false)


    // ---------------------------------------------------------
    // CCTV 권한 상태
    // ---------------------------------------------------------

    private var hasCameraPermission = false

    private lateinit var cctvRepository: CctvRepository

    private var hasBluetoothPermission by mutableStateOf(false)


    // ---------------------------------------------------------
    // Camera runtime permission launcher
    // ---------------------------------------------------------

    private val cameraPermissionLauncher =
        registerForActivityResult(
            ActivityResultContracts.RequestPermission()
        ) { granted ->

            hasCameraPermission =
                granted &&
                    checkSelfPermission(
                        Manifest.permission.CAMERA
                    ) == PackageManager.PERMISSION_GRANTED

            if (::cctvRepository.isInitialized) {

                cctvRepository.onCameraPermissionResult(
                    hasCameraPermission
                )
            }

        }


    // ---------------------------------------------------------
    // Bluetooth runtime permission launcher
    //
    // Android 12(API 31) 이상에서만 런타임 권한이 필요하다.
    // ---------------------------------------------------------

    private val bluetoothPermissionLauncher =
        registerForActivityResult(
            ActivityResultContracts.RequestMultiplePermissions()
        ) {

            hasBluetoothPermission =
                hasBluetoothPermissions()

            if (::cctvRepository.isInitialized) {

                cctvRepository.onBluetoothPermissionResult(
                    hasBluetoothPermission
                )
            }

            Log.d(
                TAG,
                "Bluetooth permission granted: " +
                    hasBluetoothPermission
            )
        }


    // ---------------------------------------------------------
    // 알림 권한 (Android 13+) — 자동 기상 알람 알림에 필요
    // ---------------------------------------------------------

    private val notificationPermissionLauncher =
        registerForActivityResult(
            ActivityResultContracts.RequestPermission()
        ) { granted ->
            Log.d(
                TAG,
                "Notification permission granted: " +
                    granted
            )
        }


    // ---------------------------------------------------------
    // Calendar runtime permission launcher
    // ---------------------------------------------------------

    private val calendarPermissionLauncher =
        registerForActivityResult(
            ActivityResultContracts.RequestMultiplePermissions()
        ) { result ->

            hasCalendarPermission =
                result[Manifest.permission.READ_CALENDAR] == true &&
                    result[Manifest.permission.WRITE_CALENDAR] == true

            Log.d(
                TAG,
                "Calendar permission granted: " +
                    hasCalendarPermission
            )
        }


    // ---------------------------------------------------------
    // Activity creation
    // ---------------------------------------------------------

    override fun onCreate(
        savedInstanceState: Bundle?
    ) {

        super.onCreate(
            savedInstanceState
        )


        // -----------------------------------------------------
        // Edge-to-edge window configuration
        // -----------------------------------------------------

        WindowCompat.setDecorFitsSystemWindows(
            window,
            !isDockedDevice
        )


        // -----------------------------------------------------
        // Prevent automatic screen timeout
        //
        // DashboardScreen additionally maintains
        // LocalView.keepScreenOn through DisposableEffect.
        // -----------------------------------------------------

        window.addFlags(
            WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        )


        // -----------------------------------------------------
        // Immersive fullscreen
        //
        // System bars are normally hidden.
        // Swiping from a system edge temporarily reveals them.
        // Android automatically hides the transient bars again.
        // -----------------------------------------------------

        insetsController =
            WindowInsetsControllerCompat(
                window,
                window.decorView
            )

        enableImmersiveMode()


        // -----------------------------------------------------
        // Initialize existing repositories
        // -----------------------------------------------------

        prefs = Prefs(
            applicationContext
        )

        statusRepository = StatusRepository(
            context = applicationContext,

            prefs = prefs
        )

        weatherRepository =
            WeatherRepository()

        spotifyAuth = SpotifyAuthManager(
            context = applicationContext,

            prefs = prefs
        )

        spotifyRepository = SpotifyRepository(
            prefs = prefs,

            auth = spotifyAuth
        )

        localMediaRepository = LocalMediaRepository(
            context = applicationContext
        )






        hasCameraPermission =
            checkSelfPermission(
                Manifest.permission.CAMERA
            ) == PackageManager.PERMISSION_GRANTED


        // -----------------------------------------------------
        // Initialize the absence guard (CCTV) repository
        // -----------------------------------------------------

        cctvRepository = CctvRepository(
            context = applicationContext,
            prefs = prefs
        )

        hasBluetoothPermission = hasBluetoothPermissions()


        // -----------------------------------------------------
        // Initialize device calendar repository
        // -----------------------------------------------------

        calendarRepository =
            CalendarRepository(
                applicationContext
            )


        // -----------------------------------------------------
        // Initialize persistent user customization repository
        // -----------------------------------------------------

        customItemsRepository =
            CustomItemsRepository(
                applicationContext
            )


        // -----------------------------------------------------
        // Restore the current calendar permission state
        // -----------------------------------------------------

        hasCalendarPermission =
            hasCalendarPermissions()


        // -----------------------------------------------------
        // 자동 기상 알람 알림 권한
        // -----------------------------------------------------

        if (
            Build.VERSION.SDK_INT >=
            Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(
                Manifest.permission.POST_NOTIFICATIONS
            ) != PackageManager.PERMISSION_GRANTED
        ) {

            notificationPermissionLauncher.launch(
                Manifest.permission.POST_NOTIFICATIONS
            )
        }


        // -----------------------------------------------------
        // Compose content
        // -----------------------------------------------------

        if (intent?.getStringExtra("openTab") == "MONITOR") openMonitorRequest++
        setContent {

            val updateScope = rememberCoroutineScope()

            val appUpdater = remember(prefs, updateScope) {
                AppUpdater(
                    context = applicationContext,
                    prefs = prefs,
                    scope = updateScope
                )
            }

            val updateState by
                appUpdater.state.collectAsStateWithLifecycle()

            LaunchedEffect(appUpdater) {
                appUpdater.check(manual = false)
            }

            PickleDeskTheme {

                com.suin.pickledesk.ui.NightModeHost(this@MainActivity, prefs) { nightSleeping ->
                DashboardScreen(
                    prefs =
                        prefs,

                    statusRepository =
                        statusRepository,

                    weatherRepository =
                        weatherRepository,

                    spotifyAuth =
                        spotifyAuth,

                    spotifyRepository =
                        spotifyRepository,

                    localMediaRepository =
                        localMediaRepository,


                    onRequestCameraPermission = {

                        requestCameraPermission()
                    },

                    cctvRepository =
                        cctvRepository,

                    hasBluetoothPermission =
                        hasBluetoothPermission,

                    onRequestBluetoothPermission = {

                        requestBluetoothPermissions()
                    },


                    calendarRepository =
                        calendarRepository,

                    customItemsRepository =
                        customItemsRepository,

                    hasCalendarPermission =
                        hasCalendarPermission,

                    onRequestCalendarPermissions = { requestCalendarPermissions() },
                    openMonitorRequest = openMonitorRequest,
                    nightSleeping = nightSleeping,
                    updateState = updateState,
                    onCheckUpdate = {
                        appUpdater.check(manual = true)
                    },
                    onUpdateAction = {
                        appUpdater.downloadOrInstall(
                            activity = this@MainActivity
                        )
                    }
                )
                }
            }
        }


        // -----------------------------------------------------
        // Handle a cold start from the Spotify redirect URI
        // -----------------------------------------------------

        spotifyAuth.handleCallback(
            intent?.data
        )
    }


    // ---------------------------------------------------------
    // Activity resumed
    //
    // Recheck calendar permissions because they may have been
    // changed externally through Android application settings.
    // ---------------------------------------------------------

    override fun onResume() {

        super.onResume()


        // -----------------------------------------------------
        // CCTV 카메라 권한 상태 갱신
        // -----------------------------------------------------

        hasCameraPermission =
            checkSelfPermission(
                Manifest.permission.CAMERA
            ) == PackageManager.PERMISSION_GRANTED


        // -----------------------------------------------------
        // Start the absence guard (CCTV) monitor
        // -----------------------------------------------------

        hasBluetoothPermission = hasBluetoothPermissions()

        if (::cctvRepository.isInitialized) {

            try {

                cctvRepository.start()

            } catch (e: Exception) {

                Log.w(
                    TAG,
                    "Failed to start CCTV monitor",
                    e
                )
            }
        }


        // -----------------------------------------------------
        // Refresh calendar permission state
        // -----------------------------------------------------

        hasCalendarPermission =
            hasCalendarPermissions()


        // -----------------------------------------------------
        // Restore immersive fullscreen
        // -----------------------------------------------------

        enableImmersiveMode()



    }


    // ---------------------------------------------------------
    // Activity paused
    //
    // Pause the absence guard (CCTV) monitor.
    // ---------------------------------------------------------

    override fun onPause() {

        if (::cctvRepository.isInitialized) {

            try {

                cctvRepository.pause()

            } catch (e: Exception) {

                Log.w(
                    TAG,
                    "Failed to pause CCTV monitor",
                    e
                )
            }
        }


        super.onPause()
    }


    // ---------------------------------------------------------
    // Activity destroyed
    //
    // Shut down the absence guard (CCTV) monitor.
    // ---------------------------------------------------------

    override fun onDestroy() {

        if (::cctvRepository.isInitialized) {

            try {

                cctvRepository.shutdown()

            } catch (e: Exception) {

                Log.w(
                    TAG,
                    "Failed to shut down CCTV monitor",
                    e
                )
            }
        }


        super.onDestroy()
    }


    // ---------------------------------------------------------
    // Spotify OAuth redirect callback
    //
    // Handles redirect intents delivered to an existing
    // MainActivity instance.
    // ---------------------------------------------------------

    override fun onNewIntent(
        intent: Intent
    ) {

        super.onNewIntent(
            intent
        )

        setIntent(
            intent
        )
        if (intent.getStringExtra("openTab") == "MONITOR") openMonitorRequest++

        if (
            ::spotifyAuth.isInitialized
        ) {

            spotifyAuth.handleCallback(
                intent.data
            )
        }
    }


    // ---------------------------------------------------------
    // Window focus changes
    //
    // Reapply immersive mode after returning from system
    // settings, permission dialogs and other popup windows.
    // ---------------------------------------------------------

    override fun onWindowFocusChanged(
        hasFocus: Boolean
    ) {

        super.onWindowFocusChanged(
            hasFocus
        )

        if (hasFocus) {

            enableImmersiveMode()
        }
    }


    // ---------------------------------------------------------
    // Immersive fullscreen helper
    //
    // WindowInsetsControllerCompat provides compatibility
    // across Android versions supported by minSdk 24.
    //
    // No deprecated systemUiVisibility flags are required.
    // ---------------------------------------------------------

    private fun enableImmersiveMode() {

        if (
            !::insetsController.isInitialized
        ) {

            insetsController =
                WindowInsetsControllerCompat(
                    window,

                    window.decorView
                )
        }

        if (isDockedDevice) {

            insetsController.systemBarsBehavior =
                WindowInsetsControllerCompat
                    .BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE

            insetsController.hide(
                WindowInsetsCompat.Type.systemBars()
            )

        } else {

            // 일반 폰: 숨기지 않고 상태바·내비게이션바를 그대로 보여 준다.
            insetsController.systemBarsBehavior =
                WindowInsetsControllerCompat
                    .BEHAVIOR_DEFAULT

            insetsController.show(
                WindowInsetsCompat.Type.systemBars()
            )
        }
    }


    // ---------------------------------------------------------
    // Check calendar permissions
    //
    // Both permissions are required because Pickle Desk
    // reads existing calendar events and creates new events.
    // ---------------------------------------------------------

    private fun hasCalendarPermissions(): Boolean {

        val readGranted =
            checkSelfPermission(
                Manifest.permission.READ_CALENDAR
            ) == PackageManager.PERMISSION_GRANTED

        val writeGranted =
            checkSelfPermission(
                Manifest.permission.WRITE_CALENDAR
            ) == PackageManager.PERMISSION_GRANTED

        return readGranted && writeGranted
    }


    private fun hasBluetoothPermissions(): Boolean {

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {

            val bluetoothGranted =
                checkSelfPermission(
                    Manifest.permission.BLUETOOTH
                ) == PackageManager.PERMISSION_GRANTED

            val locationGranted =
                checkSelfPermission(
                    Manifest.permission.ACCESS_FINE_LOCATION
                ) == PackageManager.PERMISSION_GRANTED

            return bluetoothGranted && locationGranted
        }

        val connectGranted =
            checkSelfPermission(
                Manifest.permission.BLUETOOTH_CONNECT
            ) == PackageManager.PERMISSION_GRANTED

        val scanGranted =
            checkSelfPermission(
                Manifest.permission.BLUETOOTH_SCAN
            ) == PackageManager.PERMISSION_GRANTED

        return connectGranted && scanGranted
    }


    private fun requestBluetoothPermissions() {

        hasBluetoothPermission = hasBluetoothPermissions()

        if (hasBluetoothPermission) {

            if (::cctvRepository.isInitialized) {

                cctvRepository.onBluetoothPermissionResult(
                    true
                )
            }

            return
        }

        try {

            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {

                /*
                 * Android 11 이하에서는 블루투스 기기 검색에
                 * 위치 권한이 필요하다.
                 */
                if (
                    checkSelfPermission(
                        Manifest.permission.ACCESS_FINE_LOCATION
                    ) != PackageManager.PERMISSION_GRANTED
                ) {

                    bluetoothPermissionLauncher.launch(
                        arrayOf(
                            Manifest.permission.ACCESS_FINE_LOCATION
                        )
                    )

                } else {

                    hasBluetoothPermission =
                        hasBluetoothPermissions()

                    if (::cctvRepository.isInitialized) {

                        cctvRepository.onBluetoothPermissionResult(
                            hasBluetoothPermission
                        )
                    }
                }

            } else {

                bluetoothPermissionLauncher.launch(
                    arrayOf(
                        Manifest.permission.BLUETOOTH_CONNECT,
                        Manifest.permission.BLUETOOTH_SCAN
                    )
                )
            }

        } catch (e: Exception) {

            Log.w(
                TAG,
                "Failed to request bluetooth permissions",
                e
            )
        }
    }


    private fun requestCameraPermission() {

        hasCameraPermission =
            checkSelfPermission(
                Manifest.permission.CAMERA
            ) == PackageManager.PERMISSION_GRANTED

        if (hasCameraPermission) {
            if (::cctvRepository.isInitialized) {
                cctvRepository.onCameraPermissionResult(true)
            }
            return
        }

        try {
            cameraPermissionLauncher.launch(
                Manifest.permission.CAMERA
            )
        } catch (e: Exception) {
            Log.w(
                TAG,
                "Failed to request camera permission",
                e
            )

            hasCameraPermission =
                checkSelfPermission(
                    Manifest.permission.CAMERA
                ) == PackageManager.PERMISSION_GRANTED

            if (::cctvRepository.isInitialized) {
                cctvRepository.onCameraPermissionResult(
                    hasCameraPermission
                )
            }
        }
    }


    // ---------------------------------------------------------
    // Request calendar runtime permissions
    //
    // Called from ScheduleCalendarSection through the
    // DashboardScreen permission callback.
    // ---------------------------------------------------------

    private fun requestCalendarPermissions() {

        // Permissions may already have been granted
        // through Android application settings.
        hasCalendarPermission =
            hasCalendarPermissions()

        if (hasCalendarPermission) {

            return
        }

        try {

            calendarPermissionLauncher.launch(
                arrayOf(
                    Manifest.permission.READ_CALENDAR,

                    Manifest.permission.WRITE_CALENDAR
                )
            )

        } catch (e: Exception) {

            Log.w(
                TAG,
                "Unable to request calendar permissions",
                e
            )

            hasCalendarPermission =
                hasCalendarPermissions()
        }
    }
}
