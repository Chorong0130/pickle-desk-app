package com.suin.pickledesk.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.Switch
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.suin.pickledesk.data.DeviceHardwareItem
import com.suin.pickledesk.data.DeviceSensorItem
import com.suin.pickledesk.data.NfcReaderState
import com.suin.pickledesk.data.NfcTagSnapshot
import com.suin.pickledesk.data.SensorReadState
import com.suin.pickledesk.data.SensorRepository
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.suin.pickledesk.R
import com.suin.pickledesk.data.DDayItem
import com.suin.pickledesk.data.DataSource
import com.suin.pickledesk.data.MoneyItem
import com.suin.pickledesk.data.MusicItem
import com.suin.pickledesk.data.NowPlaying
import com.suin.pickledesk.data.NowPlayingSource
import com.suin.pickledesk.data.PlaybackControl
import com.suin.pickledesk.data.ScheduleItem
import com.suin.pickledesk.data.StatusSnapshot
import java.text.ParsePosition
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

private val SeoulTimeZone: TimeZone
    get() = TimeZone.getTimeZone("Asia/Seoul")

private val KoreanLocale = Locale.KOREA

// ---------------------------------------------------------
// Date and time utilities
// ---------------------------------------------------------

fun formatDeskTime(
    timestamp: Long,
    pattern: String
): String {
    return SimpleDateFormat(
        pattern,
        KoreanLocale
    ).apply {
        timeZone = SeoulTimeZone
    }.format(Date(timestamp))
}

fun calculateDDay(
    date: String,
    now: Long
): Long? {
    if (!date.matches(
            Regex("\\d{4}-\\d{2}-\\d{2}")
        )
    ) {
        return null
    }

    return try {
        val utc = TimeZone.getTimeZone("UTC")

        val formatter = SimpleDateFormat(
            "yyyy-MM-dd",
            Locale.US
        ).apply {
            timeZone = utc
            isLenient = false
        }

        val position = ParsePosition(0)

        val targetDate = formatter.parse(
            date,
            position
        ) ?: return null

        if (position.index != date.length) {
            return null
        }

        val localToday = Calendar.getInstance(
            SeoulTimeZone
        ).apply {
            timeInMillis = now
        }

        val todayUtc = Calendar.getInstance(utc).apply {
            clear()

            set(
                localToday.get(Calendar.YEAR),
                localToday.get(Calendar.MONTH),
                localToday.get(Calendar.DAY_OF_MONTH),
                0,
                0,
                0
            )
        }

        val difference =
            targetDate.time - todayUtc.timeInMillis

        difference / 86_400_000L

    } catch (e: Exception) {
        null
    }
}

@Composable
private fun dDayText(days: Long?): String {
    return when {
        days == null ->
            stringResource(R.string.dday_unknown)

        days == 0L ->
            stringResource(R.string.dday_today)

        days > 0L ->
            stringResource(
                R.string.dday_future,
                days
            )

        else ->
            stringResource(
                R.string.dday_past,
                -days
            )
    }
}

@Composable
fun lastRefreshText(
    snapshot: StatusSnapshot
): String {
    if (snapshot.fetchedAt <= 0L) {
        return stringResource(R.string.refresh_never)
    }

    return formatDeskTime(
        snapshot.fetchedAt,
        "MM/dd HH:mm:ss"
    )
}

// ---------------------------------------------------------
// Shared UI
// ---------------------------------------------------------

@Composable
fun StatusBadge(
    text: String,
    color: Color,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(6.dp))
            .background(color.copy(alpha = 0.12f))
            .border(
                width = 1.dp,
                color = color.copy(alpha = 0.35f),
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
            fontWeight = FontWeight.Bold,
            maxLines = 1
        )
    }
}

@Composable
fun DeskCard(
    title: String,
    modifier: Modifier = Modifier,
    trailing: @Composable (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    Card(
        modifier = modifier
            .fillMaxWidth()
            .border(
                width = 1.dp,
                color = DeskColors.Border,
                shape = RoundedCornerShape(12.dp)
            ),
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(
            containerColor = DeskColors.Surface
        )
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = title,
                    color = DeskColors.TextPrimary,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )

                if (trailing != null) {
                    trailing()
                }
            }

            content()
        }
    }
}

@Composable
private fun EmptyState(
    @StringRes message: Int = R.string.empty_data
) {
    Text(
        text = stringResource(message),
        color = DeskColors.TextSecondary,
        fontSize = 13.sp,
        modifier = Modifier.padding(vertical = 8.dp)
    )
}

@Composable
private fun DeskDivider() {
    HorizontalDivider(
        color = DeskColors.Border,
        thickness = 1.dp
    )
}

// ---------------------------------------------------------
// Hero
// ---------------------------------------------------------

