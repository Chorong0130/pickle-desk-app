package com.suin.pickledesk.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.suin.pickledesk.R
import com.suin.pickledesk.data.WeatherData
import com.suin.pickledesk.data.WeatherPeriod
import com.suin.pickledesk.data.WeatherState
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

// -------------------------------------------------------------
// Weather description
// -------------------------------------------------------------

private data class TodayWeatherDescription(
    val emoji: String,
    val label: Int
)

private fun todayWeatherDescription(
    code: Int
): TodayWeatherDescription {
    return when (code) {
        0 -> TodayWeatherDescription(
            "☀️",
            R.string.weather_clear
        )

        1 -> TodayWeatherDescription(
            "🌤️",
            R.string.weather_partly_cloudy
        )

        2, 3 -> TodayWeatherDescription(
            "☁️",
            R.string.weather_cloudy
        )

        45, 48 -> TodayWeatherDescription(
            "🌫️",
            R.string.weather_fog
        )

        51, 53, 55, 56, 57 -> TodayWeatherDescription(
            "🌦️",
            R.string.weather_drizzle
        )

        61, 63, 65, 66, 67 -> TodayWeatherDescription(
            "🌧️",
            R.string.weather_rain
        )

        71, 73, 75, 77 -> TodayWeatherDescription(
            "❄️",
            R.string.weather_snow
        )

        80, 81, 82 -> TodayWeatherDescription(
            "🌦️",
            R.string.weather_shower
        )

        85, 86 -> TodayWeatherDescription(
            "🌨️",
            R.string.weather_snow
        )

        95, 96, 99 -> TodayWeatherDescription(
            "⛈️",
            R.string.weather_thunder
        )

        else -> TodayWeatherDescription(
            "🌡️",
            R.string.weather_unknown
        )
    }
}

// -------------------------------------------------------------
// Public weather card
// -------------------------------------------------------------

