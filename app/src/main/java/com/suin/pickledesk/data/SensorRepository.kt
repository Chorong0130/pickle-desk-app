package com.suin.pickledesk.data

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.TriggerEvent
import android.hardware.TriggerEventListener
import android.nfc.NdefRecord
import android.nfc.NfcAdapter
import android.nfc.Tag
import android.nfc.tech.Ndef
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.suin.pickledesk.R
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale
import kotlin.math.abs
import kotlin.math.sqrt

// ---------------------------------------------------------
// Sensor models
// ---------------------------------------------------------

/**
 * Current sensor listener and measurement state.
 */
enum class SensorReadState {
    STOPPED,
    WAITING,
    LIVE,
    PERMISSION_REQUIRED,
    UNAVAILABLE
}

/**
 * Current NFC reader state.
 */
enum class NfcReaderState {
    UNSUPPORTED,
    DISABLED,
    INACTIVE,
    READY,
    ERROR
}

/**
 * A single sensor and its most recent measurement.
 */
data class DeviceSensorItem(
    val key: String,
    val name: String,
    val vendor: String,
    val type: Int,
    val stringType: String,
    val maximumRange: Float,
    val resolution: Float,
    val power: Float,
    val readState: SensorReadState,
    val valueText: String?,
    val enabled: Boolean,
    val usageDescription: String
)

/**
 * Android hardware feature availability.
 *
 * Null means that the feature could not be checked.
 */
data class DeviceHardwareItem(
    val labelRes: Int,
    val supported: Boolean?
)

/**
 * Information collected from an NFC tag.
 */
data class NfcTagSnapshot(
    val id: String,
    val technologies: List<String>,
    val records: List<String>,
    val scannedAt: Long
)

/**
 * Immutable snapshot consumed by the dashboard UI.
 */
data class DeviceSensorSnapshot(
    val inventoryAvailable: Boolean = true,
    val sensors: List<DeviceSensorItem> = emptyList(),
    val missingSensorLabels: List<Int> = emptyList(),
    val hardware: List<DeviceHardwareItem> = emptyList(),
    val missingPermissions: List<String> = emptyList(),
    val nfcState: NfcReaderState =
        NfcReaderState.INACTIVE,
    val lastNfcTag: NfcTagSnapshot? = null
)

// ---------------------------------------------------------
// Repository
// ---------------------------------------------------------

/**
 * Discovers and monitors sensors and hardware exposed
 * by the Android framework.
 *
 * Sensor events are collected independently of the UI.
 * Immutable snapshots are published every 500 milliseconds.
 *
 * This repository must be started and stopped from
 * the main thread using the Activity lifecycle.
 */
