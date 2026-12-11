package com.suin.pickledesk.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Supported Spotify Web API playback commands.
 *
 * Each action defines its HTTP method and endpoint path.
 */
enum class SpotifyPlaybackAction(
    val method: String,
    val endpoint: String
) {
    PLAY(
        method = "PUT",
        endpoint = "play"
    ),

    PAUSE(
        method = "PUT",
        endpoint = "pause"
    ),

    NEXT(
        method = "POST",
        endpoint = "next"
    ),

    PREVIOUS(
        method = "POST",
        endpoint = "previous"
    )
}

/**
 * Reads and controls the track the user is playing on Spotify
 * through the Web API, and decodes its album cover.
 */
class SpotifyRepository(
    private val prefs: Prefs,
    private val auth: SpotifyAuthManager
) {

    companion object {
        private const val TAG = "SpotifyRepo"

        private const val CURRENTLY_PLAYING_URL =
            "https://api.spotify.com/v1/me/player/currently-playing"

        private const val RECENTLY_PLAYED_URL =
            "https://api.spotify.com/v1/me/player/recently-played?limit=1"

        private const val PLAYER_BASE_URL =
            "https://api.spotify.com/v1/me/player"

        private const val CONNECT_TIMEOUT_MS = 12_000
        private const val READ_TIMEOUT_MS = 12_000

        private const val ARTWORK_CACHE_KB = 8 * 1024
    }

    private val artworkCache =
        object : LruCache<String, Bitmap>(ARTWORK_CACHE_KB) {
            override fun sizeOf(
                key: String,
                value: Bitmap
            ): Int {
                return value.byteCount / 1024
            }
        }

    private data class Response(
        val code: Int,
        val body: String
    )

    // ---------------------------------------------------------
    // Playback controls
    // ---------------------------------------------------------

    /**
     * Executes a playback command on the user's active
     * Spotify playback device.
     *
     * Supported commands:
     * - PLAY: PUT /v1/me/player/play
     * - PAUSE: PUT /v1/me/player/pause
     * - NEXT: POST /v1/me/player/next
     * - PREVIOUS: POST /v1/me/player/previous
     *
     * A 401 response triggers one forced token refresh
     * followed by one retry.
     *
     * Returns true for successful HTTP 2xx responses.
     * Returns false when authentication, authorization,
     * device availability or network requests fail.
     */
    suspend fun controlPlayback(
        action: SpotifyPlaybackAction
    ): Boolean = withContext(Dispatchers.IO) {

        try {
            if (prefs.spotifyClientId.isBlank()) {
                Log.w(
                    TAG,
                    "Playback control failed: no client id"
                )

                return@withContext false
            }

            if (!auth.hasSession()) {
                Log.w(
                    TAG,
                    "Playback control failed: no Spotify session"
                )

                return@withContext false
            }

            var token = auth.accessToken()
                ?: return@withContext false

            var response = sendPlaybackRequest(
                action = action,
                token = token
            )

            // Retry once when the access token is invalid.
            if (response.code == 401) {
                Log.w(
                    TAG,
                    "Playback token expired; refreshing"
                )

                token = auth.accessToken(
                    forceRefresh = true
                ) ?: return@withContext false

                response = sendPlaybackRequest(
                    action = action,
                    token = token
                )
            }

            when (response.code) {
                in 200..299 -> {
                    true
                }

                401 -> {
                    Log.w(
                        TAG,
                        "Playback control failed: unauthorized"
                    )

                    false
                }

                403 -> {
                    Log.w(
                        TAG,
                        "Playback control forbidden: " +
                            "check account, scope or playback restrictions"
                    )

                    false
                }

                404 -> {
                    Log.w(
                        TAG,
                        "Playback control failed: " +
                            "no active device or resource not found"
                    )

                    false
                }

                429 -> {
                    Log.w(
                        TAG,
                        "Playback control failed: rate limited"
                    )

                    false
                }

                else -> {
                    Log.w(
                        TAG,
                        "Playback control failed: " +
                            "${action.name}, HTTP ${response.code}"
                    )

                    false
                }
            }

        } catch (e: kotlinx.coroutines.CancellationException) {
            // Preserve structured coroutine cancellation.
            throw e

        } catch (e: Exception) {
            Log.w(
                TAG,
                "Playback control failed: ${action.name}",
                e
            )

            false
        }
    }

    /**
     * Sends a Spotify playback command using HttpURLConnection.
     *
     * All playback commands use an empty request body.
     * Fixed-length streaming mode guarantees Content-Length: 0.
     *
     * The bearer token is sent only to the Spotify API endpoint.
     * Automatic redirects are disabled.
     */
    private fun sendPlaybackRequest(
        action: SpotifyPlaybackAction,
        token: String
    ): Response {

        val url =
            "$PLAYER_BASE_URL/${action.endpoint}"

        val connection = try {
            URL(url).openConnection() as HttpURLConnection

        } catch (e: Exception) {
            Log.w(
                TAG,
                "Cannot open playback request",
                e
            )

            return Response(
                code = -1,
                body = ""
            )
        }

        return try {
            connection.requestMethod = action.method

            connection.connectTimeout =
                CONNECT_TIMEOUT_MS

            connection.readTimeout =
                READ_TIMEOUT_MS

            connection.instanceFollowRedirects = false

            connection.useCaches = false

            connection.doInput = true

            connection.doOutput = true

            connection.setRequestProperty(
                "Authorization",
                "Bearer $token"
            )

            connection.setRequestProperty(
                "Accept",
                "application/json"
            )

            connection.setRequestProperty(
                "Content-Type",
                "application/json"
            )

            val requestBody = ByteArray(0)

            // Ensures an explicit zero-length HTTP request body.
            connection.setFixedLengthStreamingMode(
                requestBody.size
            )

            connection.outputStream.use { output ->
                output.write(requestBody)
                output.flush()
            }

            val code = connection.responseCode

            val body = when {
                code == HttpURLConnection.HTTP_NO_CONTENT -> {
                    ""
                }

                code in 200..299 -> {
                    connection.inputStream
                        ?.use { stream ->
                            BufferedReader(
                                InputStreamReader(
                                    stream,
                                    Charsets.UTF_8
                                )
                            ).readText()
                        }
                        .orEmpty()
                }

                else -> {
                    connection.errorStream
                        ?.use { stream ->
                            BufferedReader(
                                InputStreamReader(
                                    stream,
                                    Charsets.UTF_8
                                )
                            ).readText()
                        }
                        .orEmpty()
                }
            }

            Response(
                code = code,
                body = body
            )

        } catch (e: Exception) {
            Log.w(
                TAG,
                "Playback HTTP request failed: ${action.name}",
                e
            )

            Response(
                code = -1,
                body = ""
            )

        } finally {
            connection.disconnect()
        }
    }

    /**
     * Returns the current or most recent Spotify track, or null when the
     * account is not connected or nothing was played recently.
     */
    suspend fun fetchNowPlaying(): NowPlaying? =
        withContext(Dispatchers.IO) {
            if (prefs.spotifyClientId.isBlank()) {
                return@withContext null
            }

            if (!auth.hasSession()) {
                return@withContext null
            }

            var token = auth.accessToken()
                ?: return@withContext null

            var current = get(
                CURRENTLY_PLAYING_URL,
                token
            )

            if (current.code == 401) {
                token = auth.accessToken(forceRefresh = true)
                    ?: return@withContext null

                current = get(CURRENTLY_PLAYING_URL, token)
            }

            when (current.code) {
                200 -> {
                    val parsed = parseCurrentlyPlaying(current.body)
                    if (parsed != null) {
                        return@withContext parsed
                    }
                    // 재생 중인 항목을 해석하지 못한 경우 최근 곡을
                    // 실제 재생 상태인 것처럼 대신 표시하지 않는다.
                    val root = JSONObject(current.body)
                    if (root.optBoolean("is_playing", false)) {
                        return@withContext null
                    }
                }
                204 -> Unit
                401, 403 -> return@withContext null
                else -> throw IOException(
                    "Spotify currently-playing HTTP ${current.code}"
                )
            }

            var recent = get(RECENTLY_PLAYED_URL, token)

            if (recent.code == 401) {
                token = auth.accessToken(forceRefresh = true)
                    ?: return@withContext null

                recent = get(RECENTLY_PLAYED_URL, token)
            }

            if (recent.code != 200) {
                if (recent.code == 204 || recent.code == 401 || recent.code == 403) {
                    return@withContext null
                }
                throw IOException("Spotify recently-played HTTP ${recent.code}")
            }

            parseRecentlyPlayed(recent.body)
        }

    // ---------------------------------------------------------
    // Parsing
    // ---------------------------------------------------------

    private fun parseCurrentlyPlaying(
        body: String
    ): NowPlaying? {
        val root = try {
            JSONObject(body)
        } catch (e: Exception) {
            Log.w(TAG, "Malformed currently-playing", e)
            return null
        }

        val item = root.optJSONObject("item")
            ?: return null

        // 재생 상태가 누락되거나 잘못된 응답은 일시정지로 간주하지 않는다.
        val isPlaying = root.opt("is_playing") as? Boolean
            ?: throw IOException("Spotify is_playing missing")

        return parseTrack(item, isPlaying)
    }

    private fun parseRecentlyPlayed(
        body: String
    ): NowPlaying? {
        val root = try {
            JSONObject(body)
        } catch (e: Exception) {
            Log.w(TAG, "Malformed recently-played", e)
            return null
        }

        val items: JSONArray = root.optJSONArray("items")
            ?: return null

        if (items.length() == 0) {
            return null
        }

        val track = items
            .optJSONObject(0)
            ?.optJSONObject("track")
            ?: return null

        return parseTrack(track, isPlaying = false)
    }

    private fun parseTrack(
        track: JSONObject,
        isPlaying: Boolean
    ): NowPlaying? {
        val title = track.optString("name")
            .trim()

        if (title.isBlank()) {
            return null
        }

        val artists = track.optJSONArray("artists")

        val artist = buildList {
            if (artists != null) {
                for (index in 0 until artists.length()) {
                    val name = artists
                        .optJSONObject(index)
                        ?.optString("name")
                        ?.trim()

                    if (!name.isNullOrBlank()) {
                        add(name)
                    }
                }
            }
        }.joinToString(", ")

        val albumObject = track.optJSONObject("album")

        val album = albumObject
            ?.optString("name")
            ?.trim()
            .orEmpty()

        val artworkUrl = albumObject
            ?.optJSONArray("images")
            ?.let { images -> pickImageUrl(images) }

        val webUrl = track
            .optJSONObject("external_urls")
            ?.optString("spotify")
            ?.trim()
            .orEmpty()

        return NowPlaying(
            source = NowPlayingSource.SPOTIFY,
            title = title,
            artist = artist,
            album = album,
            isPlaying = isPlaying,
            artwork = loadArtwork(artworkUrl),
            webUrl = webUrl,
            updatedAt = System.currentTimeMillis()
        )
    }

    private fun pickImageUrl(images: JSONArray): String? {
        if (images.length() == 0) {
            return null
        }

        var fallback: String? = null

        for (index in 0 until images.length()) {
            val image = images.optJSONObject(index)
                ?: continue

            val url = image.optString("url")
                .takeIf { it.isNotBlank() }
                ?: continue

            val width = image.optInt("width", 0)

            if (fallback == null) {
                fallback = url
            }

            if (width in 200..640) {
                return url
            }
        }

        return fallback
    }

    // ---------------------------------------------------------
    // Album artwork
    // ---------------------------------------------------------

    private fun loadArtwork(url: String?): Bitmap? {
        if (url.isNullOrBlank()) {
            return null
        }

        artworkCache.get(url)?.let { cached ->
            return cached
        }

        val connection = try {
            URL(url).openConnection() as HttpURLConnection
        } catch (e: Exception) {
            Log.w(TAG, "Cannot open artwork url", e)
            return null
        }

        return try {
            connection.connectTimeout = CONNECT_TIMEOUT_MS
            connection.readTimeout = READ_TIMEOUT_MS
            connection.instanceFollowRedirects = true

            if (connection.responseCode != 200) {
                return null
            }

            val bytes = connection.inputStream.use { input ->
                input.readBytes()
            }

            val bitmap = BitmapFactory.decodeByteArray(
                bytes,
                0,
                bytes.size
            ) ?: return null

            artworkCache.put(url, bitmap)

            bitmap

        } catch (e: Exception) {
            Log.w(TAG, "Artwork download failed", e)
            null
        } finally {
            connection.disconnect()
        }
    }

    // ---------------------------------------------------------
    // HTTP
    // ---------------------------------------------------------

    private fun get(
        url: String,
        token: String
    ): Response {
        val connection = try {
            URL(url).openConnection() as HttpURLConnection
        } catch (e: Exception) {
            Log.w(TAG, "Cannot open request", e)
            return Response(-1, "")
        }

        return try {
            connection.requestMethod = "GET"
            connection.connectTimeout = CONNECT_TIMEOUT_MS
            connection.readTimeout = READ_TIMEOUT_MS

            connection.setRequestProperty(
                "Authorization",
                "Bearer $token"
            )

            connection.setRequestProperty(
                "Accept",
                "application/json"
            )

            val code = connection.responseCode

            val body = when {
                code == 204 -> ""

                code in 200..299 -> connection.inputStream
                    .use { stream ->
                        BufferedReader(
                            InputStreamReader(
                                stream,
                                Charsets.UTF_8
                            )
                        ).readText()
                    }

                else -> {
                    connection.errorStream?.use { stream ->
                        BufferedReader(
                            InputStreamReader(
                                stream,
                                Charsets.UTF_8
                            )
                        ).readText()
                    }.orEmpty()
                }
            }

            Response(code, body)

        } catch (e: Exception) {
            Log.w(TAG, "Request failed: $url", e)

            Response(-1, "")

        } finally {
            connection.disconnect()
        }
    }
}