@Composable
fun PulseDot(
    modifier: Modifier = Modifier
) {
    val transition = rememberInfiniteTransition(
        label = "status-pulse"
    )

    val scale by transition.animateFloat(
        initialValue = 0.85f,
        targetValue = 1.5f,
        animationSpec = infiniteRepeatable(
            animation = tween(1100),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulse-scale"
    )

    val alpha by transition.animateFloat(
        initialValue = 0.6f,
        targetValue = 0.15f,
        animationSpec = infiniteRepeatable(
            animation = tween(1100),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulse-alpha"
    )

    Box(
        modifier = modifier.size(20.dp),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .size(12.dp)
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                    this.alpha = alpha
                }
                .background(
                    DeskColors.Green,
                    CircleShape
                )
        )

        Box(
            modifier = Modifier
                .size(8.dp)
                .background(
                    DeskColors.Green,
                    CircleShape
                )
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HeroSection(
    now: Long,
    snapshot: StatusSnapshot,
    refreshing: Boolean,
    onSettingsClick: () -> Unit
) {
    val sourceColor = when (snapshot.source) {
        DataSource.REMOTE -> DeskColors.Green
        DataSource.CACHE -> DeskColors.Yellow
        DataSource.BUILT_IN -> DeskColors.TextSecondary
    }

    val sourceText = when (snapshot.source) {
        DataSource.REMOTE ->
            stringResource(R.string.source_remote)

        DataSource.CACHE ->
            stringResource(R.string.source_cache)

        DataSource.BUILT_IN ->
            stringResource(R.string.source_builtin)
    }

    val hourMinute = formatDeskTime(now, "HH:mm")
    val seconds = ":" + formatDeskTime(now, "ss")
    val dateText = formatDeskTime(now, "yyyy년 M월 d일 EEEE")

    val heroStatus = snapshot.data.heroStatus.ifBlank {
        stringResource(R.string.default_hero_status)
    }

    val published = snapshot.data.updatedLabel.ifBlank {
        snapshot.data.updatedAt
    }

    val textMeasurer = rememberTextMeasurer()

    val clockBaseStyle = LocalTextStyle.current.copy(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Bold,
        letterSpacing = 1.sp
    )

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = stringResource(R.string.hero_brand),
                fontSize = 12.sp,
                letterSpacing = 2.sp,
                fontWeight = FontWeight.Bold,
                color = DeskColors.TextSecondary,
                modifier = Modifier.weight(1f)
            )

            if (refreshing) {
                StatusBadge(
                    text = stringResource(R.string.refreshing),
                    color = DeskColors.Blue
                )
            }

            IconButton(
                onClick = onSettingsClick
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_settings),
                    contentDescription = stringResource(R.string.settings),
                    tint = DeskColors.TextSecondary,
                    modifier = Modifier.size(24.dp)
                )
            }
        }

        BoxWithConstraints(
            modifier = Modifier.fillMaxWidth()
        ) {
            val baseHourSize = if (maxWidth < 340.dp) {
                52f
            } else {
                56f
            }

            val baseSecondSize = 32f

            var scale = 1f

            var hourStyle = clockBaseStyle.copy(
                fontSize = baseHourSize.sp,
                lineHeight = (baseHourSize + 6f).sp
            )

            var secondStyle = clockBaseStyle.copy(
                fontSize = baseSecondSize.sp,
                lineHeight = (baseSecondSize + 6f).sp
            )

            if (constraints.hasBoundedWidth && constraints.maxWidth > 0) {
                val availableWidth = constraints.maxWidth

                while (scale > 0.05f) {
                    val hourWidth = textMeasurer.measure(
                        text = hourMinute,
                        style = hourStyle,
                        maxLines = 1,
                        softWrap = false
                    ).size.width

                    val secondWidth = textMeasurer.measure(
                        text = seconds,
                        style = secondStyle,
                        maxLines = 1,
                        softWrap = false
                    ).size.width

                    val totalWidth = hourWidth + secondWidth

                    if (totalWidth <= availableWidth) {
                        break
                    }

                    scale *= (
                        availableWidth.toFloat() / totalWidth.toFloat()
                        ).coerceIn(0.1f, 0.95f)

                    hourStyle = clockBaseStyle.copy(
                        fontSize = (baseHourSize * scale).sp,
                        lineHeight = ((baseHourSize + 6f) * scale).sp,
                        letterSpacing = scale.sp
                    )

                    secondStyle = clockBaseStyle.copy(
                        fontSize = (baseSecondSize * scale).sp,
                        lineHeight = ((baseSecondSize + 6f) * scale).sp,
                        letterSpacing = scale.sp
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Bottom
            ) {
                Text(
                    text = hourMinute,
                    modifier = Modifier.alignByBaseline(),
                    color = DeskColors.TextPrimary,
                    style = hourStyle,
                    maxLines = 1,
                    softWrap = false
                )

                Text(
                    text = seconds,
                    modifier = Modifier.alignByBaseline(),
                    color = DeskColors.Green,
                    style = secondStyle,
                    maxLines = 1,
                    softWrap = false
                )
            }
        }

        Text(
            text = dateText,
            fontSize = 17.sp,
            color = DeskColors.TextSecondary,
            modifier = Modifier.fillMaxWidth()
        )

        Spacer(
            modifier = Modifier.height(4.dp)
        )

        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                PulseDot()

                Text(
                    text = heroStatus,
                    color = DeskColors.Green,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                    softWrap = true
                )
            }

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = stringResource(
                        R.string.last_refresh_format,
                        lastRefreshText(snapshot)
                    ),
                    color = DeskColors.TextSecondary,
                    fontSize = 12.sp,
                    modifier = Modifier.align(Alignment.CenterVertically),
                    softWrap = true
                )

                StatusBadge(
                    text = sourceText,
                    color = sourceColor
                )
            }

            if (published.isNotBlank()) {
                Text(
                    text = stringResource(
                        R.string.published_format,
                        published
                    ),
                    color = DeskColors.TextSecondary,
                    fontSize = 11.sp,
                    modifier = Modifier.fillMaxWidth(),
                    softWrap = true
                )
            }
        }
    }
}

// ---------------------------------------------------------
// D-Day
// ---------------------------------------------------------