@Suppress("DEPRECATION")
class SensorRepository(
    context: Context,
    private val prefs: Prefs
) : SensorEventListener {

    companion object {
        private const val TAG = "SensorRepository"

        private const val UI_REFRESH_MS = 500L

        private const val SENSOR_INTERVAL_US =
            200_000

        private const val MOTION_INTERVAL_US =
            50_000

        private const val SHAKE_THRESHOLD =
            12.0

        private const val SHAKE_COOLDOWN_MS =
            800L

        private const val DARK_ENTER_LUX =
            10f

        private const val DARK_EXIT_LUX =
            30f

        private const val DARK_BRIGHTNESS =
            0.15f

        private const val NFC_RETRY_MS =
            5_000L

        private const val MAX_NDEF_RECORDS =
            20

        private const val MAX_NDEF_TEXT_LENGTH =
            1024
    }

    private val appContext =
        context.applicationContext

    private val mainHandler =
        Handler(Looper.getMainLooper())

    private val sensorManager: SensorManager? =
        try {
            appContext.getSystemService(
                Context.SENSOR_SERVICE
            ) as? SensorManager

        } catch (e: Exception) {
            Log.w(
                TAG,
                "SensorManager unavailable",
                e
            )

            null
        }

    private val nfcAdapter: NfcAdapter? =
        try {
            NfcAdapter.getDefaultAdapter(
                appContext
            )

        } catch (e: Exception) {
            Log.w(
                TAG,
                "NFC adapter unavailable",
                e
            )

            null
        }

    /**
     * Associates a sensor instance with a persistent
     * preference key.
     */
    private data class SensorEntry(
        val key: String,
        val sensor: Sensor
    )

    private val inventory: List<Sensor>? =
        discoverSensors()

    private val entries: List<SensorEntry> =
        buildSensorEntries(
            inventory.orEmpty()
        )

    private val entriesBySensor =
        entries.associateBy {
            it.sensor
        }

    private val hardwareItems =
        discoverHardware()

    private val enabledStates =
        entries.associate { entry ->
            entry.key to readEnabledState(
                entry.key
            )
        }.toMutableMap()

    private val readStates =
        mutableMapOf<Sensor, SensorReadState>()

    private val latestValues =
        mutableMapOf<Sensor, FloatArray>()

    private val registeredSensors =
        mutableSetOf<Sensor>()

    private val armedTriggers =
        mutableSetOf<Sensor>()

    private val pendingTriggers =
        mutableSetOf<Sensor>()

    private val shakeCounts =
        mutableMapOf<String, Long>()

    private val lastShakeTimes =
        mutableMapOf<String, Long>()

    private var active = false

    private var currentActivity: Activity? =
        null

    // ---------------------------------------------------------
    // Brightness state
    // ---------------------------------------------------------

    private var originalBrightness: Float? =
        null

    private var brightnessOwner: String? =
        null

    // ---------------------------------------------------------
    // NFC state
    // ---------------------------------------------------------

    private var nfcReaderActive =
        false

    private var nfcGeneration =
        0L

    private var nextNfcRetryAt =
        0L

    private var nfcState =
        if (nfcAdapter == null) {
            if (
                hasFeature(
                    PackageManager.FEATURE_NFC
                ) == true
            ) {
                NfcReaderState.ERROR
            } else {
                NfcReaderState.UNSUPPORTED
            }
        } else {
            NfcReaderState.INACTIVE
        }

    private var lastNfcTag: NfcTagSnapshot? =
        null

    private val _state =
        MutableStateFlow(
            buildSnapshot()
        )

    val state: StateFlow<DeviceSensorSnapshot> =
        _state.asStateFlow()

    // ---------------------------------------------------------
    // Sensor discovery
    // ---------------------------------------------------------

    /**
     * Returns all sensors exposed by Android, including
     * vendor-defined sensor types.
     */
    private fun discoverSensors(): List<Sensor>? {
        return try {
            sensorManager
                ?.getSensorList(
                    Sensor.TYPE_ALL
                )
                ?.toList()

        } catch (e: Exception) {
            Log.w(
                TAG,
                "Cannot discover sensors",
                e
            )

            null
        }
    }

    /**
     * Builds persistent identifiers for available sensors.
     *
     * Uses sensor identity fields instead of Android's
     * temporary sensor handle.
     */
    private fun buildSensorEntries(
        sensors: List<Sensor>
    ): List<SensorEntry> {
        val duplicateCounts =
            mutableMapOf<String, Int>()

        return sensors.map { sensor ->

            val base = listOf(
                sensor.type.toString(),
                sensor.stringType.orEmpty(),
                sensor.name,
                sensor.vendor,
                sensor.version.toString()
            ).joinToString("|") { field ->
                "${field.length}:$field"
            }

            val index =
                duplicateCounts[base] ?: 0

            duplicateCounts[base] =
                index + 1

            SensorEntry(
                key = "$base#$index",
                sensor = sensor
            )
        }
    }

    /**
     * Safely checks an Android hardware feature.
     */
    private fun hasFeature(
        feature: String
    ): Boolean? {
        return try {
            appContext.packageManager
                .hasSystemFeature(feature)

        } catch (e: Exception) {
            Log.w(
                TAG,
                "Cannot check feature: $feature",
                e
            )

            null
        }
    }

    /**
     * Discovers Android framework hardware capabilities.
     *
     * This checks declared hardware support, not whether
     * a component is currently enabled or operational.
     */
    private fun discoverHardware():
        List<DeviceHardwareItem> {

        val features = listOf(
            R.string.hardware_nfc to
                PackageManager.FEATURE_NFC,

            R.string.hardware_camera_back to
                PackageManager.FEATURE_CAMERA,

            R.string.hardware_camera_front to
                PackageManager.FEATURE_CAMERA_FRONT,

            R.string.hardware_camera_flash to
                PackageManager.FEATURE_CAMERA_FLASH,

            R.string.hardware_microphone to
                PackageManager.FEATURE_MICROPHONE,

            R.string.hardware_bluetooth to
                PackageManager.FEATURE_BLUETOOTH,

            R.string.hardware_bluetooth_le to
                PackageManager.FEATURE_BLUETOOTH_LE,

            R.string.hardware_gps to
                PackageManager.FEATURE_LOCATION_GPS,

            R.string.hardware_network_location to
                PackageManager.FEATURE_LOCATION_NETWORK,

            R.string.hardware_fingerprint to
                PackageManager.FEATURE_FINGERPRINT,

            R.string.hardware_wifi to
                PackageManager.FEATURE_WIFI,

            R.string.hardware_usb_host to
                PackageManager.FEATURE_USB_HOST,

            R.string.hardware_usb_accessory to
                PackageManager.FEATURE_USB_ACCESSORY,

            R.string.hardware_touchscreen to
                PackageManager.FEATURE_TOUCHSCREEN,

            R.string.hardware_telephony to
                PackageManager.FEATURE_TELEPHONY,

            R.string.hardware_audio_output to
                PackageManager.FEATURE_AUDIO_OUTPUT,

            R.string.hardware_ethernet to
                PackageManager.FEATURE_ETHERNET
        )

        return features.map { feature ->
            DeviceHardwareItem(
                labelRes = feature.first,
                supported = hasFeature(
                    feature.second
                )
            )
        }
    }

    /**
     * Returns common sensor types that were not exposed
     * by SensorManager.
     */
    private fun missingSensorLabels(): List<Int> {
        if (inventory == null) {
            return emptyList()
        }

        val knownSensors = listOf(
            Sensor.TYPE_ACCELEROMETER to
                R.string.sensor_type_accelerometer,

            Sensor.TYPE_GYROSCOPE to
                R.string.sensor_type_gyroscope,

            Sensor.TYPE_MAGNETIC_FIELD to
                R.string.sensor_type_magnetic,

            Sensor.TYPE_LIGHT to
                R.string.sensor_type_light,

            Sensor.TYPE_PROXIMITY to
                R.string.sensor_type_proximity,

            Sensor.TYPE_AMBIENT_TEMPERATURE to
                R.string.sensor_type_temperature,

            Sensor.TYPE_RELATIVE_HUMIDITY to
                R.string.sensor_type_humidity,

            Sensor.TYPE_PRESSURE to
                R.string.sensor_type_pressure,

            Sensor.TYPE_HEART_RATE to
                R.string.sensor_type_heart_rate,

            Sensor.TYPE_STEP_COUNTER to
                R.string.sensor_type_step_counter,

            Sensor.TYPE_STEP_DETECTOR to
                R.string.sensor_type_step_detector,

            Sensor.TYPE_GRAVITY to
                R.string.sensor_type_gravity,

            Sensor.TYPE_LINEAR_ACCELERATION to
                R.string.sensor_type_linear_acceleration,

            Sensor.TYPE_ROTATION_VECTOR to
                R.string.sensor_type_rotation_vector,

            Sensor.TYPE_SIGNIFICANT_MOTION to
                R.string.sensor_type_significant_motion
        )

        val availableTypes =
            entries.map {
                it.sensor.type
            }.toSet()

        return knownSensors
            .filter { item ->
                item.first !in availableTypes
            }
            .map { item ->
                item.second
            }
    }

    // ---------------------------------------------------------
    // Permissions
    // ---------------------------------------------------------

    /**
     * Returns the runtime permission required for a sensor,
     * when applicable.
     */
    private fun requiredPermission(
        sensor: Sensor
    ): String? {
        return when (sensor.type) {

            Sensor.TYPE_HEART_RATE,
            Sensor.TYPE_HEART_BEAT ->
                Manifest.permission.BODY_SENSORS

            Sensor.TYPE_STEP_COUNTER,
            Sensor.TYPE_STEP_DETECTOR -> {
                if (
                    Build.VERSION.SDK_INT >=
                    Build.VERSION_CODES.Q
                ) {
                    Manifest.permission
                        .ACTIVITY_RECOGNITION
                } else {
                    null
                }
            }

            else -> null
        }
    }

    /**
     * Safely checks a runtime permission.
     */
    private fun hasPermission(
        permission: String
    ): Boolean {
        return try {
            appContext.checkSelfPermission(
                permission
            ) == PackageManager.PERMISSION_GRANTED

        } catch (e: Exception) {
            Log.w(
                TAG,
                "Cannot check sensor permission",
                e
            )

            false
        }
    }

    /**
     * Returns only missing permissions required by
     * sensors actually present on the device.
     */
    fun getMissingPermissions(): List<String> {
        return entries
            .mapNotNull {
                requiredPermission(
                    it.sensor
                )
            }
            .distinct()
            .filterNot {
                hasPermission(it)
            }
    }

    /**
     * Registers previously blocked sensors after
     * the runtime permission dialog has completed.
     */
    fun refreshPermissions() {
        if (active) {
            entries.forEach { entry ->
                val sensor = entry.sensor

                val permission =
                    requiredPermission(sensor)

                if (
                    permission != null &&
                    !hasPermission(permission)
                ) {
                    unregisterSensor(sensor)

                    readStates[sensor] =
                        SensorReadState
                            .PERMISSION_REQUIRED

                } else if (
                    readStates[sensor] ==
                    SensorReadState.PERMISSION_REQUIRED
                ) {
                    registerSensor(sensor)
                }
            }
        }

        publishSnapshot()
    }

    // ---------------------------------------------------------
    // Activity lifecycle
    // ---------------------------------------------------------

    /**
     * Starts sensor monitoring and NFC reader mode.
     *
     * Call from Activity.onResume().
     * Duplicate start requests are ignored.
     */
    fun start(
        activity: Activity
    ) {
        if (
            active &&
            currentActivity === activity
        ) {
            return
        }

        if (active) {
            stop()
        }

        currentActivity = activity

        active = true

        latestValues.clear()

        readStates.clear()

        nextNfcRetryAt = 0L

        entries.forEach { entry ->
            registerSensor(
                entry.sensor
            )
        }

        syncNfcReader()

        publishSnapshot()

        mainHandler.removeCallbacks(
            refreshTask
        )

        mainHandler.postDelayed(
            refreshTask,
            UI_REFRESH_MS
        )
    }

    /**
     * Stops all listeners, releases the NFC reader and
     * restores the Activity's original screen brightness.
     *
     * Call from Activity.onPause().
     */
    fun stop() {
        active = false

        mainHandler.removeCallbacks(
            refreshTask
        )

        registeredSensors
            .toList()
            .forEach { sensor ->
                unregisterSensor(sensor)
            }

        armedTriggers
            .toList()
            .forEach { sensor ->
                unregisterSensor(sensor)
            }

        registeredSensors.clear()

        armedTriggers.clear()

        pendingTriggers.clear()

        latestValues.clear()

        readStates.clear()

        restoreBrightness()

        disableNfcReader()

        if (nfcAdapter != null) {
            nfcState =
                NfcReaderState.INACTIVE
        }

        currentActivity = null

        publishSnapshot()
    }

    /**
     * Registers a standard or one-shot sensor safely.
     */
    private fun registerSensor(
        sensor: Sensor
    ) {
        if (!active) {
            return
        }

        if (
            sensor in registeredSensors ||
            sensor in armedTriggers
        ) {
            return
        }

        val permission =
            requiredPermission(sensor)

        if (
            permission != null &&
            !hasPermission(permission)
        ) {
            readStates[sensor] =
                SensorReadState
                    .PERMISSION_REQUIRED

            return
        }

        val manager = sensorManager

        if (manager == null) {
            readStates[sensor] =
                SensorReadState.UNAVAILABLE

            return
        }

        try {
            val registered = if (
                sensor.reportingMode ==
                Sensor.REPORTING_MODE_ONE_SHOT
            ) {
                val result =
                    manager.requestTriggerSensor(
                        triggerListener,
                        sensor
                    )

                if (result) {
                    armedTriggers.add(sensor)
                }

                result

            } else {
                val samplingInterval = when (
                    sensor.type
                ) {
                    Sensor.TYPE_ACCELEROMETER,
                    Sensor.TYPE_LINEAR_ACCELERATION ->
                        MOTION_INTERVAL_US

                    else ->
                        SENSOR_INTERVAL_US
                }

                val result =
                    manager.registerListener(
                        this,
                        sensor,
                        samplingInterval,
                        mainHandler
                    )

                if (result) {
                    registeredSensors.add(sensor)
                }

                result
            }

            readStates[sensor] =
                if (!registered) {
                    SensorReadState.UNAVAILABLE
                } else if (
                    latestValues.containsKey(sensor)
                ) {
                    SensorReadState.LIVE
                } else {
                    SensorReadState.WAITING
                }

            if (!registered) {
                Log.w(
                    TAG,
                    "Sensor registration rejected: " +
                        sensor.name
                )
            }

        } catch (e: SecurityException) {
            Log.w(
                TAG,
                "Sensor permission denied: " +
                    sensor.name,
                e
            )

            readStates[sensor] =
                if (
                    permission != null &&
                    !hasPermission(permission)
                ) {
                    SensorReadState
                        .PERMISSION_REQUIRED
                } else {
                    SensorReadState.UNAVAILABLE
                }

        } catch (e: Exception) {
            Log.w(
                TAG,
                "Sensor registration failed: " +
                    sensor.name,
                e
            )

            readStates[sensor] =
                SensorReadState.UNAVAILABLE
        }
    }

    /**
     * Unregisters an individual sensor.
     */
    private fun unregisterSensor(
        sensor: Sensor
    ) {
        val wasRegistered =
            registeredSensors.remove(sensor)

        val wasArmed =
            armedTriggers.remove(sensor)

        pendingTriggers.remove(sensor)

        if (wasRegistered) {
            try {
                sensorManager
                    ?.unregisterListener(
                        this,
                        sensor
                    )

            } catch (e: Exception) {
                Log.w(
                    TAG,
                    "Cannot unregister sensor: " +
                        sensor.name,
                    e
                )
            }
        }

        if (wasArmed) {
            try {
                sensorManager
                    ?.cancelTriggerSensor(
                        triggerListener,
                        sensor
                    )

            } catch (e: Exception) {
                Log.w(
                    TAG,
                    "Cannot cancel trigger: " +
                        sensor.name,
                    e
                )
            }
        }

        latestValues.remove(sensor)

        readStates[sensor] =
            SensorReadState.STOPPED
    }

    // ---------------------------------------------------------
    // Sensor event listeners
    // ---------------------------------------------------------

    /**
     * Receives ordinary sensor measurements.
     *
     * Copies the values because Android may reuse
     * the original SensorEvent array.
     */
    override fun onSensorChanged(
        event: SensorEvent
    ) {
        if (
            !active ||
            event.sensor !in registeredSensors
        ) {
            return
        }

        receiveValues(
            sensor = event.sensor,
            values = event.values.copyOf()
        )
    }

    /**
     * Accuracy changes are not used for UI updates.
     */
    override fun onAccuracyChanged(
        sensor: Sensor?,
        accuracy: Int
    ) {
        // No operation.
    }

    /**
     * Handles one-shot sensors such as significant motion.
     *
     * Android automatically unregisters one-shot sensors
     * after a trigger. They are rearmed on the next
     * scheduled refresh.
     */
    private val triggerListener =
        object : TriggerEventListener() {

            override fun onTrigger(
                event: TriggerEvent
            ) {
                val sensor = event.sensor

                val values =
                    event.values.copyOf()

                if (
                    !active ||
                    !armedTriggers.remove(sensor)
                ) {
                    return
                }

                receiveValues(
                    sensor = sensor,
                    values = values
                )

                pendingTriggers.add(sensor)
            }
        }

    /**
     * Stores the latest measurement and performs
     * enabled sensor utilization features.
     */
    private fun receiveValues(
        sensor: Sensor,
        values: FloatArray
    ) {
        if (values.isEmpty()) {
            return
        }

        latestValues[sensor] = values

        readStates[sensor] =
            SensorReadState.LIVE

        val entry =
            entriesBySensor[sensor] ?: return

        if (
            enabledStates[entry.key] != true
        ) {
            return
        }

        when (sensor.type) {
            Sensor.TYPE_ACCELEROMETER,
            Sensor.TYPE_LINEAR_ACCELERATION -> {
                detectShake(
                    entry = entry,
                    values = values
                )
            }
        }
    }

    // ---------------------------------------------------------
    // UI publishing loop
    // ---------------------------------------------------------

    /**
     * Publishes measurements at a controlled rate instead
     * of recomposing the dashboard for every sensor event.
     */
    private val refreshTask =
        object : Runnable {

            override fun run() {
                if (!active) {
                    return
                }

                try {
                    val triggers =
                        pendingTriggers.toList()

                    pendingTriggers.clear()

                    triggers.forEach { sensor ->
                        registerSensor(sensor)
                    }

                    updateAutoBrightness()

                    syncNfcReader()

                    publishSnapshot()

                } catch (e: Exception) {
                    Log.w(
                        TAG,
                        "Sensor refresh failed",
                        e
                    )

                } finally {
                    if (active) {
                        mainHandler.postDelayed(
                            this,
                            UI_REFRESH_MS
                        )
                    }
                }
            }
        }

    /**
     * Builds an immutable dashboard snapshot.
     */
    private fun buildSnapshot():
        DeviceSensorSnapshot {

        val items = entries.map { entry ->
            val sensor = entry.sensor

            val readState =
                readStates[sensor]
                    ?: SensorReadState.STOPPED

            val values =
                latestValues[sensor]

            val enabled =
                enabledStates[entry.key] == true

            DeviceSensorItem(
                key = entry.key,

                name = sensor.name,

                vendor = sensor.vendor,

                type = sensor.type,

                stringType =
                    sensor.stringType.orEmpty(),

                maximumRange =
                    sensor.maximumRange,

                resolution =
                    sensor.resolution,

                power =
                    sensor.power,

                readState =
                    readState,

                valueText = if (
                    values != null &&
                    readState == SensorReadState.LIVE
                ) {
                    formatValues(
                        sensor,
                        values
                    )
                } else {
                    null
                },

                enabled =
                    enabled,

                usageDescription =
                    usageDescription(
                        entry,
                        enabled
                    )
            )
        }

        return DeviceSensorSnapshot(
            inventoryAvailable =
                inventory != null,

            sensors =
                items,

            missingSensorLabels =
                missingSensorLabels(),

            hardware =
                hardwareItems,

            missingPermissions =
                getMissingPermissions(),

            nfcState =
                nfcState,

            lastNfcTag =
                lastNfcTag
        )
    }

    /**
     * Updates StateFlow only when its visible content
     * has changed.
     */
    private fun publishSnapshot() {
        try {
            _state.value =
                buildSnapshot()

        } catch (e: Exception) {
            Log.w(
                TAG,
                "Cannot publish sensor snapshot",
                e
            )
        }
    }

    // ---------------------------------------------------------
    // Measurement formatting
    // ---------------------------------------------------------

    /**
     * Converts common Android sensor measurements into
     * human-readable values with appropriate units.
     *
     * Unknown or vendor-specific sensor types fall back
     * to the original measurement array.
     */
    private fun formatValues(
        sensor: Sensor,
        values: FloatArray
    ): String {
        if (values.isEmpty()) {
            return appContext.getString(
                R.string.sensor_no_reading
            )
        }

        val first = values[0]

        val raw = values.joinToString(", ") { value ->
            appContext.getString(
                R.string.sensor_number,
                value
            )
        }

        return when (sensor.type) {

            Sensor.TYPE_LIGHT ->
                appContext.getString(
                    R.string.sensor_value_lux,
                    first
                )

            Sensor.TYPE_PROXIMITY ->
                appContext.getString(
                    R.string.sensor_value_distance,
                    first
                )

            Sensor.TYPE_ACCELEROMETER,
            Sensor.TYPE_GRAVITY,
            Sensor.TYPE_LINEAR_ACCELERATION ->
                formatAxes(
                    values,
                    R.string.sensor_unit_acceleration
                )

            Sensor.TYPE_GYROSCOPE ->
                formatAxes(
                    values,
                    R.string.sensor_unit_gyroscope
                )

            Sensor.TYPE_MAGNETIC_FIELD ->
                formatAxes(
                    values,
                    R.string.sensor_unit_magnetic
                )

            Sensor.TYPE_ACCELEROMETER_UNCALIBRATED ->
                appContext.getString(
                    R.string.sensor_value_raw_unit,
                    raw,
                    appContext.getString(
                        R.string.sensor_unit_acceleration
                    )
                )

            Sensor.TYPE_GYROSCOPE_UNCALIBRATED ->
                appContext.getString(
                    R.string.sensor_value_raw_unit,
                    raw,
                    appContext.getString(
                        R.string.sensor_unit_gyroscope
                    )
                )

            Sensor.TYPE_MAGNETIC_FIELD_UNCALIBRATED ->
                appContext.getString(
                    R.string.sensor_value_raw_unit,
                    raw,
                    appContext.getString(
                        R.string.sensor_unit_magnetic
                    )
                )

            Sensor.TYPE_AMBIENT_TEMPERATURE,
            Sensor.TYPE_TEMPERATURE ->
                appContext.getString(
                    R.string.sensor_value_temperature,
                    first
                )

            Sensor.TYPE_RELATIVE_HUMIDITY ->
                appContext.getString(
                    R.string.sensor_value_humidity,
                    first
                )

            Sensor.TYPE_PRESSURE ->
                appContext.getString(
                    R.string.sensor_value_pressure,
                    first
                )

            Sensor.TYPE_HEART_RATE ->
                appContext.getString(
                    R.string.sensor_value_heart_rate,
                    first
                )

            Sensor.TYPE_STEP_COUNTER ->
                appContext.getString(
                    R.string.sensor_value_steps,
                    first
                )

            Sensor.TYPE_STEP_DETECTOR ->
                appContext.getString(
                    R.string.sensor_value_step_event
                )

            Sensor.TYPE_SIGNIFICANT_MOTION ->
                appContext.getString(
                    R.string.sensor_value_motion_event
                )

            Sensor.TYPE_ROTATION_VECTOR,
            Sensor.TYPE_GAME_ROTATION_VECTOR,
            Sensor.TYPE_GEOMAGNETIC_ROTATION_VECTOR ->
                appContext.getString(
                    R.string.sensor_value_rotation,
                    raw
                )

            Sensor.TYPE_ORIENTATION ->
                formatAxes(
                    values,
                    R.string.sensor_unit_degree
                )

            Sensor.TYPE_HINGE_ANGLE ->
                appContext.getString(
                    R.string.sensor_value_angle,
                    first
                )

            else ->
                appContext.getString(
                    R.string.sensor_value_raw,
                    raw
                )
        }
    }

    /**
     * Formats a three-axis sensor measurement.
     */
    private fun formatAxes(
        values: FloatArray,
        unitRes: Int
    ): String {
        val unit =
            appContext.getString(unitRes)

        if (values.size < 3) {
            val raw = values.joinToString(", ") {
                appContext.getString(
                    R.string.sensor_number,
                    it
                )
            }

            return appContext.getString(
                R.string.sensor_value_raw_unit,
                raw,
                unit
            )
        }

        return appContext.getString(
            R.string.sensor_value_xyz,
            values[0],
            values[1],
            values[2],
            unit
        )
    }

    // ---------------------------------------------------------
    // Sensor utilization preferences
    // ---------------------------------------------------------

    /**
     * Safely loads a sensor's persisted utilization state.
     */
    private fun readEnabledState(
        key: String
    ): Boolean {
        return try {
            prefs.isSensorEnabled(key)

        } catch (e: Exception) {
            Log.w(
                TAG,
                "Cannot load sensor preference",
                e
            )

            false
        }
    }

    /**
     * Updates the utilization setting of a sensor.
     *
     * Sensor measurements continue independently of
     * the utilization toggle.
     */
    fun setEnabled(
        key: String,
        enabled: Boolean
    ) {
        if (
            entries.none {
                it.key == key
            }
        ) {
            return
        }

        try {
            prefs.setSensorEnabled(
                sensorKey = key,
                enabled = enabled
            )

            enabledStates[key] = enabled

            if (active) {
                updateAutoBrightness()
            }

            publishSnapshot()

        } catch (e: Exception) {
            Log.w(
                TAG,
                "Cannot update sensor preference",
                e
            )
        }
    }

    /**
     * Returns a description of the sensor's utilization.
     *
     * Unsupported automation types retain the preference
     * without claiming to execute an automation.
     */
    private fun usageDescription(
        entry: SensorEntry,
        enabled: Boolean
    ): String {
        return when (entry.sensor.type) {

            Sensor.TYPE_LIGHT -> {
                if (
                    enabled &&
                    brightnessOwner == entry.key
                ) {
                    appContext.getString(
                        R.string.sensor_usage_light_active
                    )
                } else {
                    appContext.getString(
                        R.string.sensor_usage_light
                    )
                }
            }

            Sensor.TYPE_PROXIMITY -> {
                val distance =
                    latestValues[entry.sensor]
                        ?.firstOrNull()

                when {
                    !enabled ->
                        appContext.getString(
                            R.string.sensor_usage_proximity
                        )

                    distance == null ||
                        !distance.isFinite() ||
                        entry.sensor.maximumRange <= 0f ->
                        appContext.getString(
                            R.string.sensor_usage_proximity
                        )

                    distance <
                        entry.sensor.maximumRange ->
                        appContext.getString(
                            R.string.sensor_proximity_near
                        )

                    else ->
                        appContext.getString(
                            R.string.sensor_proximity_far
                        )
                }
            }

            Sensor.TYPE_ACCELEROMETER,
            Sensor.TYPE_LINEAR_ACCELERATION -> {
                if (enabled) {
                    appContext.getString(
                        R.string.sensor_usage_shake_count,
                        shakeCounts[entry.key] ?: 0L
                    )
                } else {
                    appContext.getString(
                        R.string.sensor_usage_shake
                    )
                }
            }

            else ->
                appContext.getString(
                    R.string.sensor_usage_saved_only
                )
        }
    }

    // ---------------------------------------------------------
    // Accelerometer utilization
    // ---------------------------------------------------------

    /**
     * Detects strong device movement using acceleration.
     *
     * A cooldown prevents repeated counts from a single
     * short movement.
     */
    private fun detectShake(
        entry: SensorEntry,
        values: FloatArray
    ) {
        if (values.size < 3) {
            return
        }

        val x = values[0].toDouble()
        val y = values[1].toDouble()
        val z = values[2].toDouble()

        val magnitude = sqrt(
            x * x +
                y * y +
                z * z
        )

        if (!magnitude.isFinite()) {
            return
        }

        val dynamicAcceleration =
            if (
                entry.sensor.type ==
                Sensor.TYPE_LINEAR_ACCELERATION
            ) {
                magnitude
            } else {
                abs(
                    magnitude -
                        SensorManager.GRAVITY_EARTH
                )
            }

        if (
            dynamicAcceleration <
            SHAKE_THRESHOLD
        ) {
            return
        }

        val now =
            SystemClock.elapsedRealtime()

        val last =
            lastShakeTimes[entry.key]

        if (
            last != null &&
            now - last < SHAKE_COOLDOWN_MS
        ) {
            return
        }

        lastShakeTimes[entry.key] =
            now

        shakeCounts[entry.key] =
            (shakeCounts[entry.key] ?: 0L) + 1L
    }

    // ---------------------------------------------------------
    // Light sensor utilization
    // ---------------------------------------------------------

    /**
     * Dims the application window in dark environments.
     *
     * Uses hysteresis to avoid rapid brightness changes
     * around the light threshold.
     */
    private fun updateAutoBrightness() {
        val activity =
            currentActivity ?: return

        if (!active) {
            return
        }

        val entry = entries.firstOrNull {
            it.sensor.type == Sensor.TYPE_LIGHT &&
                enabledStates[it.key] == true &&
                readStates[it.sensor] ==
                    SensorReadState.LIVE &&
                latestValues[it.sensor]
                    ?.firstOrNull()
                    ?.let { value ->
                        value.isFinite() &&
                            value >= 0f
                    } == true
        }

        if (entry == null) {
            restoreBrightness()

            return
        }

        val lux =
            latestValues[entry.sensor]
                ?.firstOrNull()
                ?: return

        if (
            brightnessOwner != null &&
            brightnessOwner != entry.key
        ) {
            restoreBrightness()
        }

        try {
            if (
                originalBrightness == null &&
                lux <= DARK_ENTER_LUX
            ) {
                val attributes =
                    activity.window.attributes

                val previous =
                    attributes.screenBrightness

                val target = if (
                    previous >= 0f
                ) {
                    minOf(
                        previous,
                        DARK_BRIGHTNESS
                    )
                } else {
                    DARK_BRIGHTNESS
                }

                attributes.screenBrightness =
                    target

                activity.window.attributes =
                    attributes

                originalBrightness =
                    previous

                brightnessOwner =
                    entry.key

            } else if (
                originalBrightness != null &&
                lux >= DARK_EXIT_LUX
            ) {
                restoreBrightness()
            }

        } catch (e: Exception) {
            Log.w(
                TAG,
                "Cannot apply auto brightness",
                e
            )
        }
    }

    /**
     * Restores the Activity window's previous brightness.
     *
     * A brightness value of -1 restores system-managed
     * screen brightness.
     */
    private fun restoreBrightness() {
        val previous =
            originalBrightness ?: return

        val activity =
            currentActivity

        try {
            if (activity != null) {
                val attributes =
                    activity.window.attributes

                attributes.screenBrightness =
                    previous

                activity.window.attributes =
                    attributes
            }

        } catch (e: Exception) {
            Log.w(
                TAG,
                "Cannot restore brightness",
                e
            )

        } finally {
            originalBrightness = null

            brightnessOwner = null
        }
    }

    // ---------------------------------------------------------
    // NFC reader mode
    // ---------------------------------------------------------

    /**
     * Synchronizes NFC reader mode with the current
     * Activity and NFC adapter state.
     *
     * Also detects NFC being enabled or disabled
     * while the Activity is running.
     */
    private fun syncNfcReader() {
        val activity =
            currentActivity ?: return

        val adapter =
            nfcAdapter ?: return

        if (!active) {
            return
        }

        val enabled = try {
            adapter.isEnabled

        } catch (e: Exception) {
            Log.w(
                TAG,
                "Cannot check NFC adapter state",
                e
            )

            disableNfcReader()

            nfcState =
                NfcReaderState.ERROR

            return
        }

        if (!enabled) {
            disableNfcReader()

            nextNfcRetryAt = 0L

            nfcState =
                NfcReaderState.DISABLED

            return
        }

        if (nfcReaderActive) {
            nfcState =
                NfcReaderState.READY

            return
        }

        val now =
            SystemClock.elapsedRealtime()

        if (now < nextNfcRetryAt) {
            return
        }

        nextNfcRetryAt =
            now + NFC_RETRY_MS

        val generation =
            ++nfcGeneration

        try {
            val flags =
                NfcAdapter.FLAG_READER_NFC_A or
                    NfcAdapter.FLAG_READER_NFC_B or
                    NfcAdapter.FLAG_READER_NFC_F or
                    NfcAdapter.FLAG_READER_NFC_V or
                    NfcAdapter.FLAG_READER_NFC_BARCODE

            adapter.enableReaderMode(
                activity,

                NfcAdapter.ReaderCallback { tag ->

                    // NFC callbacks run on a framework
                    // thread, not the Compose UI thread.
                    val result =
                        readNfcTag(tag)

                    mainHandler.post {
                        if (
                            active &&
                            nfcReaderActive &&
                            generation ==
                                nfcGeneration
                        ) {
                            lastNfcTag =
                                result

                            publishSnapshot()
                        }
                    }
                },

                flags,

                null
            )

            nfcReaderActive = true

            nfcState =
                NfcReaderState.READY

        } catch (e: Exception) {
            Log.w(
                TAG,
                "Cannot enable NFC reader mode",
                e
            )

            nfcReaderActive = false

            nfcState =
                NfcReaderState.ERROR
        }
    }

    /**
     * Disables NFC reader mode.
     *
     * Invalidates pending callbacks from a previous
     * Activity session.
     */
    private fun disableNfcReader() {
        nfcGeneration++

        val wasActive =
            nfcReaderActive

        nfcReaderActive = false

        if (!wasActive) {
            return
        }

        val activity =
            currentActivity ?: return

        try {
            nfcAdapter
                ?.disableReaderMode(
                    activity
                )

        } catch (e: Exception) {
            Log.w(
                TAG,
                "Cannot disable NFC reader mode",
                e
            )
        }
    }

    /**
     * Reads a tag identifier, supported technologies and
     * NDEF records.
     *
     * Does not write to the tag or automatically open
     * any URI contained in a record.
     */
    private fun readNfcTag(
        tag: Tag
    ): NfcTagSnapshot {
        val id = try {
            (tag.id ?: ByteArray(0))
                .joinToString("") { byte ->
                    String.format(
                        Locale.US,
                        "%02X",
                        byte.toInt() and 0xFF
                    )
                }

        } catch (e: Exception) {
            Log.w(
                TAG,
                "Cannot read NFC tag ID",
                e
            )

            ""
        }

        val technologies = try {
            tag.techList.orEmpty()
                .map { technology ->
                    technology.substringAfterLast(
                        '.'
                    )
                }

        } catch (e: Exception) {
            Log.w(
                TAG,
                "Cannot read NFC technologies",
                e
            )

            emptyList()
        }

        val records =
            mutableListOf<String>()

        var ndef: Ndef? =
            null

        try {
            ndef = Ndef.get(tag)

            if (ndef == null) {
                records.add(
                    appContext.getString(
                        R.string.nfc_no_ndef
                    )
                )

            } else {
                val message =
                    ndef.cachedNdefMessage
                        ?: run {
                            ndef.connect()

                            ndef.ndefMessage
                        }

                val ndefRecords =
                    message?.records.orEmpty()

                if (ndefRecords.isEmpty()) {
                    records.add(
                        appContext.getString(
                            R.string.nfc_empty_ndef
                        )
                    )

                } else {
                    ndefRecords
                        .take(MAX_NDEF_RECORDS)
                        .forEach { record ->
                            records.add(
                                parseNdefRecord(
                                    record
                                )
                            )
                        }

                    if (
                        ndefRecords.size >
                        MAX_NDEF_RECORDS
                    ) {
                        records.add(
                            appContext.getString(
                                R.string.nfc_records_truncated
                            )
                        )
                    }
                }
            }

        } catch (e: Exception) {
            Log.w(
                TAG,
                "Cannot read NDEF message",
                e
            )

            records.add(
                appContext.getString(
                    R.string.nfc_read_error
                )
            )

        } finally {
            try {
                ndef?.close()

            } catch (e: Exception) {
                Log.w(
                    TAG,
                    "Cannot close NFC connection",
                    e
                )
            }
        }

        return NfcTagSnapshot(
            id = id,

            technologies =
                technologies,

            records =
                records.toList(),

            scannedAt =
                System.currentTimeMillis()
        )
    }

    /**
     * Parses NFC Forum text and URI records.
     *
     * Unknown record types are reported without attempting
     * to execute or interpret arbitrary binary payloads.
     */
    private fun parseNdefRecord(
        record: NdefRecord
    ): String {
        return try {
            if (
                record.tnf ==
                    NdefRecord.TNF_WELL_KNOWN &&
                record.type.contentEquals(
                    NdefRecord.RTD_TEXT
                )
            ) {
                val payload =
                    record.payload

                if (payload.isEmpty()) {
                    return appContext.getString(
                        R.string.nfc_record_error
                    )
                }

                val status =
                    payload[0].toInt() and 0xFF

                val languageLength =
                    status and 0x3F

                val charset = if (
                    status and 0x80 == 0
                ) {
                    Charsets.UTF_8
                } else {
                    Charsets.UTF_16
                }

                val textOffset =
                    1 + languageLength

                if (
                    textOffset > payload.size
                ) {
                    return appContext.getString(
                        R.string.nfc_record_error
                    )
                }

                val text = String(
                    payload,
                    textOffset,
                    payload.size - textOffset,
                    charset
                )

                appContext.getString(
                    R.string.nfc_record_text,
                    limitNdefText(text)
                )

            } else {
                val uri =
                    record.toUri()

                if (uri != null) {
                    appContext.getString(
                        R.string.nfc_record_uri,
                        limitNdefText(
                            uri.toString()
                        )
                    )

                } else {
                    appContext.getString(
                        R.string.nfc_record_unknown,
                        record.tnf.toInt(),
                        record.payload.size
                    )
                }
            }

        } catch (e: Exception) {
            Log.w(
                TAG,
                "Cannot parse NDEF record",
                e
            )

            appContext.getString(
                R.string.nfc_record_error
            )
        }
    }

    /**
     * Limits very large NFC record strings to protect
     * the dashboard from oversized tag contents.
     */
    private fun limitNdefText(
        text: String
    ): String {
        if (
            text.length <=
            MAX_NDEF_TEXT_LENGTH
        ) {
            return text
        }

        return appContext.getString(
            R.string.nfc_text_truncated,
            text.take(
                MAX_NDEF_TEXT_LENGTH
            )
        )
    }
}