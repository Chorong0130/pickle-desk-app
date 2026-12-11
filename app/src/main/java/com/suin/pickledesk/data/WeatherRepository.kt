package com.suin.pickledesk.data

import android.util.Log
import com.suin.pickledesk.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.Locale
import kotlin.coroutines.coroutineContext

class WeatherRepository {

    companion object {
        private const val TAG = "WeatherRepository"

        const val REFRESH_INTERVAL_MS = 10 * 60 * 1000L

        private const val UMBRELLA_THRESHOLD = 60

        /**
         * 날씨를 물어볼 좌표. local.properties 의 DESK_WEATHER_LAT/LON 에서 주입되며
         * 비어 있으면 서울시청(37.5665, 126.9780)이다.
         */
        private val WEATHER_URL: String =
            "https://api.open-meteo.com/v1/forecast" +
                "?latitude=" + BuildConfig.DEFAULT_WEATHER_LAT.trim() +
                "&longitude=" + BuildConfig.DEFAULT_WEATHER_LON.trim() +
                "&current=temperature_2m," +
                "relative_humidity_2m,weather_code" +
                "&daily=weather_code," +
                "temperature_2m_max," +
                "temperature_2m_min," +
                "precipitation_probability_max" +
                "&hourly=temperature_2m," +
                "weather_code," +
                "precipitation_probability" +
                "&forecast_days=1" +
                "&timezone=Asia/Seoul"
    }

    // ---------------------------------------------------------
    // Weather refresh
    // ---------------------------------------------------------

    suspend fun refresh(): WeatherState {
        return withContext(Dispatchers.IO) {
            try {
                val raw = HttpClient.get(WEATHER_URL)

                val root = JSONObject(raw)

                val current = root.getJSONObject("current")
                val daily = root.getJSONObject("daily")
                val hourly = root.getJSONObject("hourly")

                // ---------------------------------------------
                // Current weather
                // ---------------------------------------------

                val temperature = current.getDouble(
                    "temperature_2m"
                )

                val humidity = current.getInt(
                    "relative_humidity_2m"
                )

                val weatherCode = current.getInt(
                    "weather_code"
                )

                require(temperature.isFinite())
                require(humidity in 0..100)

                // ---------------------------------------------
                // Daily weather
                // ---------------------------------------------

                val date = daily.getJSONArray("time")
                    .getString(0)

                val tempMax = daily.getJSONArray(
                    "temperature_2m_max"
                ).getDouble(0)

                val tempMin = daily.getJSONArray(
                    "temperature_2m_min"
                ).getDouble(0)

                val precipitationProbability =
                    daily.getJSONArray(
                        "precipitation_probability_max"
                    ).getInt(0)

                val dailyWeatherCode =
                    daily.getJSONArray("weather_code")
                        .getInt(0)

                require(tempMax.isFinite())
                require(tempMin.isFinite())
                require(tempMax >= tempMin)
                require(
                    precipitationProbability in 0..100
                )

                // ---------------------------------------------
                // Hourly forecast summary
                // ---------------------------------------------

                val morning = parsePeriod(
                    hourly = hourly,
                    date = date,
                    hour = 9,
                    label = "오전"
                )

                val afternoon = parsePeriod(
                    hourly = hourly,
                    date = date,
                    hour = 15,
                    label = "오후"
                )

                val evening = parsePeriod(
                    hourly = hourly,
                    date = date,
                    hour = 21,
                    label = "밤"
                )

                /*
                 * 오늘 00시부터 23시까지 시간대별 예보를
                 * 모두 구성한다.
                 */
                val periods = (0..23).mapNotNull { hour ->
                    parsePeriod(
                        hourly = hourly,
                        date = date,
                        hour = hour,
                        label = ""
                    )
                }

                // ---------------------------------------------
                // Umbrella recommendation
                // ---------------------------------------------

                val hourlyCodes =
                    hourly.getJSONArray("weather_code")

                val hourlyTimes =
                    hourly.getJSONArray("time")

                val hourlyProbabilities =
                    hourly.getJSONArray(
                        "precipitation_probability"
                    )

                var hourlyUmbrellaNeeded = false

                for (
                    index in 0 until hourlyTimes.length()
                ) {

                    val time = hourlyTimes.optString(index)

                    if (!time.startsWith("${date}T")) {
                        continue
                    }

                    val code =
                        hourlyCodes.optInt(index, -1)

                    val probability =
                        hourlyProbabilities.optInt(
                            index,
                            -1
                        )

                    if (
                        isPrecipitationWeather(code) ||
                        probability in
                        UMBRELLA_THRESHOLD..100
                    ) {
                        hourlyUmbrellaNeeded = true
                        break
                    }
                }

                val umbrellaNeeded =
                    isPrecipitationWeather(weatherCode) ||
                        isPrecipitationWeather(
                            dailyWeatherCode
                        ) ||
                        precipitationProbability >=
                        UMBRELLA_THRESHOLD ||
                        hourlyUmbrellaNeeded

                coroutineContext.ensureActive()

                // ---------------------------------------------
                // Result
                // ---------------------------------------------

                WeatherState.Success(
                    WeatherData(
                        temperature = temperature,
                        humidity = humidity,
                        weatherCode = weatherCode,
                        fetchedAt = System.currentTimeMillis(),
                        tempMax = tempMax,
                        tempMin = tempMin,
                        precipitationProbability =
                            precipitationProbability,
                        dailyWeatherCode = dailyWeatherCode,
                        umbrellaNeeded = umbrellaNeeded,
                        morning = morning,
                        afternoon = afternoon,
                        evening = evening,
                        periods = periods
                    )
                )

            } catch (e: CancellationException) {
                throw e

            } catch (e: Exception) {
                coroutineContext.ensureActive()

                Log.w(TAG, "Weather refresh failed", e)

                WeatherState.Error
            }
        }
    }

