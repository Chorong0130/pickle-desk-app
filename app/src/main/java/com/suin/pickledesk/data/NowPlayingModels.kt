package com.suin.pickledesk.data

import android.graphics.Bitmap

/**
 * Where the "now playing" information came from.
 */
enum class NowPlayingSource {
    LOCAL,
    SPOTIFY
}

/**
 * Playback control commands exposed by the dashboard UI.
 *
 * The dashboard maps these commands to either a local
 * MediaSession or the Spotify Web API, depending on
 * the currently displayed NowPlayingSource.
 */
enum class PlaybackControl {
    PREVIOUS,
    TOGGLE,
    NEXT
}

/**
 * A single snapshot of the track that is (or was most recently) playing.
 */
data class NowPlaying(
    val source: NowPlayingSource,
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val isPlaying: Boolean = false,
    val artwork: Bitmap? = null,
    val webUrl: String = "",
    val updatedAt: Long = 0L
) {

    /**
     * True when the visible information is unchanged, so the UI does not
     * have to recompose every polling tick.
     */
    fun sameContentAs(other: NowPlaying?): Boolean {
        return other != null &&
            source == other.source &&
            title == other.title &&
            artist == other.artist &&
            album == other.album &&
            isPlaying == other.isPlaying &&
            webUrl == other.webUrl &&
            (artwork != null) == (other.artwork != null)
    }
}
