package com.suin.pickledesk.media

import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.net.Uri
import android.util.Log
import com.suin.pickledesk.data.NowPlaying
import com.suin.pickledesk.data.NowPlayingSource

/**
 * Reads and controls the music playing on the local device
 * through the active MediaSessions of installed music apps.
 *
 * Requires notification listener access
 * (see [DeskMediaListenerService]).
 */
class LocalMediaRepository(
    private val context: Context
) {

    companion object {
        private const val TAG = "LocalMedia"
    }

    // ---------------------------------------------------------
    // Permission
    // ---------------------------------------------------------

    /**
     * Returns whether notification listener access is granted.
     */
    fun hasNotificationAccess(): Boolean {
        return try {
            DeskMediaListenerService
                .isNotificationAccessGranted(context)

        } catch (e: Exception) {
            Log.w(
                TAG,
                "Cannot check notification listener access",
                e
            )

            false
        }
    }

    // ---------------------------------------------------------
    // MediaSession selection
    // ---------------------------------------------------------

    /**
     * Selects the most appropriate active MediaSession.
     *
     * Priority:
     * 1. Most recently updated playing session.
     * 2. Most recently updated session containing metadata.
     *
     * Returns null when notification access is unavailable
     * or no usable MediaSession exists.
     */
    private fun selectActiveController(): MediaController? {
        if (!hasNotificationAccess()) {
            return null
        }

        val manager = try {
            context.getSystemService(
                Context.MEDIA_SESSION_SERVICE
            ) as? MediaSessionManager

        } catch (e: Exception) {
            Log.w(
                TAG,
                "MediaSessionManager unavailable",
                e
            )

            null
        } ?: return null

        val component = ComponentName(
            context,
            DeskMediaListenerService::class.java
        )

        return try {
            val controllers = manager.getActiveSessions(
                component
            )

            if (controllers.isNullOrEmpty()) {
                return null
            }

            val playing = controllers.filter { controller ->
                controller.playbackState?.state ==
                    PlaybackState.STATE_PLAYING
            }

            playing.maxByOrNull {
                it.lastTouched()
            } ?: controllers
                .filter {
                    it.metadata != null
                }
                .maxByOrNull {
                    it.lastTouched()
                }

        } catch (e: SecurityException) {
            Log.w(
                TAG,
                "No notification listener access",
                e
            )

            null

        } catch (e: Exception) {
            Log.w(
                TAG,
                "Cannot select active MediaSession",
                e
            )

            null
        }
    }

    /**
     * Returns the last playback position update timestamp.
     *
     * Used to select the most recently active session.
     */
    private fun MediaController.lastTouched(): Long {
        return try {
            playbackState?.lastPositionUpdateTime ?: 0L

        } catch (e: Exception) {
            Log.w(
                TAG,
                "Cannot read playback update time",
                e
            )

            0L
        }
    }

    // ---------------------------------------------------------
    // Now playing
    // ---------------------------------------------------------

    /**
     * Returns the currently playing track, otherwise the most
     * recently touched session containing metadata.
     *
     * Returns null when there is nothing usable.
     */
    fun readNowPlaying(): NowPlaying? {
        val controller = selectActiveController()
            ?: return null

        return try {
            controller.toNowPlaying()

        } catch (e: Exception) {
            Log.w(
                TAG,
                "Cannot read now playing",
                e
            )

            null
        }
    }

    /**
     * Converts MediaSession metadata into a NowPlaying snapshot.
     */
    private fun MediaController.toNowPlaying(): NowPlaying? {
        val metadata = try {
            metadata

        } catch (e: Exception) {
            Log.w(
                TAG,
                "Cannot read metadata",
                e
            )

            null
        } ?: return null

        val title = metadata
            .getString(MediaMetadata.METADATA_KEY_TITLE)
            ?.trim()
            .orEmpty()

        if (title.isBlank()) {
            return null
        }

        val artist = metadata
            .getString(MediaMetadata.METADATA_KEY_ARTIST)
            ?.trim()
            ?.takeIf {
                it.isNotBlank()
            }
            ?: metadata
                .getString(
                    MediaMetadata.METADATA_KEY_ALBUM_ARTIST
                )
                ?.trim()
                .orEmpty()

        val album = metadata
            .getString(MediaMetadata.METADATA_KEY_ALBUM)
            ?.trim()
            .orEmpty()

        val playing = try {
            playbackState?.state ==
                PlaybackState.STATE_PLAYING

        } catch (e: Exception) {
            Log.w(
                TAG,
                "Cannot read playback state",
                e
            )

            false
        }

        return NowPlaying(
            source = NowPlayingSource.LOCAL,
            title = title,
            artist = artist,
            album = album,
            isPlaying = playing,
            artwork = artworkOf(metadata),
            webUrl = "",
            updatedAt = System.currentTimeMillis()
        )
    }

    // ---------------------------------------------------------
    // Playback controls
    // ---------------------------------------------------------

    /**
     * Toggles playback on the currently selected MediaSession.
     *
     * A playing session receives pause().
     * Any other session receives play().
     *
     * Returns true when the command was dispatched successfully.
     */
    fun togglePlayPause(): Boolean {
        return executeControl(
            actionName = "togglePlayPause"
        ) { controller ->

            val isPlaying =
                controller.playbackState?.state ==
                    PlaybackState.STATE_PLAYING

            val controls = controller.transportControls

            if (isPlaying) {
                controls.pause()
            } else {
                controls.play()
            }
        }
    }

    /**
     * Requests the currently selected MediaSession
     * to skip to the next track.
     */
    fun skipToNext(): Boolean {
        return executeControl(
            actionName = "skipToNext"
        ) { controller ->

            controller.transportControls.skipToNext()
        }
    }

    /**
     * Requests the currently selected MediaSession
     * to skip to the previous track.
     */
    fun skipToPrevious(): Boolean {
        return executeControl(
            actionName = "skipToPrevious"
        ) { controller ->

            controller.transportControls.skipToPrevious()
        }
    }

    /**
     * Executes a playback command on the active MediaSession.
     *
     * Handles revoked permissions, terminated sessions,
     * unavailable controllers and other runtime failures.
     *
     * A successful dispatch does not guarantee that the target
     * music application has executed the requested command.
     */
    private fun executeControl(
        actionName: String,
        action: (MediaController) -> Unit
    ): Boolean {
        return try {
            val controller = selectActiveController()

            if (controller == null) {
                Log.w(
                    TAG,
                    "No active MediaSession for $actionName"
                )

                return false
            }

            action(controller)

            true

        } catch (e: SecurityException) {
            Log.w(
                TAG,
                "Permission denied for $actionName",
                e
            )

            false

        } catch (e: Exception) {
            Log.w(
                TAG,
                "Playback control failed: $actionName",
                e
            )

            false
        }
    }

    // ---------------------------------------------------------
    // Album artwork
    // ---------------------------------------------------------

    /**
     * Reads album artwork from MediaMetadata.
     *
     * Direct bitmaps are preferred. If unavailable,
     * attempts to decode the artwork URI.
     */
    private fun artworkOf(
        metadata: MediaMetadata
    ): Bitmap? {
        return try {
            val direct = metadata.getBitmap(
                MediaMetadata.METADATA_KEY_ALBUM_ART
            ) ?: metadata.getBitmap(
                MediaMetadata.METADATA_KEY_ART
            ) ?: metadata.getBitmap(
                MediaMetadata.METADATA_KEY_DISPLAY_ICON
            )

            if (direct != null) {
                return direct
            }

            val uriValue = metadata
                .getString(
                    MediaMetadata.METADATA_KEY_ALBUM_ART_URI
                )
                ?.takeIf {
                    it.isNotBlank()
                }
                ?: metadata
                    .getString(
                        MediaMetadata.METADATA_KEY_ART_URI
                    )
                    ?.takeIf {
                        it.isNotBlank()
                    }
                ?: return null

            val uri = Uri.parse(uriValue)

            context.contentResolver
                .openInputStream(uri)
                ?.use { stream ->
                    BitmapFactory.decodeStream(stream)
                }

        } catch (e: Exception) {
            Log.w(
                TAG,
                "Cannot decode artwork",
                e
            )

            null
        }
    }
}