@Composable
fun DDaySection(
    items: List<DDayItem>,
    now: Long
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        repeat(4) { index ->
            val item = items.getOrNull(index)

            val days = item?.let {
                calculateDDay(it.date, now)
            }

            val accent = when {
                days == null ->
                    DeskColors.TextSecondary

                days < 0L ->
                    DeskColors.TextSecondary

                days == 0L ->
                    DeskColors.Red

                days <= 7L ->
                    DeskColors.Yellow

                else ->
                    DeskColors.Blue
            }

            Card(
                modifier = Modifier
                    .weight(1f)
                    .border(
                        width = 1.dp,
                        color = DeskColors.Border,
                        shape = RoundedCornerShape(10.dp)
                    ),
                shape = RoundedCornerShape(10.dp),
                colors = CardDefaults.cardColors(
                    containerColor = DeskColors.Surface
                )
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Text(
                        text = item?.label?.ifBlank {
                            stringResource(
                                R.string.dday_unregistered
                            )
                        } ?: stringResource(
                            R.string.dday_unregistered
                        ),
                        color = DeskColors.TextSecondary,
                        fontSize = 13.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )

                    Text(
                        text = dDayText(days),
                        color = accent,
                        fontSize = 30.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1
                    )

                    Text(
                        text = item?.sub?.ifBlank {
                            item.date
                        } ?: stringResource(
                            R.string.dday_no_date
                        ),
                        color = DeskColors.TextSecondary,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

// ---------------------------------------------------------
// Music
// ---------------------------------------------------------

/**
 * Displays the music section using the original public API.
 *
 * Preserves compatibility with existing callers that do not
 * provide playback control callbacks.
 */
@Composable
fun MusicSection(
    items: List<MusicItem>,
    nowPlaying: NowPlaying?,
    onMusicClick: (MusicItem) -> Unit,
    onNowPlayingClick: (NowPlaying) -> Unit,
    onSpotifyClick: () -> Unit
) {
    MusicSection(
        items = items,
        nowPlaying = nowPlaying,
        onMusicClick = onMusicClick,
        onNowPlayingClick = onNowPlayingClick,
        onSpotifyClick = onSpotifyClick,
        playbackControlEnabled = false,
        onPlaybackControl = { _, _ -> }
    )
}

/**
 * Displays the current track and registered favorite tracks.
 *
 * Playback commands are forwarded to DashboardScreen,
 * which selects the appropriate playback repository.
 */
@Composable
fun MusicSection(
    items: List<MusicItem>,
    nowPlaying: NowPlaying?,
    onMusicClick: (MusicItem) -> Unit,
    onNowPlayingClick: (NowPlaying) -> Unit,
    onSpotifyClick: () -> Unit,
    playbackControlEnabled: Boolean,
    onPlaybackControl: (
        NowPlaying,
        PlaybackControl
    ) -> Unit
) {
    DeskCard(
        title = stringResource(
            R.string.music_title
        )
    ) {
        NowPlayingCard(
            nowPlaying = nowPlaying,

            controlsEnabled = playbackControlEnabled,

            onClick = {
                nowPlaying?.let(
                    onNowPlayingClick
                )
            },

            onPlaybackControl = { control ->
                nowPlaying?.let { item ->
                    onPlaybackControl(
                        item,
                        control
                    )
                }
            }
        )

        DeskDivider()

        repeat(2) { index ->
            val item = items.getOrNull(index)

            if (item != null) {
                MusicCard(
                    item = item,
                    onClick = {
                        onMusicClick(item)
                    }
                )
            } else {
                MusicCard(
                    item = MusicItem(
                        title = stringResource(
                            R.string.music_unregistered
                        ),
                        artist = stringResource(
                            R.string.empty_data
                        ),
                        cover = if (index == 0) {
                            "cover_1"
                        } else {
                            "cover_2"
                        }
                    ),
                    enabled = false,
                    onClick = {}
                )
            }
        }

        OutlinedButton(
            onClick = onSpotifyClick,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                text = stringResource(
                    R.string.spotify_open
                ),
                color = DeskColors.Green,
                fontSize = 13.sp
            )
        }
    }
}

/**
 * Displays the current track and playback controls.
 *
 * The artwork and track information open Spotify.
 * Playback buttons dispatch independent control commands.
 *
 * Uses a compact artwork size on narrow screens to keep
 * all three playback buttons visible.
 */
@Composable
private fun NowPlayingCard(
    nowPlaying: NowPlaying?,
    onClick: () -> Unit,
    controlsEnabled: Boolean,
    onPlaybackControl: (PlaybackControl) -> Unit
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(
            8.dp
        )
    ) {

        // -------------------------------------------------
        // Now playing header and source badges
        // -------------------------------------------------

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(
                6.dp
            )
        ) {
            Text(
                text = stringResource(
                    R.string.now_playing_title
                ),
                color = DeskColors.TextSecondary,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )

            if (nowPlaying != null) {
                StatusBadge(
                    text = if (
                        nowPlaying.source ==
                        NowPlayingSource.LOCAL
                    ) {
                        stringResource(
                            R.string.now_playing_badge_local
                        )
                    } else {
                        stringResource(
                            R.string.now_playing_badge_spotify
                        )
                    },
                    color = if (
                        nowPlaying.source ==
                        NowPlayingSource.LOCAL
                    ) {
                        DeskColors.Green
                    } else {
                        DeskColors.Blue
                    }
                )

                StatusBadge(
                    text = stringResource(
                        when {
                            nowPlaying.isPlaying ->
                                R.string.now_playing_state_playing

                            nowPlaying.source ==
                                NowPlayingSource.SPOTIFY ->
                                R.string.now_playing_state_recent

                            else ->
                                R.string.now_playing_state_paused
                        }
                    ),
                    color = if (nowPlaying.isPlaying) {
                        DeskColors.Green
                    } else {
                        DeskColors.TextSecondary
                    }
                )
            }
        }

        // -------------------------------------------------
        // Empty state
        // -------------------------------------------------

        if (nowPlaying == null) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement =
                    Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = stringResource(
                        R.string.now_playing_empty
                    ),
                    color = DeskColors.TextPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium
                )

                Text(
                    text = stringResource(
                        R.string.now_playing_empty_hint
                    ),
                    color = DeskColors.TextSecondary,
                    fontSize = 11.sp
                )
            }

            return@Column
        }

        // -------------------------------------------------
        // Track information and playback controls
        // -------------------------------------------------

        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .background(
                    DeskColors.SurfaceVariant
                )
                .padding(8.dp)
        ) {
            val compact = maxWidth < 340.dp

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement =
                    Arrangement.spacedBy(4.dp),
                verticalAlignment =
                    Alignment.CenterVertically
            ) {

                // Track area: opens Spotify.
                // Playback buttons are outside this clickable area.
                NowPlayingTrackInfo(
                    nowPlaying = nowPlaying,
                    compact = compact,
                    onClick = onClick,
                    modifier = Modifier.weight(1f)
                )

                // Previous / Play-Pause / Next.
                NowPlayingControls(
                    isPlaying = nowPlaying.isPlaying,
                    enabled = controlsEnabled,
                    onPlaybackControl =
                        onPlaybackControl
                )
            }
        }
    }
}