@Composable
fun TodayWeatherCard(
    state: WeatherState
) {

    DeskCard(
        title = stringResource(
            R.string.weather_title
        ),

        trailing = {

            Box(
                modifier = Modifier
                    .background(
                        color = DeskColors.Blue.copy(
                            alpha = 0.12f
                        ),
                        shape = RoundedCornerShape(6.dp)
                    )
                    .padding(
                        horizontal = 8.dp,
                        vertical = 4.dp
                    )
            ) {

                Text(
                    text = stringResource(
                        R.string.weather_provider
                    ),

                    color = DeskColors.Blue,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    ) {

        when (state) {

            WeatherState.Loading -> {

                Text(
                    text = stringResource(
                        R.string.weather_loading
                    ),

                    color = DeskColors.TextSecondary,
                    fontSize = 13.sp,

                    modifier = Modifier.padding(
                        vertical = 8.dp
                    )
                )
            }

            WeatherState.Error -> {

                Text(
                    text = stringResource(
                        R.string.weather_error
                    ),

                    color = DeskColors.Yellow,
                    fontSize = 14.sp,

                    modifier = Modifier.padding(
                        vertical = 8.dp
                    )
                )
            }

            is WeatherState.Success -> {

                val data = state.data

                CurrentWeatherSummary(data = data)

                DailyWeatherSummary(data = data)

                UmbrellaRecommendation(
                    needed = data.umbrellaNeeded
                )

                HorizontalDivider(color = DeskColors.Border)

                Text(
                    text = stringResource(
                        R.string.weather_period_title
                    ),

                    color = DeskColors.TextPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold
                )

                WeatherPeriodsSummary(data = data)
            }
        }
    }
}

// -------------------------------------------------------------
// Current weather
// -------------------------------------------------------------

@Composable
private fun CurrentWeatherSummary(
    data: WeatherData
) {

    val description = todayWeatherDescription(
        data.weatherCode
    )

    Row(
        modifier = Modifier.fillMaxWidth(),

        verticalAlignment = Alignment.CenterVertically,

        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {

        Text(
            text = description.emoji,
            fontSize = 40.sp
        )

        Column(
            modifier = Modifier.weight(1f),

            verticalArrangement =
                Arrangement.spacedBy(3.dp)
        ) {

            Text(
                text = stringResource(
                    R.string.weather_temperature,
                    data.temperature
                ),

                fontSize = 34.sp,
                lineHeight = 40.sp,
                fontWeight = FontWeight.Bold,
                color = DeskColors.TextPrimary
            )

            Text(
                text = stringResource(
                    description.label
                ),

                color = DeskColors.TextSecondary,
                fontSize = 14.sp
            )
        }

        Column(
            horizontalAlignment = Alignment.End,

            verticalArrangement =
                Arrangement.spacedBy(5.dp)
        ) {

            Text(
                text = stringResource(
                    R.string.weather_humidity,
                    data.humidity
                ),

                color = DeskColors.Blue,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold
            )

            Text(
                text = stringResource(
                    R.string.weather_updated_at,
                    formatWeatherTime(data.fetchedAt)
                ),

                color = DeskColors.TextSecondary,
                fontSize = 11.sp
            )
        }
    }
}

// -------------------------------------------------------------
// Daily summary
// -------------------------------------------------------------

@Composable
private fun DailyWeatherSummary(
    data: WeatherData
) {

    val dailyDescription = todayWeatherDescription(
        data.dailyWeatherCode
    )

    Text(
        text = stringResource(
            R.string.weather_daily_condition,
            dailyDescription.emoji,
            stringResource(dailyDescription.label)
        ),

        color = DeskColors.TextSecondary,
        fontSize = 12.sp
    )

    Row(
        modifier = Modifier.fillMaxWidth(),

        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {

        WeatherMetric(
            modifier = Modifier.weight(1f),

            title = stringResource(
                R.string.weather_daily_max
            ),

            value = stringResource(
                R.string.weather_temperature_short,
                data.tempMax
            ),

            valueColor = DeskColors.Red
        )

        WeatherMetric(
            modifier = Modifier.weight(1f),

            title = stringResource(
                R.string.weather_daily_min
            ),

            value = stringResource(
                R.string.weather_temperature_short,
                data.tempMin
            ),

            valueColor = DeskColors.Blue
        )

        WeatherMetric(
            modifier = Modifier.weight(1f),

            title = stringResource(
                R.string.weather_precipitation
            ),

            value = stringResource(
                R.string.weather_probability_value,
                data.precipitationProbability
            ),

            valueColor = if (
                data.precipitationProbability >= 60
            ) {
                DeskColors.Yellow
            } else {
                DeskColors.Blue
            }
        )
    }
}

@Composable
private fun WeatherMetric(
    modifier: Modifier = Modifier,
    title: String,
    value: String,
    valueColor: Color
) {

    Column(
        modifier = modifier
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
            fontSize = 11.sp,
            maxLines = 1
        )

        Text(
            text = value,
            color = valueColor,
            fontSize = 20.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1
        )
    }
}

// -------------------------------------------------------------
// Umbrella recommendation
// -------------------------------------------------------------

@Composable
private fun UmbrellaRecommendation(
    needed: Boolean
) {

    val color = if (needed) {
        DeskColors.Yellow
    } else {
        DeskColors.Green
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(
                color = color.copy(alpha = 0.10f),
                shape = RoundedCornerShape(8.dp)
            )
            .padding(
                horizontal = 12.dp,
                vertical = 10.dp
            ),

        verticalAlignment = Alignment.CenterVertically,

        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {

        Text(
            text = if (needed) "☂️" else "✓",
            color = color,
            fontSize = 19.sp
        )

        Text(
            text = stringResource(
                if (needed) {
                    R.string.weather_umbrella_needed
                } else {
                    R.string.weather_umbrella_not_needed
                }
            ),

            color = color,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold
        )
    }
}

// -------------------------------------------------------------
// Hourly weather summary
// -------------------------------------------------------------

@Composable
private fun WeatherPeriodsSummary(
    data: WeatherData
) {

    val seoulTimeZone = remember {
        TimeZone.getTimeZone("Asia/Seoul")
    }

    val currentHour = remember {
        mutableStateOf(
            Calendar.getInstance(seoulTimeZone)
                .get(Calendar.HOUR_OF_DAY)
        )
    }

    /*
     * 날씨를 다시 받아오지 않아도 현재 시각의
     * 시간대 카드가 계속 강조되도록 매분 갱신한다.
     */
    LaunchedEffect(Unit) {

        while (true) {

            val calendar =
                Calendar.getInstance(seoulTimeZone)

            currentHour.value =
                calendar.get(Calendar.HOUR_OF_DAY)

            val elapsedInMinute =
                calendar.get(Calendar.SECOND) * 1_000L +
                    calendar.get(
                        Calendar.MILLISECOND
                    )

            delay(60_000L - elapsedInMinute)
        }
    }

    fun periodModifier(hour: Int?): Modifier {

        val base = Modifier.width(92.dp)

        return if (hour == currentHour.value) {
            base.border(
                width = 1.dp,
                color = DeskColors.Green,
                shape = RoundedCornerShape(8.dp)
            )
        } else {
            base
        }
    }

    LazyRow(
        modifier = Modifier.fillMaxWidth(),

        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {

        if (data.periods.isNotEmpty()) {

            items(data.periods) { period ->

                WeatherPeriodItem(
                    modifier = periodModifier(period.hour),
                    period = period,
                    fallbackHour = period.hour
                )
            }

        } else {

            /*
             * 시간대별 예보를 받지 못한 경우에는
             * 기존 오전·오후·밤 예보를 보여준다.
             */
            val fallbackPeriods = listOf(
                data.morning to 9,
                data.afternoon to 15,
                data.evening to 21
            )

            items(fallbackPeriods) { entry ->

                WeatherPeriodItem(
                    modifier = periodModifier(
                        entry.first?.hour
                    ),
                    period = entry.first,
                    fallbackHour = entry.second
                )
            }
        }
    }
}

@Composable
private fun WeatherPeriodItem(
    modifier: Modifier = Modifier,
    period: WeatherPeriod?,
    fallbackHour: Int
) {

    val hour = period?.hour ?: fallbackHour

    val description = period?.let {
        todayWeatherDescription(it.weatherCode)
    }

    val emoji = if (
        period?.weatherCode == 0 &&
        (hour >= 18 || hour < 6)
    ) {
        "🌙"
    } else {
        description?.emoji ?: "—"
    }

    Column(
        modifier = modifier
            .background(
                color = DeskColors.SurfaceVariant,
                shape = RoundedCornerShape(8.dp)
            )
            .padding(
                horizontal = 6.dp,
                vertical = 12.dp
            ),

        horizontalAlignment = Alignment.CenterHorizontally,

        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {

        Text(
            text = stringResource(
                R.string.weather_hour_label,
                hour
            ),

            color = DeskColors.TextSecondary,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1
        )

        Text(
            text = emoji,
            fontSize = 30.sp,
            lineHeight = 36.sp
        )

        Text(
            text = if (period != null) {
                stringResource(
                    R.string.weather_temperature,
                    period.temperature
                )
            } else {
                stringResource(
                    R.string.weather_period_unavailable
                )
            },

            color = DeskColors.TextPrimary,
            fontSize = 19.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1
        )

        Text(
            text = if (description != null) {
                stringResource(description.label)
            } else {
                stringResource(
                    R.string.weather_period_unavailable
                )
            },

            color = DeskColors.TextSecondary,
            fontSize = 11.sp,
            maxLines = 1
        )

        Text(
            text = if (period != null) {
                stringResource(
                    R.string.weather_period_precipitation,
                    period.precipitationProbability
                )
            } else {
                stringResource(
                    R.string.weather_precipitation_unavailable
                )
            },

            color = if (
                period != null &&
                period.precipitationProbability >= 60
            ) {
                DeskColors.Yellow
            } else {
                DeskColors.Blue
            },

            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1
        )
    }
}

// -------------------------------------------------------------
// Time formatting
// -------------------------------------------------------------

private fun formatWeatherTime(
    timestamp: Long
): String {

    val formatter = SimpleDateFormat(
        "HH:mm",
        Locale.KOREA
    ).apply {

        timeZone = TimeZone.getTimeZone("Asia/Seoul")
    }

    return formatter.format(Date(timestamp))
}
