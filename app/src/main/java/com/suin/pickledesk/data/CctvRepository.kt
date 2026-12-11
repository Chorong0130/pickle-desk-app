package com.suin.pickledesk.data

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Base64
import android.util.Log
import android.util.Size
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import java.util.concurrent.Executors
import kotlin.math.abs

/**
 * 부재중 방범 감시에서 기준이 되는 블루투스 기기.
 */
data class CctvDevice(
    val name: String,
    val address: String
)

/**
 * 감지된 움직임 1건의 기록.
 */
data class CctvEvent(
    val id: String,
    val timestamp: Long,
    val score: Float,
    val note: String,
    val uploaded: Boolean,
    val uploadError: String? = null
)

/**
 * 부재중 방범 감시의 현재 상태.
 */
data class CctvState(
    val autoEnabled: Boolean = true,
    val monitoring: Boolean = false,
    val armedByAuto: Boolean = false,
    val targetDeviceName: String = "",
    val targetDeviceAddress: String = "",
    val targetConnected: Boolean = false,
    val disconnectedSeconds: Long = 0L,
    val bluetoothAvailable: Boolean = false,
    val bluetoothPermissionGranted: Boolean = false,
    val cameraPermissionGranted: Boolean = false,
    val cameraRunning: Boolean = false,
    val detectionCount: Long = 0L,
    val lastEvent: CctvEvent? = null,
    val events: List<CctvEvent> = emptyList(),
    val pendingUploads: Int = 0,
    val lastError: String? = null,
    val lastUploadAt: Long = 0L,
    val targetNearby: Boolean = false,
    val targetDetectedByScan: Boolean = false,
    val phoneAtHome: Boolean? = null
)

/**
 * 부재중 방범 감시 저장소.
 *
 * - 페어링된 기준 블루투스 기기의 연결 상태를 5초 간격으로 확인한다.
 * - 연결이 60초 이상 끊기면 자동으로 감시를 시작하고,
 *   다시 연결되면 자동 감시를 종료한다.
 * - 수동 감시는 자동 종료 조건에서 제외한다.
 * - 감시 중에는 후면 카메라로 움직임을 감지하고,
 *   임계값 이상이면 JPEG을 촬영해 로그를 남기고
 *   홈서버(`POST /api/cctv/event`)로 조용히 전송한다.

 */
