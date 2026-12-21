package com.suin.pickledesk.data

import android.util.Log
import org.json.JSONObject

data class DDayItem(
    val label: String = "",
    val sub: String = "",
    val date: String = ""
)

data class WatchItem(
    val name: String = "",
    val desc: String = "",
    val freq: String = ""
)

data class MoneyItem(
    val label: String = "",
    val value: String = ""
)

data class TransitLeg(
    val routeName: String = "",
    val stopId: String = "",
    val stopName: String = "",
    val direction: String = ""
)

data class TransitPlan(
    val walkMinutes: Int = 0,
    val rideMinutes: Int = 0,
    val transferMinutes: Int = 0,
    val bufferMinutes: Int = 0,
    val legs: List<TransitLeg> = emptyList(),
    val trackingStops: List<TransitLeg> = emptyList()
) {
    val totalMinutes: Int get() = walkMinutes + rideMinutes + transferMinutes + bufferMinutes
    val hasBreakdown: Boolean get() = totalMinutes > 0
}

data class ScheduleItem(
    val date: String = "",
    val title: String = "",
    val sub: String = "",
    val transit: TransitPlan? = null
)

data class ChecklistItem(
    val key: String = "",
    val title: String = "",
    val sub: String = ""
)

data class MusicItem(
    val title: String = "",
    val artist: String = "",
    val cover: String = "cover_1",
    val spotifyUrl: String = ""
)

data class WakeAlarmSettings(
    val enabled: Boolean = true,
    val prepMinutes: Int = 60,
    // 서버(wakeAlarm)에 함께 저장되는 출발 시각 상태(선택 필드).
    val departureDate: String = "",
    val departureTime: String = "",
    val departMillis: Long = 0L,
    val skippedDate: String = "",
    val updatedAt: String = "",
    val updatedAtMillis: Long = 0L
)

data class TransitStatusSettings(
    val home: String = "",
    val memo: String = "",
    val favoritesJson: String = ""
)

data class DeviceScheduleItem(
    val key: String,
    val title: String,
    val begin: String,
    val end: String,
    val allDay: Boolean,
    val calendarName: String,
    val notes: String
)

data class StatusData(
    val updatedLabel: String = "",
    val updatedAt: String = "",
    val heroStatus: String = "",
    val ddays: List<DDayItem> = emptyList(),
    val watches: List<WatchItem> = emptyList(),
    val money: List<MoneyItem> = emptyList(),
    val schedule: List<ScheduleItem> = emptyList(),
    val checklist: List<ChecklistItem> = emptyList(),
    val music: List<MusicItem> = emptyList(),
    val phoneAtHome: Boolean? = null,
    val wakeAlarm: WakeAlarmSettings =
        WakeAlarmSettings(),
    val transit: TransitStatusSettings =
        TransitStatusSettings(),
    val deviceSchedule: List<DeviceScheduleItem> = emptyList()
)

enum class DataSource {
    REMOTE,
    CACHE,
    BUILT_IN
}

data class StatusSnapshot(
    val data: StatusData,
    val source: DataSource,
    val fetchedAt: Long = 0L
)

data class WeatherPeriod(
    val hour: Int,
    val label: String,
    val temperature: Double,
    val weatherCode: Int,
    val precipitationProbability: Int
)

data class WeatherData(
    val temperature: Double,
    val humidity: Int,
    val weatherCode: Int,
    val fetchedAt: Long = System.currentTimeMillis(),
    val tempMax: Double,
    val tempMin: Double,
    val precipitationProbability: Int,
    val dailyWeatherCode: Int,
    val umbrellaNeeded: Boolean,
    val morning: WeatherPeriod? = null,
    val afternoon: WeatherPeriod? = null,
    val evening: WeatherPeriod? = null,
    val periods: List<WeatherPeriod> = emptyList()
)

sealed interface WeatherState {
    data object Loading : WeatherState

    data object Error : WeatherState

    data class Success(
        val data: WeatherData
    ) : WeatherState
}

object StatusParser {

    private const val TAG = "StatusParser"