/**
 * Displays clickable album artwork and track metadata.
 *
 * Reduces artwork and font sizes on narrow screens.
 * Long track titles are truncated using ellipsis.
 */
@Composable
private fun NowPlayingTrackInfo(
    nowPlaying: NowPlaying,
    compact: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val artworkSize = if (compact) {
        40.dp
    } else {
        58.dp
    }

    val artwork = nowPlaying.artwork

    Row(
        modifier = modifier
            .clip(RoundedCornerShape(6.dp))
            .clickable(
                role = Role.Button,
                onClickLabel = stringResource(
                    R.string.spotify_open
                ),
                onClick = onClick
            ),
        horizontalArrangement =
            Arrangement.spacedBy(
                if (compact) 6.dp else 10.dp
            ),
        verticalAlignment =
            Alignment.CenterVertically
    ) {
        if (artwork != null) {
            Image(
                bitmap = artwork.asImageBitmap(),
                contentDescription = stringResource(
                    R.string.now_playing_cover
                ),
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(artworkSize)
                    .clip(
                        RoundedCornerShape(6.dp)
                    )
            )
        } else {
            Box(
                modifier = Modifier
                    .size(artworkSize)
                    .clip(
                        RoundedCornerShape(6.dp)
                    )
                    .background(
                        DeskColors.Surface
                    ),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = stringResource(
                        R.string.now_playing_placeholder
                    ),
                    color = DeskColors.TextSecondary,
                    fontSize = if (compact) {
                        18.sp
                    } else {
                        22.sp
                    }
                )
            }
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement =
                Arrangement.spacedBy(3.dp)
        ) {
            Text(
                text = nowPlaying.title,
                fontSize = if (compact) {
                    13.sp
                } else {
                    16.sp
                },
                fontWeight = FontWeight.Bold,
                color = DeskColors.TextPrimary,
                maxLines = if (compact) 2 else 1,
                overflow = TextOverflow.Ellipsis
            )

            Text(
                text = nowPlaying.artist.ifBlank {
                    stringResource(
                        R.string.now_playing_no_artist
                    )
                },
                color = DeskColors.TextSecondary,
                fontSize = if (compact) {
                    11.sp
                } else {
                    13.sp
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )

            if (
                !compact &&
                nowPlaying.album.isNotBlank()
            ) {
                Text(
                    text = nowPlaying.album,
                    color = DeskColors.TextSecondary,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

/**
 * Displays three independent playback buttons.
 *
 * Each button reserves a 48dp touch target.
 * Buttons are disabled while a command is in progress.
 */
@Composable
private fun NowPlayingControls(
    isPlaying: Boolean,
    enabled: Boolean,
    onPlaybackControl: (PlaybackControl) -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(
            0.dp
        )
    ) {

        // Previous track.
        PlaybackIconButton(
            iconRes = R.drawable.ic_media_previous,
            descriptionRes =
                R.string.playback_previous,
            enabled = enabled,
            highlighted = false,
            onClick = {
                onPlaybackControl(
                    PlaybackControl.PREVIOUS
                )
            }
        )

        // Play or pause.
        PlaybackIconButton(
            iconRes = if (isPlaying) {
                R.drawable.ic_media_pause
            } else {
                R.drawable.ic_media_play
            },
            descriptionRes = if (isPlaying) {
                R.string.playback_pause
            } else {
                R.string.playback_play
            },
            enabled = enabled,
            highlighted = true,
            onClick = {
                onPlaybackControl(
                    PlaybackControl.TOGGLE
                )
            }
        )

        // Next track.
        PlaybackIconButton(
            iconRes = R.drawable.ic_media_next,
            descriptionRes =
                R.string.playback_next,
            enabled = enabled,
            highlighted = false,
            onClick = {
                onPlaybackControl(
                    PlaybackControl.NEXT
                )
            }
        )
    }
}

/**
 * Displays an accessible playback button using a local
 * VectorDrawable resource.
 *
 * Does not require material-icons-extended.
 */
@Composable
private fun PlaybackIconButton(
    iconRes: Int,
    @StringRes descriptionRes: Int,
    enabled: Boolean,
    highlighted: Boolean,
    onClick: () -> Unit
) {
    val iconColor = when {
        !enabled ->
            DeskColors.TextSecondary.copy(
                alpha = 0.38f
            )

        highlighted ->
            DeskColors.Green

        else ->
            DeskColors.TextPrimary
    }

    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.size(48.dp)
    ) {
        Box(
            modifier = Modifier
                .size(
                    if (highlighted) {
                        36.dp
                    } else {
                        32.dp
                    }
                )
                .background(
                    color = if (highlighted) {
                        DeskColors.Green.copy(
                            alpha = if (enabled) {
                                0.15f
                            } else {
                                0.05f
                            }
                        )
                    } else {
                        Color.Transparent
                    },
                    shape = CircleShape
                ),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                painter = painterResource(
                    id = iconRes
                ),
                contentDescription =
                    stringResource(
                        descriptionRes
                    ),
                tint = iconColor,
                modifier = Modifier.size(
                    if (highlighted) {
                        24.dp
                    } else {
                        22.dp
                    }
                )
            )
        }
    }
}

@Composable
private fun MusicCard(
    item: MusicItem,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    val coverRes = when (item.cover) {
        "cover_2" -> R.drawable.cover_2
        else -> R.drawable.cover_1
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(DeskColors.SurfaceVariant)
            .clickable(
                enabled = enabled,
                role = Role.Button,
                onClick = onClick
            )
            .padding(8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Image(
            painter = painterResource(coverRes),
            contentDescription = stringResource(
                R.string.music_cover
            ),
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .size(58.dp)
                .clip(RoundedCornerShape(6.dp))
        )

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = item.title.ifBlank {
                    stringResource(
                        R.string.music_unregistered
                    )
                },
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
                color = DeskColors.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )

            Text(
                text = item.artist,
                color = DeskColors.TextSecondary,
                fontSize = 13.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        if (enabled) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .background(
                        DeskColors.Green.copy(alpha = 0.15f),
                        CircleShape
                    ),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "▶",
                    color = DeskColors.Green,
                    fontSize = 15.sp
                )
            }
        }
    }
}