    // ---------------------------------------------------------
    // Hourly forecast parser
    // ---------------------------------------------------------

    private fun parsePeriod(
        hourly: JSONObject,
        date: String,
        hour: Int,
        label: String
    ): WeatherPeriod? {

        val times = hourly.getJSONArray("time")

        val temperatures =
            hourly.getJSONArray("temperature_2m")

        val weatherCodes =
            hourly.getJSONArray("weather_code")

        val probabilities =
            hourly.getJSONArray(
                "precipitation_probability"
            )

        val targetTime = String.format(
            Locale.US,
            "%sT%02d:00",
            date,
            hour
        )

        var targetIndex = -1

        for (index in 0 until times.length()) {

            if (times.optString(index) == targetTime) {
                targetIndex = index
                break
            }
        }

        if (targetIndex < 0) {
            return null
        }

        if (
            targetIndex >= temperatures.length() ||
            targetIndex >= weatherCodes.length() ||
            targetIndex >= probabilities.length()
        ) {
            return null
        }

        if (
            temperatures.isNull(targetIndex) ||
            weatherCodes.isNull(targetIndex) ||
            probabilities.isNull(targetIndex)
        ) {
            return null
        }

        val temperature = temperatures.optDouble(
            targetIndex,
            Double.NaN
        )

        val weatherCode =
            weatherCodes.optInt(targetIndex, -1)

        val precipitationProbability =
            probabilities.optInt(targetIndex, -1)

        if (!temperature.isFinite()) {
            return null
        }

        if (weatherCode < 0) {
            return null
        }

        if (precipitationProbability !in 0..100) {
            return null
        }

        return WeatherPeriod(
            hour = hour,
            label = label,
            temperature = temperature,
            weatherCode = weatherCode,
            precipitationProbability =
                precipitationProbability
        )
    }

    // ---------------------------------------------------------
    // WMO precipitation codes
    // ---------------------------------------------------------

    private fun isPrecipitationWeather(code: Int): Boolean {
        return when (code) {
            51, 53, 55, 56, 57 -> true
            61, 63, 65, 66, 67 -> true
            71, 73, 75, 77 -> true
            80, 81, 82 -> true
            85, 86 -> true
            95, 96, 99 -> true
            else -> false
        }
    }
}