    /** wakeAlarm.updatedAt(ISO8601)을 epoch millis로 읽는다. 실패하면 0. */
    internal fun parseWakeAlarmIsoMillis(value: String): Long {
        val text = value.trim()
        if (text.isEmpty()) return 0L
        val patterns = listOf(
            "yyyy-MM-dd'T'HH:mm:ss.SSSXXX",
            "yyyy-MM-dd'T'HH:mm:ssXXX"
        )
        for (pattern in patterns) {
            try {
                val parsed = java.text.SimpleDateFormat(
                    pattern,
                    java.util.Locale.US
                ).parse(text)
                if (parsed != null) return parsed.time
            } catch (_: Exception) {
                // 다음 형식으로 시도한다.
            }
        }
        return 0L
    }

    private fun parseScheduleTransit(
        item: JSONObject
    ): TransitPlan? {
        return try {
            val transit = item.optJSONObject("transit")
                ?: return null
            val array = transit.optJSONArray("legs")
            val legs = mutableListOf<TransitLeg>()

            if (array != null) {
                for (index in 0 until array.length()) {
                    val leg = array.optJSONObject(index)
                        ?: continue
                    legs.add(
                        TransitLeg(
                            routeName = leg.safeString("routeName"),
                            stopId = leg.safeString("stopId"),
                            stopName = leg.safeString("stopName"),
                            direction = leg.safeString("direction")
                        )
                    )
                }
            }

            // 실시간 조회용 정류장 목록을 별도로 파싱한다.
            val trackingArray = transit.optJSONArray("trackingStops")
            val trackingStops = mutableListOf<TransitLeg>()

            if (trackingArray != null) {
                for (index in 0 until trackingArray.length()) {
                    val stop = trackingArray.optJSONObject(index)
                        ?: continue
                    trackingStops.add(
                        TransitLeg(
                            routeName = stop.safeString("routeName"),
                            stopId = stop.safeString("stopId"),
                            stopName = stop.safeString("stopName"),
                            direction = stop.safeString("direction")
                        )
                    )
                }
            }

            TransitPlan(
                walkMinutes = transit.optInt("walkMinutes", 0)
                    .coerceAtLeast(0),
                rideMinutes = transit.optInt("rideMinutes", 0)
                    .coerceAtLeast(0),
                transferMinutes = transit.optInt("transferMinutes", 0)
                    .coerceAtLeast(0),
                bufferMinutes = transit.optInt("bufferMinutes", 0)
                    .coerceAtLeast(0),
                legs = legs,
                trackingStops = trackingStops
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun JSONObject.safeString(
        key: String,
        default: String = ""
    ): String {
        return try {
            if (isNull(key)) {
                default
            } else {
                val value = opt(key)

                if (value is String) {
                    value
                } else {
                    default
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Invalid field: $key", e)
            default
        }
    }

    private fun <T> JSONObject.safeList(
        key: String,
        fallback: List<T>,
        mapper: (JSONObject) -> T
    ): List<T> {
        val array = optJSONArray(key) ?: return fallback

        return buildList {
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index)

                if (item == null) {
                    Log.w(TAG, "Invalid item: $key[$index]")
                    continue
                }

                try {
                    add(mapper(item))
                } catch (e: Exception) {
                    Log.w(
                        TAG,
                        "Failed to parse $key[$index]",
                        e
                    )
                }
            }
        }
    }

    fun parse(
        raw: String,
        defaults: StatusData = StatusData()
    ): StatusData {
        val root = JSONObject(raw)

        val wakeAlarmObject =
            root.optJSONObject("wakeAlarm")

        val transitObject =
            root.optJSONObject("transit")

        val wakeAlarmUpdatedAt =
            wakeAlarmObject?.safeString("updatedAt").orEmpty()

        val wakeAlarmUpdatedAtMillis =
            wakeAlarmObject?.optLong("updatedAtMillis", 0L)
                ?.coerceAtLeast(0L)
                ?: 0L

        val wakeAlarmSettings =
            WakeAlarmSettings(
                enabled = wakeAlarmObject
                    ?.optBoolean("enabled", true)
                    ?: true,

                prepMinutes = (
                    wakeAlarmObject
                        ?.optInt("prepMinutes", 60)
                        ?: 60
                ).coerceIn(1, 240),

                departureDate = wakeAlarmObject
                    ?.safeString("departureDate")
                    .orEmpty(),

                departureTime = wakeAlarmObject
                    ?.safeString("departureTime")
                    .orEmpty(),

                departMillis = wakeAlarmObject
                    ?.optLong("departMillis", 0L)
                    ?.coerceAtLeast(0L)
                    ?: 0L,

                skippedDate = wakeAlarmObject
                    ?.safeString("skippedDate")
                    .orEmpty(),

                updatedAt = wakeAlarmUpdatedAt,

                updatedAtMillis = wakeAlarmUpdatedAtMillis.takeIf {
                    it > 0L
                } ?: parseWakeAlarmIsoMillis(wakeAlarmUpdatedAt)
            )

        val transitSettings =
            TransitStatusSettings(
                home = transitObject
                    ?.safeString("home")
                    .orEmpty(),

                memo = transitObject
                    ?.safeString("memo")
                    .orEmpty(),

                favoritesJson = transitObject
                    ?.optJSONArray("favorites")
                    ?.toString()
                    .orEmpty()
            )

        return StatusData(
            wakeAlarm = wakeAlarmSettings,

            transit = transitSettings,

            deviceSchedule = root.safeList(
                "deviceSchedule",
                emptyList<DeviceScheduleItem>()
            ) { item ->
                val key = item.safeString("key")
                val title = item.safeString("title")
                val begin = item.safeString("begin")
                val end = item.safeString("end")
                val allDay = item.opt("allDay") as? Boolean
                val beginMillis = parseDeviceCalendarMillis(begin)
                val endMillis = parseDeviceCalendarMillis(end)
                require(key.isNotBlank() && title.isNotBlank() &&
                    allDay != null && beginMillis != null &&
                    endMillis != null && endMillis >= beginMillis)
                DeviceScheduleItem(
                    key = key,
                    title = title,
                    begin = begin,
                    end = end,
                    allDay = allDay,
                    calendarName = item.safeString("calendarName"),
                    notes = item.safeString("notes")
                )
            },

            updatedLabel = root.safeString(
                "updated_label",
                defaults.updatedLabel
            ),

            updatedAt = root.safeString(
                "updated_at",
                defaults.updatedAt
            ),

            phoneAtHome = root.opt("phone_at_home") as? Boolean,

            heroStatus = root.safeString(
                "hero_status",
                defaults.heroStatus
            ),

            ddays = root.safeList(
                "ddays",
                defaults.ddays
            ) {
                DDayItem(
                    label = it.safeString("label"),
                    sub = it.safeString("sub"),
                    date = it.safeString("date")
                )
            },

            watches = root.safeList(
                "watches",
                defaults.watches
            ) {
                WatchItem(
                    name = it.safeString("name"),
                    desc = it.safeString("desc"),
                    freq = it.safeString("freq")
                )
            },

            money = root.safeList(
                "money",
                defaults.money
            ) {
                MoneyItem(
                    label = it.safeString("label"),
                    value = it.safeString("value")
                )
            },

            schedule = root.safeList(
                "schedule",
                defaults.schedule
            ) {
                ScheduleItem(
                    date = it.safeString("date"),
                    title = it.safeString("title"),
                    sub = it.safeString("sub"),
                    transit = parseScheduleTransit(it)
                )
            },

            checklist = root.safeList(
                "checklist",
                defaults.checklist
            ) {
                ChecklistItem(
                    key = it.safeString("key"),
                    title = it.safeString("title"),
                    sub = it.safeString("sub")
                )
            }.filter {
                it.key.isNotBlank()
            }.distinctBy {
                it.key
            },

            music = root.safeList(
                "music",
                defaults.music
            ) {
                MusicItem(
                    title = it.safeString("title"),
                    artist = it.safeString("artist"),
                    cover = it.safeString(
                        "cover",
                        "cover_1"
                    ),
                    spotifyUrl = it.safeString(
                        "spotify_url"
                    )
                )
            }
        )
    }
}