fun openSpotify(
    context: Context,
    url: String
) {
    val uri = Uri.parse(url)

    val validUrl =
        uri.scheme.equals("https", ignoreCase = true) &&
            uri.host.equals(
                "open.spotify.com",
                ignoreCase = true
            )

    if (!validUrl) {
        Toast.makeText(
            context,
            R.string.spotify_invalid_url,
            Toast.LENGTH_SHORT
        ).show()

        return
    }

    try {
        val spotifyIntent = Intent(
            Intent.ACTION_VIEW,
            uri
        ).apply {
            setPackage("com.spotify.music")

            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK
            )
        }

        context.startActivity(spotifyIntent)

    } catch (e: ActivityNotFoundException) {
        openSpotifyBrowser(context, uri)

    } catch (e: SecurityException) {
        openSpotifyBrowser(context, uri)
    }
}

private fun openSpotifyBrowser(
    context: Context,
    uri: Uri
) {
    try {
        val browserIntent = Intent(
            Intent.ACTION_VIEW,
            uri
        ).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK
            )
        }

        context.startActivity(browserIntent)

    } catch (e: ActivityNotFoundException) {
        Toast.makeText(
            context,
            R.string.spotify_no_handler,
            Toast.LENGTH_LONG
        ).show()

    } catch (e: SecurityException) {
        Toast.makeText(
            context,
            R.string.spotify_no_handler,
            Toast.LENGTH_LONG
        ).show()
    }
}

// ---------------------------------------------------------
// Device sensors and hardware
// ---------------------------------------------------------