@SuppressLint("MissingPermission")
class CctvRepository(
    context: Context,
    private val prefs: Prefs
) {

    companion object {
        private const val TAG = "CctvRepository"

        private const val CHECK_INTERVAL_MS = 5_000L
        private const val DISCONNECT_DELAY_MS = 60_000L

        private const val PROXIMITY_SCAN_INTERVAL_MS = 20_000L
        private const val PROXIMITY_SDP_INTERVAL_MS = 20_000L
        private const val PRESENCE_HOLD_MS = 60_000L

        private const val ANALYSIS_INTERVAL_MS = 1_000L
        private const val CAPTURE_COOLDOWN_MS = 15_000L
        private const val WARMUP_MS = 3_000L
        private const val PIXEL_DELTA_THRESHOLD = 28
        private const val MOTION_PIXEL_RATIO = 0.12f
        private const val CONSECUTIVE_MOTION_HITS = 2

        private const val MAX_EVENTS = 20
        private const val SAMPLE_WIDTH = 32
        private const val SAMPLE_HEIGHT = 24

        private const val UPLOAD_TIMEOUT_MS = 20_000
        private const val MAX_JPEG_BYTES = 700 * 1024
        private const val MAX_BODY_BYTES = 1024 * 1024

        private const val KEY_AUTO = "cctv_auto_enabled"
        private const val KEY_DEVICE_NAME = "cctv_device_name"
        private const val KEY_DEVICE_ADDRESS = "cctv_device_address"
        private const val KEY_EVENTS = "cctv_events"
        private const val KEY_COUNT = "cctv_detection_count"
        private const val KEY_LAST_UPLOAD = "cctv_last_upload_at"
    }

    private val appContext = context.applicationContext

    private val settings = appContext.getSharedPreferences(
        "pickle_desk_settings",
        Context.MODE_PRIVATE
    )

    private val handler = Handler(
        Looper.getMainLooper()
    )

    private val mainExecutor =
        ContextCompat.getMainExecutor(appContext)

    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.Main.immediate
    )

    private val analysisExecutor =
        Executors.newSingleThreadExecutor { runnable ->
            Thread(
                runnable,
                "PickleDesk-CctvAnalysis"
            )
        }

    private val bluetoothManager =
        appContext.getSystemService(
            Context.BLUETOOTH_SERVICE
        ) as? BluetoothManager

    private val bluetoothAdapter: BluetoothAdapter?
        get() = bluetoothManager?.adapter

    private val initialEvents = loadEvents()

    private val _state = MutableStateFlow(
        CctvState(
            autoEnabled = settings.getBoolean(
                KEY_AUTO,
                true
            ),

            targetDeviceName = settings.getString(
                KEY_DEVICE_NAME,
                ""
            ).orEmpty(),

            targetDeviceAddress = settings.getString(
                KEY_DEVICE_ADDRESS,
                ""
            ).orEmpty(),

            bluetoothAvailable =
                bluetoothAdapter != null,

            bluetoothPermissionGranted =
                hasBluetoothPermission(),

            cameraPermissionGranted =
                hasCameraPermission(),

            detectionCount = settings.getLong(
                KEY_COUNT,
                0L
            ),

            lastEvent = initialEvents.firstOrNull(),

            events = initialEvents,

            lastUploadAt = settings.getLong(
                KEY_LAST_UPLOAD,
                0L
            )
        )
    )

    val state: StateFlow<CctvState> =
        _state.asStateFlow()

    private var active = false

    private var destroyed = false

    private var receiverRegistered = false

    private var disconnectedSince: Long? = null

    private var lastKnownConnected: Boolean? = null

    private var aclConnected: Boolean? = null

    private var previouslySeenInGatt = false

    /**
     * 마지막으로 기준 기기를 확인한 시각이다.
     *
     * 연결 상태나 블루투스 검색으로 기기를 발견하면
     * 갱신하고, [PRESENCE_HOLD_MS] 동안은 근접 상태로 본다.
     */
    private var lastSeenAt = 0L

    private var lastDiscoveryAt = 0L

    private var lastSdpRequestAt = 0L

    private var discoveryInFlight = false

    /**
     * 수동으로 감시를 중지한 뒤 같은 부재중 세션에서
     * 자동 감시가 다시 시작되지 않도록 한다.
     */
    private var autoSuppressed = false

    private var phoneAtHome: Boolean? = null

    private var cameraProvider: ProcessCameraProvider? = null

    private var cameraLifecycleOwner: CctvLifecycleOwner? = null

    private var imageAnalysis: ImageAnalysis? = null

    private var imageCapture: ImageCapture? = null

    private var cameraStarting = false


    private var captureInFlight = false

    private var generation = 0L

    private var lastCaptureAt = -CAPTURE_COOLDOWN_MS

    // ---------------------------------------------------------
    // Camera lifecycle
    // ---------------------------------------------------------

    private class CctvLifecycleOwner : LifecycleOwner {

        private val registry =
            LifecycleRegistry(this)

        override val lifecycle: Lifecycle
            get() = registry

        fun start() {
            registry.currentState =
                Lifecycle.State.RESUMED
        }

        fun destroy() {
            registry.currentState =
                Lifecycle.State.DESTROYED
        }
    }

    private class AnalysisSession(
        val generation: Long
    ) {

        var lastAnalysisAt = -ANALYSIS_INTERVAL_MS

        var previousFrame: IntArray? = null

        var warmupUntil = 0L

        var hits = 0
    }

    // ---------------------------------------------------------
    // Bluetooth receiver
    // ---------------------------------------------------------

    private val bluetoothReceiver = object : BroadcastReceiver() {

        override fun onReceive(
            context: Context?,
            intent: Intent?
        ) {

            if (!active || destroyed) {
                return
            }

            val action = intent?.action ?: return

            if (
                action ==
                BluetoothAdapter.ACTION_DISCOVERY_FINISHED
            ) {
                discoveryInFlight = false
                return
            }

            if (action == BluetoothAdapter.ACTION_STATE_CHANGED) {

                val adapterState = intent.getIntExtra(
                    BluetoothAdapter.EXTRA_STATE,
                    BluetoothAdapter.ERROR
                )

                if (adapterState != BluetoothAdapter.STATE_ON) {
                    aclConnected = null
                    lastKnownConnected = null
                    previouslySeenInGatt = false
                    disconnectedSince = null
                    resetProximityTracking()
                }

                checkBluetooth()
                return
            }

            if (!hasBluetoothPermission()) {
                return
            }

            val device = try {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra<BluetoothDevice>(
                    BluetoothDevice.EXTRA_DEVICE
                )
            } catch (_: Exception) {
                null
            } ?: return

            val address = try {
                device.address
            } catch (_: SecurityException) {
                return
            }

            if (
                !address.equals(
                    _state.value.targetDeviceAddress,
                    ignoreCase = true
                )
            ) {
                return
            }

            when (action) {

                BluetoothDevice.ACTION_ACL_CONNECTED -> {
                    aclConnected = true
                    lastKnownConnected = true
                    lastSeenAt = SystemClock.elapsedRealtime()
                }

                BluetoothDevice.ACTION_ACL_DISCONNECTED -> {
                    aclConnected = false
                    lastKnownConnected = false
                    previouslySeenInGatt = false
                }

                BluetoothDevice.ACTION_FOUND -> {
                    lastSeenAt = SystemClock.elapsedRealtime()

                    // 기준 기기를 찾았으므로 검색을 종료한다.
                    cancelProximityDiscovery(
                        ownedOnly = false
                    )
                }

                /*
                 * 일반 검색으로 잡히지 않는 페어링 기기는
                 * SDP 서비스 조회 결과로 근접 여부를 갱신한다.
                 */
                BluetoothDevice.ACTION_UUID -> {

                    @Suppress("DEPRECATION")
                    val uuids = intent.getParcelableArrayExtra(
                        BluetoothDevice.EXTRA_UUID
                    )

                    if (uuids.isNullOrEmpty()) {
                        Log.d(TAG, "SDP response empty")
                        return
                    }

                    lastSeenAt = SystemClock.elapsedRealtime()

                    Log.d(
                        TAG,
                        "SDP response received: ${uuids.size} UUIDs"
                    )
                }

                else -> return
            }

            checkBluetooth()
        }
    }

    private val checkRunnable = object : Runnable {

        override fun run() {

            if (!active || destroyed) {
                return
            }

            try {
                checkBluetooth()
            } catch (e: Exception) {
                Log.w(TAG, "Bluetooth check failed", e)
            } finally {
                if (active && !destroyed) {
                    handler.postDelayed(
                        this,
                        CHECK_INTERVAL_MS
                    )
                }
            }
        }
    }

    // ---------------------------------------------------------
    // Public lifecycle
    // ---------------------------------------------------------

    fun start() {
        runOnMain {
            if (destroyed || active) {
                return@runOnMain
            }

            active = true

            disconnectedSince = null
            aclConnected = null
            lastKnownConnected = null
            previouslySeenInGatt = false
            resetProximityTracking()

            refreshPermissions()
            registerBluetoothReceiver()

            handler.removeCallbacks(checkRunnable)
            handler.post(checkRunnable)
        }
    }

    fun pause() {
        runOnMain {
            if (!active || destroyed) {
                return@runOnMain
            }

            active = false

            handler.removeCallbacks(checkRunnable)
            resetProximityTracking()
            unregisterBluetoothReceiver()

            disconnectedSince = null

            val current = _state.value

            _state.value = current.copy(
                monitoring = if (current.armedByAuto) {
                    false
                } else {
                    current.monitoring
                },

                armedByAuto = false,

                targetConnected = false,
                targetNearby = false,
                targetDetectedByScan = false,
                disconnectedSeconds = 0L
            )

            stopCamera()
        }
    }

    fun shutdown() {
        runOnMain {
            if (destroyed) {
                return@runOnMain
            }

            destroyed = true
            active = false

            handler.removeCallbacks(checkRunnable)
            resetProximityTracking()
            unregisterBluetoothReceiver()
            stopCamera()

            val updatedEvents = _state.value.events.map {
                if (!it.uploaded && it.uploadError == null) {
                    it.copy(
                        uploadError = "앱 종료로 전송 중단"
                    )
                } else {
                    it
                }
            }

            _state.value = _state.value.copy(
                monitoring = false,
                armedByAuto = false,
                targetConnected = false,
                targetNearby = false,
                targetDetectedByScan = false,
                disconnectedSeconds = 0L,
                cameraRunning = false,
                pendingUploads = 0,
                events = updatedEvents,
                lastEvent = updatedEvents.firstOrNull()
            )

            persistEvents()

            scope.cancel()
            analysisExecutor.shutdown()
        }
    }

    // ---------------------------------------------------------
    // Permissions
    // ---------------------------------------------------------

    private fun hasCameraPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun hasBluetoothPermission(): Boolean {

        if (
            Build.VERSION.SDK_INT <
            Build.VERSION_CODES.S
        ) {
            val bluetoothGranted =
                ContextCompat.checkSelfPermission(
                    appContext,
                    Manifest.permission.BLUETOOTH
                ) == PackageManager.PERMISSION_GRANTED

            val locationGranted =
                ContextCompat.checkSelfPermission(
                    appContext,
                    Manifest.permission.ACCESS_FINE_LOCATION
                ) == PackageManager.PERMISSION_GRANTED

            return bluetoothGranted && locationGranted
        }

        val connectGranted =
            ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.BLUETOOTH_CONNECT
            ) == PackageManager.PERMISSION_GRANTED

        val scanGranted =
            ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.BLUETOOTH_SCAN
            ) == PackageManager.PERMISSION_GRANTED

        return connectGranted && scanGranted
    }

    private fun refreshPermissions() {
        _state.value = _state.value.copy(
            bluetoothAvailable = bluetoothAdapter != null,
            bluetoothPermissionGranted =
                hasBluetoothPermission(),
            cameraPermissionGranted =
                hasCameraPermission()
        )
    }

    fun onCameraPermissionResult(granted: Boolean) {
        runOnMain {
            if (destroyed) {
                return@runOnMain
            }

            _state.value = _state.value.copy(
                cameraPermissionGranted =
                    granted && hasCameraPermission(),

                lastError = if (granted) {
                    null
                } else {
                    "카메라 권한이 필요합니다."
                }
            )

            syncCamera()
        }
    }

    fun onBluetoothPermissionResult(granted: Boolean) {
        runOnMain {
            if (destroyed) {
                return@runOnMain
            }

            _state.value = _state.value.copy(
                bluetoothPermissionGranted =
                    granted && hasBluetoothPermission(),

                lastError = if (granted) {
                    null
                } else {
                    "블루투스 권한이 필요합니다."
                }
            )

            if (active) {
                registerBluetoothReceiver()
                checkBluetooth()
            }
        }
    }

    // ---------------------------------------------------------
    // Bonded devices
    // ---------------------------------------------------------

    fun bondedDevices(): List<CctvDevice> {

        if (!hasBluetoothPermission()) {
            return emptyList()
        }

        val adapter =
            bluetoothAdapter ?: return emptyList()

        return try {

            if (!adapter.isEnabled) {
                return emptyList()
            }

            adapter.bondedDevices
                .orEmpty()
                .map { device ->
                    CctvDevice(
                        name = device.name
                            ?.takeIf { it.isNotBlank() }
                            ?: device.address,

                        address = device.address
                    )
                }
                .sortedBy { it.name.lowercase() }

        } catch (e: Exception) {
            Log.w(TAG, "Bonded device lookup failed", e)
            emptyList()
        }
    }

    fun refreshBondedDevices(): List<CctvDevice> {
        runOnMain {
            if (!destroyed) {
                refreshPermissions()

                if (active) {
                    checkBluetooth()
                }
            }
        }

        return bondedDevices()
    }

    fun selectDevice(device: CctvDevice?) {
        runOnMain {

            if (destroyed) {
                return@runOnMain
            }

            if (
                device != null &&
                !BluetoothAdapter.checkBluetoothAddress(
                    device.address
                )
            ) {
                _state.value = _state.value.copy(
                    lastError = "잘못된 블루투스 기기 주소"
                )

                return@runOnMain
            }

            settings.edit()
                .putString(
                    KEY_DEVICE_NAME,
                    device?.name.orEmpty()
                )
                .putString(
                    KEY_DEVICE_ADDRESS,
                    device?.address.orEmpty()
                )
                .apply()

            resetProximityTracking()
            disconnectedSince = null
            lastKnownConnected = null
            aclConnected = null
            previouslySeenInGatt = false
            autoSuppressed = phoneAtHome == true

            val current = _state.value

            _state.value = current.copy(
                targetDeviceName =
                    device?.name.orEmpty(),

                targetDeviceAddress =
                    device?.address.orEmpty(),

                targetConnected = false,
                targetNearby = false,
                targetDetectedByScan = false,
                disconnectedSeconds = 0L,

                monitoring = if (current.armedByAuto) {
                    false
                } else {
                    current.monitoring
                },

                armedByAuto = false,
                lastError = null
            )

            if (active) {
                checkBluetooth()
            } else {
                syncCamera()
            }
        }
    }

    // ---------------------------------------------------------
    // Monitoring controls
    // ---------------------------------------------------------

    fun setAutoEnabled(enabled: Boolean) {
        runOnMain {

            if (destroyed) {
                return@runOnMain
            }

            settings.edit()
                .putBoolean(KEY_AUTO, enabled)
                .apply()

            disconnectedSince = null
            autoSuppressed = phoneAtHome == true

            val current = _state.value

            _state.value = current.copy(
                autoEnabled = enabled,

                monitoring = if (
                    !enabled && current.armedByAuto
                ) {
                    false
                } else {
                    current.monitoring
                },

                armedByAuto = if (enabled) {
                    current.armedByAuto
                } else {
                    false
                },

                disconnectedSeconds = 0L,
                lastError = null
            )

            if (active) {
                checkBluetooth()
            } else {
                syncCamera()
            }
        }
    }

    fun setPhoneAtHome(value: Boolean?) {
        runOnMain {

            if (destroyed || phoneAtHome == value) {
                return@runOnMain
            }

            phoneAtHome = value

            val current = _state.value

            autoSuppressed = value == true

            _state.value = current.copy(
                phoneAtHome = value,

                monitoring = if (
                    value == true && current.armedByAuto
                ) {
                    false
                } else {
                    current.monitoring
                },

                armedByAuto = if (value == true) {
                    false
                } else {
                    current.armedByAuto
                }
            )

            if (value == true) {
                syncCamera()
            } else if (active) {
                checkBluetooth()
            }
        }
    }

    fun setMonitoring(enabled: Boolean) {
        runOnMain {

            if (destroyed) {
                return@runOnMain
            }

            refreshPermissions()

            if (enabled && !hasCameraPermission()) {
                _state.value = _state.value.copy(
                    lastError = "카메라 권한이 필요합니다."
                )

                return@runOnMain
            }

            /*
             * 자동 감시 중 수동 시작은 수동 감시로 전환한다.
             * 수동 중지는 같은 부재중 세션의 자동 재시작을 막는다.
             */
            autoSuppressed = !enabled || phoneAtHome == true
            disconnectedSince = null

            _state.value = _state.value.copy(
                monitoring = enabled,
                armedByAuto = false,
                disconnectedSeconds = 0L,
                lastError = null
            )

            syncCamera()
        }
    }

    // ---------------------------------------------------------
    // Bluetooth connection monitoring
    // ---------------------------------------------------------

    private fun registerBluetoothReceiver() {

        if (
            receiverRegistered ||
            bluetoothAdapter == null ||
            !hasBluetoothPermission()
        ) {
            return
        }

        val filter = IntentFilter().apply {
            addAction(
                BluetoothAdapter.ACTION_STATE_CHANGED
            )
            addAction(
                BluetoothDevice.ACTION_ACL_CONNECTED
            )
            addAction(
                BluetoothDevice.ACTION_ACL_DISCONNECTED
            )
            addAction(
                BluetoothDevice.ACTION_FOUND
            )
            addAction(
                BluetoothAdapter.ACTION_DISCOVERY_FINISHED
            )
            addAction(
                BluetoothDevice.ACTION_UUID
            )
        }

        try {

            if (
                Build.VERSION.SDK_INT >=
                Build.VERSION_CODES.TIRAMISU
            ) {
                appContext.registerReceiver(
                    bluetoothReceiver,
                    filter,
                    Context.RECEIVER_EXPORTED
                )
            } else {
                @Suppress("DEPRECATION")
                appContext.registerReceiver(
                    bluetoothReceiver,
                    filter
                )
            }

            receiverRegistered = true

        } catch (e: Exception) {
            Log.w(TAG, "Receiver registration failed", e)
        }
    }

    private fun unregisterBluetoothReceiver() {

        if (!receiverRegistered) {
            return
        }

        try {
            appContext.unregisterReceiver(
                bluetoothReceiver
            )
        } catch (e: Exception) {
            Log.w(TAG, "Receiver removal failed", e)
        } finally {
            receiverRegistered = false
        }
    }

    private fun resolveConnected(
        device: BluetoothDevice
    ): Boolean? {

        // 1. BluetoothDevice.isConnected() reflection
        val reflected = try {
            BluetoothDevice::class.java
                .getMethod("isConnected")
                .invoke(device) as? Boolean
        } catch (_: Exception) {
            null
        }

        if (reflected != null) {
            lastKnownConnected = reflected
            aclConnected = reflected
            return reflected
        }

        // 2. BluetoothManager profile lookup
        var profileQuerySucceeded = false

        val profiles = intArrayOf(
            BluetoothProfile.GATT,
            BluetoothProfile.GATT_SERVER
        )

        for (profile in profiles) {

            try {
                val connectedDevices = bluetoothManager
                    ?.getConnectedDevices(profile)
                    ?: continue

                profileQuerySucceeded = true

                if (
                    connectedDevices.any {
                        it.address.equals(
                            device.address,
                            ignoreCase = true
                        )
                    }
                ) {
                    previouslySeenInGatt = true
                    lastKnownConnected = true
                    return true
                }

            } catch (_: Exception) {
                // Unsupported profile or permission failure.
            }
        }

        /*
         * ACL 브로드캐스트는 Classic Bluetooth의
         * 연결/해제 보조 정보로 사용한다.
         */
        aclConnected?.let {
            lastKnownConnected = it
            return it
        }

        /*
         * 이전에 GATT 연결이 실제 확인된 기기만 GATT
         * 목록에서 사라졌을 때 연결 해제로 판단한다.
         */
        if (profileQuerySucceeded && previouslySeenInGatt) {
            previouslySeenInGatt = false
            lastKnownConnected = false
            return false
        }

        // 3. 조회 실패 시 마지막 성공 상태 유지
        return lastKnownConnected
    }

    /**
     * 근접 감지용 블루투스 검색을 종료한다.
     *
     * 일반적인 생명주기 종료에서는 저장소가 시작한
     * 검색만 종료하도록 한다.
     */
    private fun cancelProximityDiscovery(
        ownedOnly: Boolean = true
    ) {

        if (ownedOnly && !discoveryInFlight) {
            return
        }

        try {

            val adapter = bluetoothAdapter

            if (
                adapter != null &&
                (adapter.isDiscovering || discoveryInFlight)
            ) {
                adapter.cancelDiscovery()
            }

        } catch (e: SecurityException) {
            Log.w(
                TAG,
                "Bluetooth discovery cancellation failed",
                e
            )
        } finally {
            discoveryInFlight = false
        }
    }

    /**
     * 기존 기기의 감지 기록이 새로운 기기 또는
     * 다음 감시 세션에 전달되지 않도록 초기화한다.
     */
    private fun resetProximityTracking() {
        cancelProximityDiscovery()
        lastSeenAt = 0L
        lastDiscoveryAt = 0L
        lastSdpRequestAt = 0L
        discoveryInFlight = false
    }

    private fun checkBluetooth() {

        if (!active || destroyed) {
            return
        }

        refreshPermissions()

        val current = _state.value

        val adapter = bluetoothAdapter

        val adapterEnabled = try {
            adapter?.isEnabled == true
        } catch (_: SecurityException) {
            false
        }

        if (
            adapter == null ||
            !current.bluetoothPermissionGranted ||
            !adapterEnabled ||
            current.targetDeviceAddress.isBlank()
        ) {

            disconnectedSince = null
            resetProximityTracking()

            if (
                !adapterEnabled ||
                !current.bluetoothPermissionGranted
            ) {
                lastKnownConnected = null
                aclConnected = null
                previouslySeenInGatt = false
            }

            _state.value = current.copy(
                targetConnected = false,
                targetNearby = false,
                targetDetectedByScan = false,
                disconnectedSeconds = 0L,

                monitoring = if (current.armedByAuto) {
                    false
                } else {
                    current.monitoring
                },

                armedByAuto = false
            )

            syncCamera()
            return
        }

        val device = try {
            adapter.bondedDevices.firstOrNull {
                it.address.equals(
                    current.targetDeviceAddress,
                    ignoreCase = true
                )
            }
        } catch (_: Exception) {
            null
        }

        if (device == null) {

            disconnectedSince = null
            resetProximityTracking()
            lastKnownConnected = null
            aclConnected = null
            previouslySeenInGatt = false

            _state.value = current.copy(
                targetConnected = false,
                targetNearby = false,
                targetDetectedByScan = false,
                disconnectedSeconds = 0L,

                monitoring = if (current.armedByAuto) {
                    false
                } else {
                    current.monitoring
                },

                armedByAuto = false,
                lastError =
                    "기준 기기 연결 또는 페어링 확인 필요"
            )

            syncCamera()
            return
        }

        val now = SystemClock.elapsedRealtime()

        // -----------------------------------------------------
        // Periodic active proximity discovery
        // -----------------------------------------------------

        try {

            if (
                receiverRegistered &&
                !adapter.isDiscovering &&
                !discoveryInFlight &&
                (
                    lastDiscoveryAt == 0L ||
                        now - lastDiscoveryAt >=
                        PROXIMITY_SCAN_INTERVAL_MS
                )
            ) {

                lastDiscoveryAt = now
                discoveryInFlight = adapter.startDiscovery()

                if (!discoveryInFlight) {
                    Log.w(
                        TAG,
                        "Bluetooth discovery start failed"
                    )
                }
            }

        } catch (e: SecurityException) {
            discoveryInFlight = false
            lastDiscoveryAt = now
            Log.w(
                TAG,
                "Bluetooth discovery permission denied",
                e
            )
        }

        // -----------------------------------------------------
        // Connection and recent proximity
        // -----------------------------------------------------

        val connected = resolveConnected(device)
        val connectedNow = connected == true

        if (connectedNow) {
            lastSeenAt = now
        }

        // -----------------------------------------------------
        // SDP proximity fallback
        // -----------------------------------------------------

        /*
         * 일반 블루투스 검색으로 기준 기기가 발견되지 않으면
         * SDP 서비스 UUID 조회를 통해 근접 여부를 확인한다.
         *
         * 최근 감지 기록이 없거나 유지 시간이 만료된 경우에만
         * 20초 간격으로 SDP 조회를 요청한다.
         */
        if (
            (
                lastSeenAt == 0L ||
                    now - lastSeenAt > PRESENCE_HOLD_MS
                ) &&
            now - lastSdpRequestAt >= PROXIMITY_SDP_INTERVAL_MS
        ) {

            try {

                lastSdpRequestAt = now

                val requested = device.fetchUuidsWithSdp()

                if (requested) {
                    Log.d(TAG, "SDP fetch requested")
                } else {
                    Log.w(TAG, "SDP fetch start failed")
                }

            } catch (e: SecurityException) {
                Log.w(TAG, "SDP fetch denied", e)
            }
        }

        /*
         * 연결 상태를 확인할 수 없더라도 검색으로
         * 기준 기기를 발견했다면 근접 상태로 판단한다.
         */
        val present = connectedNow || (
            lastSeenAt > 0L &&
                now - lastSeenAt <= PRESENCE_HOLD_MS
            )

        val connectionErrorCleared =
            if (
                current.lastError ==
                "기준 기기의 연결 상태 확인 불가" ||
                current.lastError ==
                "기준 기기 연결 또는 페어링 확인 필요"
            ) {
                null
            } else {
                current.lastError
            }

        // -----------------------------------------------------
        // Present
        // -----------------------------------------------------

        if (present) {

            disconnectedSince = null
            autoSuppressed = phoneAtHome == true

            _state.value = current.copy(
                targetConnected = connectedNow,
                targetNearby = true,
                targetDetectedByScan = !connectedNow,
                disconnectedSeconds = 0L,

                monitoring = if (current.armedByAuto) {
                    false
                } else {
                    current.monitoring
                },

                armedByAuto = false,
                lastError = connectionErrorCleared
            )

            syncCamera()
            return
        }

        // -----------------------------------------------------
        // Absent
        // -----------------------------------------------------

        /*
         * 마지막 감지 시점부터 부재 시간을 계산한다.
         *
         * 근접 유지 시간 60초가 끝난 뒤 다시 60초를
         * 기다리는 중복 지연이 발생하지 않도록 한다.
         */
        val since = disconnectedSince ?: (
            if (lastSeenAt > 0L) {
                lastSeenAt
            } else {
                now
            }
            ).also {
            disconnectedSince = it
        }

        val elapsed = (now - since).coerceAtLeast(0L)

        val shouldArm =
            current.autoEnabled &&
                phoneAtHome != true &&
                !autoSuppressed &&
                !current.monitoring &&
                current.cameraPermissionGranted &&
                elapsed >= DISCONNECT_DELAY_MS

        _state.value = current.copy(
            targetConnected = false,
            targetNearby = false,
            targetDetectedByScan = false,
            disconnectedSeconds = elapsed / 1_000L,

            monitoring = if (shouldArm) {
                true
            } else {
                current.monitoring
            },

            armedByAuto = if (shouldArm) {
                true
            } else {
                current.armedByAuto
            },

            lastError = connectionErrorCleared
        )

        syncCamera()
    }

    // ---------------------------------------------------------
    // Camera ownership
    // ---------------------------------------------------------

    private fun syncCamera() {

        val shouldRun =
            active &&
                !destroyed &&
                _state.value.monitoring &&
                hasCameraPermission()

        if (shouldRun) {
            startCamera()
        } else {
            stopCamera()
        }
    }

    private fun startCamera() {

        if (
            cameraStarting ||
            _state.value.cameraRunning ||
            destroyed ||
            !active
        ) {
            return
        }

        if (!hasCameraPermission()) {
            return
        }

        cameraStarting = true

        generation += 1L
        val sessionGeneration = generation

        try {


            val providerFuture =
                ProcessCameraProvider.getInstance(
                    appContext
                )

            providerFuture.addListener(
                {
                    if (
                        destroyed ||
                        !active ||
                        sessionGeneration != generation ||
                        !_state.value.monitoring
                    ) {
                        return@addListener
                    }

                    try {
                        bindCamera(
                            providerFuture.get(),
                            sessionGeneration
                        )
                    } catch (e: Exception) {
                        handleCameraFailure(
                            sessionGeneration,
                            e
                        )
                    }
                },
                mainExecutor
            )

        } catch (e: Exception) {
            handleCameraFailure(sessionGeneration, e)
        }
    }

    @Suppress("DEPRECATION")
    private fun bindCamera(
        provider: ProcessCameraProvider,
        sessionGeneration: Long
    ) {

        if (sessionGeneration != generation) {
            return
        }

        val selector = when {

            provider.hasCamera(
                CameraSelector.DEFAULT_BACK_CAMERA
            ) -> CameraSelector.DEFAULT_BACK_CAMERA

            provider.hasCamera(
                CameraSelector.DEFAULT_FRONT_CAMERA
            ) -> CameraSelector.DEFAULT_FRONT_CAMERA

            else -> throw IllegalStateException(
                "사용 가능한 카메라가 없습니다."
            )
        }

        cameraProvider = provider

        val owner = CctvLifecycleOwner()
        cameraLifecycleOwner = owner

        val session = AnalysisSession(
            generation = sessionGeneration
        )

        val analysis = ImageAnalysis.Builder()
            .setTargetResolution(Size(640, 480))
            .setBackpressureStrategy(
                ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST
            )
            .setOutputImageFormat(
                ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888
            )
            .build()

        imageAnalysis = analysis

        val capture = ImageCapture.Builder()
            .setTargetResolution(Size(640, 480))
            .setCaptureMode(
                ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY
            )
            .setFlashMode(ImageCapture.FLASH_MODE_OFF)
            .setJpegQuality(75)
            .build()

        imageCapture = capture

        analysis.setAnalyzer(analysisExecutor) { image ->
            analyzeFrame(image, session)
        }

        owner.start()

        provider.bindToLifecycle(
            owner,
            selector,
            analysis,
            capture
        )

        cameraStarting = false
        captureInFlight = false
        lastCaptureAt =
            SystemClock.elapsedRealtime() -
                CAPTURE_COOLDOWN_MS

        _state.value = _state.value.copy(
            cameraRunning = true,
            cameraPermissionGranted = true,
            lastError = null
        )

        Log.i(TAG, "CCTV camera started")
    }

    private fun stopCamera() {

        generation += 1L

        cameraStarting = false
        captureInFlight = false

        try {
            imageAnalysis?.clearAnalyzer()
        } catch (e: Exception) {
            Log.w(TAG, "Analyzer cleanup failed", e)
        }

        try {

            val analysis = imageAnalysis
            val capture = imageCapture
            val provider = cameraProvider

            if (analysis != null) {
                provider?.unbind(analysis)
            }

            if (capture != null) {
                provider?.unbind(capture)
            }

        } catch (e: Exception) {
            Log.w(TAG, "Camera unbind failed", e)
        } finally {
            imageAnalysis = null
            imageCapture = null
            cameraProvider = null
        }

        try {
            cameraLifecycleOwner?.destroy()
        } catch (e: Exception) {
            Log.w(TAG, "Lifecycle cleanup failed", e)
        } finally {
            cameraLifecycleOwner = null
        }

        _state.value = _state.value.copy(
            cameraRunning = false
        )

    }

    private fun handleCameraFailure(
        sessionGeneration: Long,
        error: Exception
    ) {

        if (
            destroyed ||
            sessionGeneration != generation
        ) {
            return
        }

        Log.e(TAG, "CCTV camera failed", error)

        stopCamera()

        _state.value = _state.value.copy(
            lastError = error.message
                ?: "CCTV 카메라 실행 실패"
        )
    }

    // ---------------------------------------------------------
    // Motion analysis
    // ---------------------------------------------------------

    private fun analyzeFrame(
        image: ImageProxy,
        session: AnalysisSession
    ) {

        try {

            val now = SystemClock.elapsedRealtime()

            if (
                now - session.lastAnalysisAt <
                ANALYSIS_INTERVAL_MS
            ) {
                return
            }

            session.lastAnalysisAt = now

            val sampledFrame = sampleLuminance(image)

            val previousFrame = session.previousFrame
            session.previousFrame = sampledFrame

            if (session.warmupUntil == 0L) {
                session.warmupUntil = now + WARMUP_MS
            }

            if (
                now < session.warmupUntil ||
                previousFrame == null
            ) {
                session.hits = 0
                return
            }

            var totalDifference = 0L
            var changedPixels = 0

            for (index in sampledFrame.indices) {
                val difference = abs(
                    sampledFrame[index] -
                        previousFrame[index]
                )

                totalDifference += difference

                if (difference >= PIXEL_DELTA_THRESHOLD) {
                    changedPixels++
                }
            }

            val score = (
                totalDifference.toFloat() /
                    (sampledFrame.size * 255f)
                ).coerceIn(0f, 1f)

            val motionPixelRatio =
                changedPixels.toFloat() / sampledFrame.size

            if (motionPixelRatio >= MOTION_PIXEL_RATIO) {
                session.hits++
            } else {
                session.hits = 0
            }

            if (session.hits >= CONSECUTIVE_MOTION_HITS) {
                session.hits = 0

                mainExecutor.execute {

                    if (
                        session.generation == generation &&
                        active &&
                        !destroyed &&
                        _state.value.cameraRunning
                    ) {
                        onMotionDetected(score)
                    }
                }
            }

        } catch (e: Exception) {
            session.hits = 0
            Log.w(TAG, "Motion analysis failed", e)
        } finally {
            image.close()
        }
    }

    private fun sampleLuminance(
        image: ImageProxy
    ): IntArray {

        val plane = image.planes[0]
        val buffer = plane.buffer.duplicate()

        val basePosition = buffer.position()
        val crop = image.cropRect

        val result = IntArray(
            SAMPLE_WIDTH * SAMPLE_HEIGHT
        )

        var outputIndex = 0

        for (row in 0 until SAMPLE_HEIGHT) {

            val y = crop.top + (
                (row + 0.5f) * crop.height() /
                    SAMPLE_HEIGHT
                ).toInt()

            for (
                column in 0 until SAMPLE_WIDTH
            ) {

                val x = crop.left + (
                    (column + 0.5f) * crop.width() /
                        SAMPLE_WIDTH
                    ).toInt()

                val inputIndex = basePosition +
                    y * plane.rowStride +
                    x * plane.pixelStride

                require(
                    inputIndex in
                        0 until buffer.limit()
                )

                result[outputIndex++] =
                    buffer.get(inputIndex).toInt() and
                        0xFF
            }
        }

        return result
    }

    // ---------------------------------------------------------
    // Snapshot capture
    // ---------------------------------------------------------

    private fun onMotionDetected(score: Float) {

        val capture =
            imageCapture ?: return

        val now = SystemClock.elapsedRealtime()

        if (
            captureInFlight ||
            now - lastCaptureAt < CAPTURE_COOLDOWN_MS
        ) {
            return
        }

        lastCaptureAt = now
        captureInFlight = true

        val sessionGeneration = generation

        val event = CctvEvent(
            id = UUID.randomUUID().toString(),
            timestamp = System.currentTimeMillis(),
            score = score.coerceIn(0f, 1f),
            note = "움직임 감지",
            uploaded = false
        )

        appendEvent(event)

        val file = try {
            File.createTempFile(
                "cctv_",
                ".jpg",
                appContext.cacheDir
            )
        } catch (e: Exception) {

            captureInFlight = false

            finishEvent(
                id = event.id,
                uploaded = false,
                error = "임시 사진 파일 생성 실패"
            )

            return
        }

        try {

            val options =
                ImageCapture.OutputFileOptions
                    .Builder(file)
                    .build()

            capture.takePicture(
                options,
                mainExecutor,
                object :
                    ImageCapture.OnImageSavedCallback {

                    override fun onImageSaved(
                        outputFileResults:
                        ImageCapture.OutputFileResults
                    ) {

                        if (
                            sessionGeneration ==
                            generation
                        ) {
                            captureInFlight = false
                        }

                        if (destroyed) {
                            file.delete()
                            return
                        }

                        uploadEvent(event, file)
                    }

                    override fun onError(
                        exception:
                        ImageCaptureException
                    ) {

                        if (
                            sessionGeneration ==
                            generation
                        ) {
                            captureInFlight = false
                        }

                        file.delete()

                        if (!destroyed) {
                            finishEvent(
                                id = event.id,
                                uploaded = false,
                                error =
                                    exception.message
                                        ?: "JPEG 촬영 실패"
                            )
                        }
                    }
                }
            )

        } catch (e: Exception) {

            captureInFlight = false
            file.delete()

            finishEvent(
                id = event.id,
                uploaded = false,
                error = e.message ?: "JPEG 촬영 실패"
            )
        }
    }

    // ---------------------------------------------------------
    // Event persistence
    // ---------------------------------------------------------

    private fun appendEvent(event: CctvEvent) {

        val current = _state.value

        val updatedEvents =
            (listOf(event) + current.events)
                .take(MAX_EVENTS)

        _state.value = current.copy(
            events = updatedEvents,
            lastEvent = updatedEvents.firstOrNull(),
            detectionCount =
                current.detectionCount + 1L,
            pendingUploads =
                current.pendingUploads + 1
        )

        persistEvents()
    }

    private fun finishEvent(
        id: String,
        uploaded: Boolean,
        error: String?
    ) {

        val current = _state.value

        val updatedEvents = current.events.map { event ->
            if (event.id == id) {
                event.copy(
                    uploaded = uploaded,
                    uploadError = error?.take(300)
                )
            } else {
                event
            }
        }

        _state.value = current.copy(
            events = updatedEvents,
            lastEvent = updatedEvents.firstOrNull(),

            pendingUploads =
                (current.pendingUploads - 1)
                    .coerceAtLeast(0),

            lastUploadAt = if (uploaded) {
                System.currentTimeMillis()
            } else {
                current.lastUploadAt
            }
        )

        persistEvents()
    }

    private fun loadEvents(): List<CctvEvent> {

        return try {

            val raw = settings.getString(
                KEY_EVENTS,
                "[]"
            ) ?: "[]"

            val array = JSONArray(raw)

            val result = ArrayList<CctvEvent>()

            for (
                index in 0 until minOf(
                    array.length(),
                    MAX_EVENTS
                )
            ) {

                val item = array.getJSONObject(index)

                val uploaded =
                    item.optBoolean("uploaded", false)

                val storedError =
                    if (item.isNull("uploadError")) {
                        null
                    } else {
                        item.optString("uploadError")
                            .takeIf { it.isNotBlank() }
                    }

                result.add(
                    CctvEvent(
                        id = item.getString("id"),

                        timestamp = item.getLong(
                            "timestamp"
                        ),

                        score = item.getDouble("score")
                            .toFloat()
                            .coerceIn(0f, 1f),

                        note = item.optString(
                            "note",
                            "움직임 감지"
                        ),

                        uploaded = uploaded,

                        uploadError = if (uploaded) {
                            null
                        } else {
                            storedError
                                ?: "이전 업로드 중단"
                        }
                    )
                )
            }

            result

        } catch (e: Exception) {
            Log.w(TAG, "CCTV event load failed", e)
            emptyList()
        }
    }

    private fun persistEvents() {

        try {

            val current = _state.value

            val array = JSONArray()

            current.events.take(MAX_EVENTS)
                .forEach {
                    array.put(
                        JSONObject()
                            .put("id", it.id)
                            .put(
                                "timestamp",
                                it.timestamp
                            )
                            .put(
                                "score",
                                it.score.toDouble()
                            )
                            .put("note", it.note)
                            .put(
                                "uploaded",
                                it.uploaded
                            )
                            .put(
                                "uploadError",
                                it.uploadError
                                    ?: JSONObject.NULL
                            )
                    )
                }

            settings.edit()
                .putString(KEY_EVENTS, array.toString())
                .putLong(KEY_COUNT, current.detectionCount)
                .putLong(
                    KEY_LAST_UPLOAD,
                    current.lastUploadAt
                )
                .apply()

        } catch (e: Exception) {
            Log.w(TAG, "CCTV event persistence failed", e)
        }
    }

    // ---------------------------------------------------------
    // Upload
    // ---------------------------------------------------------

    private fun uploadEvent(
        event: CctvEvent,
        file: File
    ) {

        scope.launch {

            try {

                withContext(Dispatchers.IO) {

                    val jpeg = prepareJpeg(file)

                    postEvent(event, jpeg)
                }

                if (!destroyed) {
                    finishEvent(
                        id = event.id,
                        uploaded = true,
                        error = null
                    )
                }

            } catch (e: CancellationException) {
                throw e

            } catch (e: Exception) {

                Log.w(TAG, "CCTV upload failed", e)

                if (!destroyed) {
                    finishEvent(
                        id = event.id,
                        uploaded = false,
                        error = e.message
                            ?: "서버 업로드 실패"
                    )
                }

            } finally {
                file.delete()
            }
        }
    }

    private fun prepareJpeg(file: File): ByteArray {

        if (!file.exists() || file.length() == 0L) {
            throw IOException(
                "촬영된 JPEG 파일이 없습니다."
            )
        }

        if (file.length() <= MAX_JPEG_BYTES) {
            return file.readBytes().also {
                validateJpeg(it)
            }
        }

        val bounds =
            BitmapFactory.Options().apply {
                inJustDecodeBounds = true
            }

        BitmapFactory.decodeFile(
            file.absolutePath,
            bounds
        )

        if (
            bounds.outWidth <= 0 ||
            bounds.outHeight <= 0
        ) {
            throw IOException(
                "JPEG 이미지 해석 실패"
            )
        }

        var sampleSize = 1

        while (
            maxOf(
                bounds.outWidth,
                bounds.outHeight
            ) / sampleSize > 1280
        ) {
            sampleSize *= 2
        }

        val options = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.RGB_565
        }

        var bitmap = BitmapFactory.decodeFile(
            file.absolutePath,
            options
        ) ?: throw IOException(
            "JPEG 이미지 디코딩 실패"
        )

        try {

            while (true) {

                for (
                    quality in 85 downTo 35 step 10
                ) {

                    val bytes =
                        ByteArrayOutputStream()
                            .use { output ->

                                val compressed =
                                    bitmap.compress(
                                        Bitmap.CompressFormat.JPEG,
                                        quality,
                                        output
                                    )

                                if (!compressed) {
                                    throw IOException(
                                        "JPEG 압축 실패"
                                    )
                                }

                                output.toByteArray()
                            }

                    if (bytes.size <= MAX_JPEG_BYTES) {
                        validateJpeg(bytes)
                        return bytes
                    }
                }

                val width = bitmap.width
                val height = bitmap.height

                if (width <= 160 || height <= 120) {
                    break
                }

                val resized =
                    Bitmap.createScaledBitmap(
                        bitmap,
                        (width * 0.75f).toInt()
                            .coerceAtLeast(1),
                        (height * 0.75f).toInt()
                            .coerceAtLeast(1),
                        true
                    )

                if (resized === bitmap) {
                    break
                }

                bitmap.recycle()
                bitmap = resized
            }

            throw IOException(
                "JPEG 업로드 크기 제한 초과"
            )

        } finally {
            bitmap.recycle()
        }
    }

    private fun validateJpeg(bytes: ByteArray) {

        if (
            bytes.size < 4 ||
            (bytes[0].toInt() and 0xFF) != 0xFF ||
            (bytes[1].toInt() and 0xFF) != 0xD8
        ) {
            throw IOException(
                "유효한 JPEG 파일이 아닙니다."
            )
        }
    }

    private fun resolveUploadUrl(): URL {

        val base = ServerResolver.currentBase(
            prefs
        )

        val endpoint = ServerResolver.apiUrl(
            base,
            "/api/cctv/event"
        )

        val uploadUrl = URL(endpoint)

        require(
            ServerResolver.isAllowedUrl(uploadUrl)
        ) {
            "HTTPS 또는 허용된 LAN 서버 주소가 필요합니다."
        }

        return uploadUrl
    }

    private fun postEvent(
        event: CctvEvent,
        jpeg: ByteArray
    ) {

        val body = JSONObject()
            .put("timestamp", event.timestamp)
            .put("score", event.score.toDouble())
            .put("note", event.note)
            .put(
                "imageBase64",
                Base64.encodeToString(
                    jpeg,
                    Base64.NO_WRAP
                )
            )
            .toString()
            .toByteArray(Charsets.UTF_8)

        require(body.size <= MAX_BODY_BYTES) {
            "서버 요청 크기 1MB 제한 초과"
        }

        val token = prefs.apiToken.trim()

        require(token.isNotBlank()) {
            "API 토큰이 필요합니다."
        }

        val connection = resolveUploadUrl()
            .openConnection() as HttpURLConnection

        try {

            connection.requestMethod = "POST"
            connection.connectTimeout =
                UPLOAD_TIMEOUT_MS
            connection.readTimeout = UPLOAD_TIMEOUT_MS
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.doOutput = true

            connection.setRequestProperty(
                "Authorization",
                "Bearer $token"
            )

            connection.setRequestProperty(
                "Content-Type",
                "application/json; charset=utf-8"
            )

            connection.setRequestProperty(
                "Accept",
                "application/json"
            )

            connection.setRequestProperty(
                "User-Agent",
                "PickleDesk/1.0"
            )

            connection.setFixedLengthStreamingMode(
                body.size
            )

            connection.outputStream.use {
                it.write(body)
                it.flush()
            }

            val responseCode =
                connection.responseCode

            if (responseCode !in 200..299) {
                throw IOException(
                    "서버 업로드 실패: HTTP $responseCode"
                )
            }

            val response = connection.inputStream
                .bufferedReader(Charsets.UTF_8)
                .use { reader ->

                    val result = StringBuilder()
                    val buffer = CharArray(1024)

                    while (true) {

                        val count = reader.read(buffer)

                        if (count == -1) {
                            break
                        }

                        result.append(buffer, 0, count)

                        if (result.length > 65_536) {
                            throw IOException(
                                "서버 응답 크기 제한 초과"
                            )
                        }
                    }

                    result.toString()
                }

            if (
                !JSONObject(response)
                    .optBoolean("ok", false)
            ) {
                throw IOException(
                    "서버에서 저장을 확인하지 못했습니다."
                )
            }

        } finally {
            connection.disconnect()
        }
    }

    // ---------------------------------------------------------
    // Main thread helper
    // ---------------------------------------------------------

    private fun runOnMain(action: () -> Unit) {

        if (
            Looper.myLooper() ==
            Looper.getMainLooper()
        ) {
            action()
        } else {
            handler.post { action() }
        }
    }
}