/**
 * Displays the sensors and hardware exposed by Android.
 *
 * Sensor state is collected in this composable so that
 * sensor updates do not unnecessarily recompose the
 * entire dashboard.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DeviceSensorsSection(
    repository: SensorRepository,
    onRequestPermissions: () -> Unit
) {
    val snapshot by repository.state
        .collectAsStateWithLifecycle()

    DeskCard(
        title = stringResource(
            R.string.sensor_section_title
        ),

        trailing = {
            if (snapshot.inventoryAvailable) {
                StatusBadge(
                    text = stringResource(
                        R.string.sensor_count,
                        snapshot.sensors.size
                    ),
                    color = if (
                        snapshot.sensors.isEmpty()
                    ) {
                        DeskColors.TextSecondary
                    } else {
                        DeskColors.Green
                    }
                )
            }
        }
    ) {

        Text(
            text = stringResource(
                R.string.sensor_section_description
            ),
            color = DeskColors.TextSecondary,
            fontSize = 12.sp
        )

        // -------------------------------------------------
        // Runtime sensor permissions
        // -------------------------------------------------

        if (
            snapshot.missingPermissions.isNotEmpty()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(
                        RoundedCornerShape(8.dp)
                    )
                    .background(
                        DeskColors.Yellow.copy(
                            alpha = 0.08f
                        )
                    )
                    .padding(10.dp),

                verticalArrangement =
                    Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = stringResource(
                        R.string.sensor_permission_hint
                    ),
                    color = DeskColors.Yellow,
                    fontSize = 12.sp
                )

                OutlinedButton(
                    onClick =
                        onRequestPermissions,

                    modifier =
                        Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = stringResource(
                            R.string.sensor_permission_request
                        ),
                        fontSize = 12.sp,
                        color = DeskColors.Yellow
                    )
                }
            }
        }

        // -------------------------------------------------
        // Detected sensors
        // -------------------------------------------------

        Text(
            text = stringResource(
                R.string.sensor_detected_title
            ),
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold,
            color = DeskColors.TextPrimary
        )

        when {
            !snapshot.inventoryAvailable -> {
                Text(
                    text = stringResource(
                        R.string.sensor_inventory_error
                    ),
                    color = DeskColors.Yellow,
                    fontSize = 12.sp
                )
            }

            snapshot.sensors.isEmpty() -> {
                Text(
                    text = stringResource(
                        R.string.sensor_empty
                    ),
                    color = DeskColors.TextSecondary,
                    fontSize = 13.sp
                )
            }

            else -> {
                snapshot.sensors.forEach { sensor ->
                    androidx.compose.runtime.key(
                        sensor.key
                    ) {
                        DeskSensorRow(
                            item = sensor,

                            onEnabledChange = {
                                enabled ->

                                repository.setEnabled(
                                    key = sensor.key,
                                    enabled = enabled
                                )
                            }
                        )
                    }
                }
            }
        }

        // -------------------------------------------------
        // Common unsupported sensors
        // -------------------------------------------------

        if (
            snapshot.missingSensorLabels.isNotEmpty()
        ) {
            DeskDivider()

            Text(
                text = stringResource(
                    R.string.sensor_unsupported_title
                ),
                color = DeskColors.TextPrimary,
                fontWeight = FontWeight.Bold,
                fontSize = 13.sp
            )

            FlowRow(
                modifier =
                    Modifier.fillMaxWidth(),

                horizontalArrangement =
                    Arrangement.spacedBy(6.dp),

                verticalArrangement =
                    Arrangement.spacedBy(6.dp)
            ) {
                snapshot.missingSensorLabels
                    .forEach { labelRes ->

                        DeskHardwareBadge(
                            label = stringResource(
                                labelRes
                            ),

                            supported = false
                        )
                    }
            }
        }

        // -------------------------------------------------
        // Hardware capability detection
        // -------------------------------------------------

        DeskDivider()

        Text(
            text = stringResource(
                R.string.hardware_title
            ),
            color = DeskColors.TextPrimary,
            fontWeight = FontWeight.Bold,
            fontSize = 13.sp
        )

        Text(
            text = stringResource(
                R.string.hardware_description
            ),
            color = DeskColors.TextSecondary,
            fontSize = 11.sp
        )

        FlowRow(
            modifier =
                Modifier.fillMaxWidth(),

            horizontalArrangement =
                Arrangement.spacedBy(6.dp),

            verticalArrangement =
                Arrangement.spacedBy(6.dp)
        ) {
            snapshot.hardware.forEach { hardware ->
                DeskHardwareItem(
                    item = hardware
                )
            }
        }

        // -------------------------------------------------
        // NFC reader
        // -------------------------------------------------

        DeskDivider()

        DeskNfcPanel(
            state = snapshot.nfcState,
            tag = snapshot.lastNfcTag
        )
    }
}

/**
 * Displays a sensor's identity, measurement,
 * registration state and utilization toggle.
 */
@Composable
private fun DeskSensorRow(
    item: DeviceSensorItem,
    onEnabledChange: (Boolean) -> Unit
) {
    val statusColor = when (
        item.readState
    ) {
        SensorReadState.LIVE ->
            DeskColors.Green

        SensorReadState.WAITING ->
            DeskColors.Blue

        SensorReadState.PERMISSION_REQUIRED ->
            DeskColors.Yellow

        SensorReadState.UNAVAILABLE,
        SensorReadState.STOPPED ->
            DeskColors.TextSecondary
    }

    val statusRes = when (
        item.readState
    ) {
        SensorReadState.LIVE ->
            R.string.sensor_state_live

        SensorReadState.WAITING ->
            R.string.sensor_state_waiting

        SensorReadState.PERMISSION_REQUIRED ->
            R.string.sensor_state_permission

        SensorReadState.UNAVAILABLE ->
            R.string.sensor_state_unavailable

        SensorReadState.STOPPED ->
            R.string.sensor_state_stopped
    }

    val switchDescription =
        stringResource(
            R.string.sensor_utilization_description,
            item.name
        )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(
                RoundedCornerShape(8.dp)
            )
            .background(
                DeskColors.SurfaceVariant
            )
            .border(
                width = 1.dp,
                color = DeskColors.Border,
                shape =
                    RoundedCornerShape(8.dp)
            )
            .padding(10.dp),

        verticalArrangement =
            Arrangement.spacedBy(6.dp)
    ) {

        // Sensor name, vendor and utilization toggle.
        Row(
            modifier =
                Modifier.fillMaxWidth(),

            verticalAlignment =
                Alignment.CenterVertically,

            horizontalArrangement =
                Arrangement.spacedBy(8.dp)
        ) {
            Column(
                modifier =
                    Modifier.weight(1f),

                verticalArrangement =
                    Arrangement.spacedBy(3.dp)
            ) {
                Text(
                    text = item.name.ifBlank {
                        stringResource(
                            R.string.sensor_unknown_name
                        )
                    },
                    color = DeskColors.TextPrimary,
                    fontSize = 14.sp,
                    fontWeight =
                        FontWeight.SemiBold,
                    maxLines = 2,
                    overflow =
                        TextOverflow.Ellipsis
                )

                Text(
                    text = stringResource(
                        R.string.sensor_vendor,
                        item.vendor.ifBlank {
                            stringResource(
                                R.string.value_unknown
                            )
                        }
                    ),
                    color =
                        DeskColors.TextSecondary,
                    fontSize = 11.sp
                )

                StatusBadge(
                    text = stringResource(
                        statusRes
                    ),
                    color = statusColor
                )
            }

            Column(
                horizontalAlignment =
                    Alignment.CenterHorizontally
            ) {
                Text(
                    text = stringResource(
                        R.string.sensor_utilization
                    ),
                    color =
                        DeskColors.TextSecondary,
                    fontSize = 11.sp
                )

                Switch(
                    checked =
                        item.enabled,

                    onCheckedChange =
                        onEnabledChange,

                    modifier =
                        Modifier.semantics {
                            contentDescription =
                                switchDescription
                        }
                )
            }
        }

        HorizontalDivider(
            color = DeskColors.Border
        )

        // Current measurement.
        Text(
            text = stringResource(
                R.string.sensor_current_value
            ),
            color =
                DeskColors.TextSecondary,
            fontSize = 11.sp
        )

        Text(
            text = item.valueText
                ?: stringResource(
                    R.string.sensor_no_reading
                ),

            color = if (
                item.readState ==
                SensorReadState.LIVE
            ) {
                DeskColors.Green
            } else {
                DeskColors.TextSecondary
            },

            fontSize = 14.sp,

            fontWeight =
                FontWeight.Medium,

            fontFamily =
                FontFamily.Monospace
        )

        // Android sensor type.
        Text(
            text = stringResource(
                R.string.sensor_metadata_type,

                item.type,

                item.stringType.ifBlank {
                    stringResource(
                        R.string.value_unknown
                    )
                }
            ),

            color =
                DeskColors.TextSecondary,

            fontSize = 10.sp
        )

        // Maximum range, resolution and estimated power.
        Text(
            text = stringResource(
                R.string.sensor_metadata_details,

                item.maximumRange,

                item.resolution,

                item.power
            ),

            color =
                DeskColors.TextSecondary,

            fontSize = 10.sp
        )

        // Utilization status.
        Text(
            text = item.usageDescription,

            color = if (item.enabled) {
                DeskColors.Blue
            } else {
                DeskColors.TextSecondary
            },

            fontSize = 11.sp,

            modifier = Modifier
                .fillMaxWidth()
                .clip(
                    RoundedCornerShape(6.dp)
                )
                .background(
                    DeskColors.Surface
                )
                .padding(8.dp)
        )
    }
}

/**
 * Converts a hardware model into a capability badge.
 */
@Composable
private fun DeskHardwareItem(
    item: DeviceHardwareItem
) {
    DeskHardwareBadge(
        label = stringResource(
            item.labelRes
        ),

        supported =
            item.supported
    )
}

/**
 * Displays hardware support with a compact status badge.
 */
@Composable
private fun DeskHardwareBadge(
    label: String,
    supported: Boolean?
) {
    val statusRes = when (
        supported
    ) {
        true ->
            R.string.hardware_supported

        false ->
            R.string.hardware_unsupported

        null ->
            R.string.hardware_unknown
    }

    val status = stringResource(
        statusRes
    )

    StatusBadge(
        text = stringResource(
            R.string.hardware_badge_format,
            label,
            status
        ),

        color = when (
            supported
        ) {
            true ->
                DeskColors.Green

            false ->
                DeskColors.TextSecondary

            null ->
                DeskColors.Yellow
        }
    )
}

/**
 * Displays NFC availability and the last scanned tag.
 *
 * NDEF contents are displayed as plain text.
 * No URI is opened automatically.
 */
@Composable
private fun DeskNfcPanel(
    state: NfcReaderState,
    tag: NfcTagSnapshot?
) {
    val statusRes = when (state) {

        NfcReaderState.UNSUPPORTED ->
            R.string.nfc_state_unsupported

        NfcReaderState.DISABLED ->
            R.string.nfc_state_disabled

        NfcReaderState.INACTIVE ->
            R.string.nfc_state_inactive

        NfcReaderState.READY ->
            R.string.nfc_state_ready

        NfcReaderState.ERROR ->
            R.string.nfc_state_error
    }

    val statusColor = when (state) {

        NfcReaderState.READY ->
            DeskColors.Green

        NfcReaderState.ERROR,
        NfcReaderState.DISABLED ->
            DeskColors.Yellow

        else ->
            DeskColors.TextSecondary
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(
                RoundedCornerShape(8.dp)
            )
            .background(
                DeskColors.SurfaceVariant
            )
            .padding(10.dp),

        verticalArrangement =
            Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier =
                Modifier.fillMaxWidth(),

            verticalAlignment =
                Alignment.CenterVertically,

            horizontalArrangement =
                Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = stringResource(
                    R.string.nfc_title
                ),

                color =
                    DeskColors.TextPrimary,

                fontWeight =
                    FontWeight.Bold,

                fontSize = 14.sp,

                modifier =
                    Modifier.weight(1f)
            )

            StatusBadge(
                text = stringResource(
                    statusRes
                ),

                color =
                    statusColor
            )
        }

        val descriptionRes = when (
            state
        ) {
            NfcReaderState.READY ->
                R.string.nfc_scan_hint

            NfcReaderState.DISABLED ->
                R.string.nfc_enable_hint

            NfcReaderState.UNSUPPORTED ->
                R.string.nfc_unsupported_hint

            NfcReaderState.ERROR ->
                R.string.nfc_error_hint

            NfcReaderState.INACTIVE ->
                R.string.nfc_inactive_hint
        }

        Text(
            text = stringResource(
                descriptionRes
            ),

            fontSize = 12.sp,

            color =
                DeskColors.TextSecondary
        )

        if (tag == null) {
            if (
                state == NfcReaderState.READY
            ) {
                Text(
                    text = stringResource(
                        R.string.nfc_waiting_tag
                    ),

                    color =
                        DeskColors.TextSecondary,

                    fontSize = 11.sp
                )
            }
        } else {
            DeskDivider()

            Text(
                text = stringResource(
                    R.string.nfc_last_tag
                ),
                color =
                    DeskColors.TextPrimary,
                fontSize = 12.sp,
                fontWeight =
                    FontWeight.Bold
            )

            Text(
                text = stringResource(
                    R.string.nfc_tag_id
                ),

                color =
                    DeskColors.TextSecondary,

                fontSize = 11.sp
            )

            Text(
                text = tag.id.ifBlank {
                    stringResource(
                        R.string.value_unknown
                    )
                },

                color =
                    DeskColors.Green,

                fontWeight =
                    FontWeight.SemiBold,

                fontFamily =
                    FontFamily.Monospace,

                fontSize = 15.sp
            )

            Text(
                text = stringResource(
                    R.string.nfc_tag_technologies,

                    tag.technologies
                        .joinToString(", ")
                        .ifBlank {
                            stringResource(
                                R.string.value_unknown
                            )
                        }
                ),

                color =
                    DeskColors.TextSecondary,

                fontSize = 11.sp
            )

            Text(
                text = stringResource(
                    R.string.nfc_tag_scanned_at,

                    formatDeskTime(
                        tag.scannedAt,
                        "MM/dd HH:mm:ss"
                    )
                ),

                color =
                    DeskColors.TextSecondary,

                fontSize = 11.sp
            )

            HorizontalDivider(
                color = DeskColors.Border
            )

            Text(
                text = stringResource(
                    R.string.nfc_ndef_title
                ),

                fontSize = 12.sp,

                fontWeight =
                    FontWeight.Bold,

                color =
                    DeskColors.TextPrimary
            )

            tag.records.forEach { record ->
                Text(
                    text = record,

                    fontSize = 12.sp,

                    color =
                        DeskColors.TextPrimary,

                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(
                            RoundedCornerShape(
                                6.dp
                            )
                        )
                        .background(
                            DeskColors.Surface
                        )
                        .padding(8.dp)
                )
            }
        }
    }
}


// ---------------------------------------------------------
// Money and metrics
// ---------------------------------------------------------

@Composable
fun MoneySection(
    items: List<MoneyItem>,
    onEdit: ((Int) -> Unit)? = null
) {
    DeskCard(
        title = stringResource(
            R.string.money_title
        )
    ) {
        if (items.isEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                EmptyState(
                    R.string.money_empty_hint
                )

                if (onEdit != null) {
                    Text(
                        text = stringResource(
                            R.string.money_empty_sub
                        ),
                        color = DeskColors.TextSecondary,
                        fontSize = 12.sp,
                        textAlign = TextAlign.Center
                    )
                }
            }
        }

        items.forEachIndexed { index, item ->
            if (index > 0) {
                DeskDivider()
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(
                        vertical = if (index == 0) 6.dp else 2.dp
                    ),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (index == 0) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = item.label,
                            color = DeskColors.TextSecondary,
                            fontSize = 13.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )

                        Text(
                            text = item.value.ifBlank {
                                stringResource(
                                    R.string.value_unknown
                                )
                            },
                            modifier = Modifier.fillMaxWidth(),
                            color = DeskColors.Green,
                            fontSize = 30.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                } else {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = item.label,
                            color = DeskColors.TextSecondary,
                            fontSize = 13.sp,
                            modifier = Modifier.weight(1f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )

                        Text(
                            text = item.value.ifBlank {
                                stringResource(
                                    R.string.value_unknown
                                )
                            },
                            modifier = Modifier.widthIn(max = 200.dp),
                            color = DeskColors.TextPrimary,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            textAlign = TextAlign.End,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                if (onEdit != null) {
                    androidx.compose.material3.TextButton(
                        onClick = {
                            onEdit(index)
                        },
                        modifier = Modifier
                            .widthIn(min = 56.dp)
                            .heightIn(min = 48.dp),
                        contentPadding = PaddingValues(
                            horizontal = 12.dp,
                            vertical = 8.dp
                        )
                    ) {
                        Text(
                            text = stringResource(
                                R.string.money_edit
                            ),
                            color = DeskColors.Blue,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------
// Schedule timeline
// ---------------------------------------------------------

@Composable
fun ScheduleSection(
    items: List<ScheduleItem>
) {
    DeskCard(
        title = stringResource(
            R.string.schedule_title
        )
    ) {
        if (items.isEmpty()) {
            EmptyState()
        }

        items.forEachIndexed { index, item ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.Top
            ) {
                Text(
                    text = item.date,
                    color = DeskColors.Blue,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.width(76.dp)
                )

                Column(
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Box(
                        modifier = Modifier
                            .padding(top = 4.dp)
                            .size(9.dp)
                            .background(
                                DeskColors.Blue,
                                CircleShape
                            )
                    )

                    if (index != items.lastIndex) {
                        Box(
                            modifier = Modifier
                                .width(1.dp)
                                .height(34.dp)
                                .background(
                                    DeskColors.Border
                                )
                        )
                    }
                }

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    Text(
                        text = item.title,
                        color = DeskColors.TextPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold
                    )

                    if (item.sub.isNotBlank()) {
                        Text(
                            text = item.sub,
                            color = DeskColors.TextSecondary,
                            fontSize = 12.sp
                        )
                    }
                }
            }
        }
    }
}

