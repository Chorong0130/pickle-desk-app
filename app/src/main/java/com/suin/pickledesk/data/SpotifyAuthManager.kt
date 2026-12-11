package com.suin.pickledesk.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Base64
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom

enum class SpotifyConnection {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    ERROR
}

data class SpotifyAuthStatus(
    val connection: SpotifyConnection,
    val message: String = ""
)

/**
 * Spotify Authorization Code flow with PKCE.
 *
 * No client secret is used: the app is a public client, so the code is
 * exchanged with a locally generated code verifier.
 */
class SpotifyAuthManager(
    private val context: Context,
    private val prefs: Prefs
) {

    companion object {
        const val REDIRECT_URI =
            "pickledesk://spotify-callback"

        private const val AUTHORIZE_ENDPOINT =
            "https://accounts.spotify.com/authorize"

        private const val TOKEN_ENDPOINT =
            "https://accounts.spotify.com/api/token"

        private const val SCOPE =
            "user-read-currently-playing " +
                "user-read-playback-state " +
                "user-read-recently-played " +
                "user-modify-playback-state"

        private const val CALLBACK_SCHEME = "pickledesk"
        private const val CALLBACK_HOST = "spotify-callback"

        private const val TAG = "SpotifyAuth"

        private const val EXPIRY_MARGIN_MS = 60_000L
        private const val CONNECT_TIMEOUT_MS = 12_000
        private const val READ_TIMEOUT_MS = 12_000
    }

    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.Main
    )

    private val _status = MutableStateFlow(
        SpotifyAuthStatus(
            connection = if (prefs.spotifyClientId.isNotBlank() &&
                prefs.spotifyRefreshToken.isNotBlank()
            ) {
                SpotifyConnection.CONNECTED
            } else {
                SpotifyConnection.DISCONNECTED
            }
        )
    )

    val status: StateFlow<SpotifyAuthStatus> =
        _status.asStateFlow()

    // ---------------------------------------------------------
    // State
    // ---------------------------------------------------------

    fun hasSession(): Boolean {
        return prefs.spotifyClientId.isNotBlank() &&
            (prefs.spotifyRefreshToken.isNotBlank() ||
                prefs.spotifyAccessToken.isNotBlank())
    }

    fun isConnected(): Boolean {
        return prefs.spotifyClientId.isNotBlank() &&
            prefs.spotifyRefreshToken.isNotBlank()
    }

    fun disconnect() {
        prefs.clearSpotifyTokens()
        _status.value = SpotifyAuthStatus(
            SpotifyConnection.DISCONNECTED
        )
    }

    // ---------------------------------------------------------
    // Login
    // ---------------------------------------------------------

    /**
     * Stores the client id, builds the authorize URL with a fresh PKCE
     * verifier and opens it in the browser.
     */
    fun startLogin(clientId: String): Boolean {
        val trimmed = clientId.trim().ifBlank {
            prefs.spotifyClientId
        }

        if (trimmed.isBlank()) {
            return false
        }

        prefs.spotifyClientId = trimmed

        val verifier = generateCodeVerifier()

        prefs.spotifyCodeVerifier = verifier

        val authorizeUrl = try {
            Uri.parse(AUTHORIZE_ENDPOINT)
                .buildUpon()
                .appendQueryParameter(
                    "client_id",
                    trimmed
                )
                .appendQueryParameter(
                    "response_type",
                    "code"
                )
                .appendQueryParameter(
                    "redirect_uri",
                    REDIRECT_URI
                )
                .appendQueryParameter(
                    "code_challenge_method",
                    "S256"
                )
                .appendQueryParameter(
                    "code_challenge",
                    codeChallenge(verifier)
                )
                .appendQueryParameter("scope", SCOPE)
                .build()
        } catch (e: Exception) {
            Log.w(TAG, "Cannot build authorize url", e)
            return false
        }

        val intent = Intent(
            Intent.ACTION_VIEW,
            authorizeUrl
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

        return try {
            context.startActivity(intent)

            _status.value = SpotifyAuthStatus(
                SpotifyConnection.CONNECTING
            )

            true
        } catch (e: Exception) {
            Log.w(TAG, "No browser for Spotify login", e)

            _status.value = SpotifyAuthStatus(
                SpotifyConnection.ERROR,
                "no_browser"
            )

            false
        }
    }

    /**
     * Handles the redirect URI delivered to MainActivity.
     *
     * @return true when the URI was our Spotify callback.
     */
    fun handleCallback(uri: Uri?): Boolean {
        if (uri == null) {
            return false
        }

        if (!uri.scheme.equals(
                CALLBACK_SCHEME,
                ignoreCase = true
            ) ||
            !uri.host.equals(
                CALLBACK_HOST,
                ignoreCase = true
            )
        ) {
            return false
        }

        val error = uri.getQueryParameter("error")

        if (!error.isNullOrBlank()) {
            _status.value = SpotifyAuthStatus(
                SpotifyConnection.ERROR,
                error
            )

            return true
        }

        val code = uri.getQueryParameter("code")

        if (code.isNullOrBlank()) {
            _status.value = SpotifyAuthStatus(
                SpotifyConnection.ERROR,
                "no_code"
            )

            return true
        }

        val verifier = prefs.spotifyCodeVerifier

        if (verifier.isNullOrBlank()) {
            // Re-delivered callback (for example after an activity
            // recreate): keep the session we already have.
            _status.value = if (
                prefs.spotifyRefreshToken.isNotBlank()
            ) {
                SpotifyAuthStatus(
                    SpotifyConnection.CONNECTED
                )
            } else {
                SpotifyAuthStatus(
                    SpotifyConnection.ERROR,
                    "no_verifier"
                )
            }

            return true
        }

        scope.launch {
            _status.value = SpotifyAuthStatus(
                SpotifyConnection.CONNECTING
            )

            val ok = withContext(Dispatchers.IO) {
                exchangeCode(code, verifier)
            }

            prefs.spotifyCodeVerifier = ""

            _status.value = if (ok) {
                SpotifyAuthStatus(
                    SpotifyConnection.CONNECTED
                )
            } else {
                SpotifyAuthStatus(
                    SpotifyConnection.ERROR,
                    "exchange_failed"
                )
            }
        }

        return true
    }

    // ---------------------------------------------------------
    // Tokens
    // ---------------------------------------------------------

    /**
     * Returns a usable access token, refreshing it when it is about to
     * expire. Must be called from a background dispatcher.
     */
    suspend fun accessToken(
        forceRefresh: Boolean = false
    ): String? = withContext(Dispatchers.IO) {
        val stored = prefs.spotifyAccessToken
        val expiresAt = prefs.spotifyExpiresAt

        if (!forceRefresh &&
            stored.isNotBlank() &&
            expiresAt > System.currentTimeMillis() + 5_000L
        ) {
            return@withContext stored
        }

        val refreshToken = prefs.spotifyRefreshToken

        if (refreshToken.isBlank()) {
            return@withContext null
        }

        refresh(refreshToken)
    }

    private fun exchangeCode(
        code: String,
        verifier: String
    ): Boolean {
        val clientId = prefs.spotifyClientId

        if (clientId.isBlank()) {
            return false
        }

        val (statusCode, body) = postForm(
            mapOf(
                "grant_type" to "authorization_code",
                "code" to code,
                "redirect_uri" to REDIRECT_URI,
                "client_id" to clientId,
                "code_verifier" to verifier
            )
        )

        if (statusCode != 200) {
            Log.w(
                TAG,
                "Token exchange failed: $statusCode $body"
            )

            return false
        }

        return applyTokenResponse(body)
    }

    private fun refresh(refreshToken: String): String? {
        val clientId = prefs.spotifyClientId

        if (clientId.isBlank()) {
            return null
        }

        val (statusCode, body) = postForm(
            mapOf(
                "grant_type" to "refresh_token",
                "refresh_token" to refreshToken,
                "client_id" to clientId
            )
        )

        if (statusCode != 200) {
            Log.w(
                TAG,
                "Token refresh failed: $statusCode $body"
            )

            // The refresh token is no longer valid: drop the session.
            if (statusCode == 400 || statusCode == 401) {
                prefs.clearSpotifyTokens()

                _status.value = SpotifyAuthStatus(
                    SpotifyConnection.DISCONNECTED
                )
            }

            return null
        }

        if (!applyTokenResponse(body)) {
            return null
        }

        _status.value = SpotifyAuthStatus(
            SpotifyConnection.CONNECTED
        )

        return prefs.spotifyAccessToken
    }

    private fun applyTokenResponse(body: String): Boolean {
        return try {
            val json = JSONObject(body)

            val access = json.optString("access_token")
                .takeIf { it.isNotBlank() }
                ?: return false

            val refresh = json.optString("refresh_token")
                .takeIf { it.isNotBlank() }

            val expiresIn = json.optLong(
                "expires_in",
                3600L
            )

            prefs.spotifyAccessToken = access

            if (refresh != null) {
                prefs.spotifyRefreshToken = refresh
            }

            prefs.spotifyExpiresAt =
                System.currentTimeMillis() +
                    expiresIn * 1000L -
                    EXPIRY_MARGIN_MS

            true

        } catch (e: Exception) {
            Log.w(TAG, "Malformed token response", e)

            false
        }
    }

    private fun postForm(
        params: Map<String, String>
    ): Pair<Int, String> {
        var connection: HttpURLConnection? = null

        return try {
            val body = params.entries.joinToString("&") {
                "${URLEncoder.encode(it.key, "UTF-8")}=" +
                    URLEncoder.encode(it.value, "UTF-8")
            }

            connection = URL(TOKEN_ENDPOINT)
                .openConnection() as HttpURLConnection

            connection.requestMethod = "POST"

            connection.connectTimeout = CONNECT_TIMEOUT_MS
            connection.readTimeout = READ_TIMEOUT_MS

            connection.doOutput = true

            connection.setRequestProperty(
                "Content-Type",
                "application/x-www-form-urlencoded"
            )

            connection.setRequestProperty(
                "Accept",
                "application/json"
            )

            OutputStreamWriter(
                connection.outputStream,
                Charsets.UTF_8
            ).use { writer ->
                writer.write(body)
            }

            val code = connection.responseCode

            val stream = if (code in 200..299) {
                connection.inputStream
            } else {
                connection.errorStream
            }

            val text = stream?.use { input ->
                BufferedReader(
                    InputStreamReader(input, Charsets.UTF_8)
                ).readText()
            } ?: ""

            code to text

        } catch (e: Exception) {
            Log.w(TAG, "Token request failed", e)

            -1 to ""
        } finally {
            connection?.disconnect()
        }
    }

    // ---------------------------------------------------------
    // PKCE helpers
    // ---------------------------------------------------------

    private fun generateCodeVerifier(): String {
        val random = ByteArray(48)

        SecureRandom().nextBytes(random)

        return Base64.encodeToString(
            random,
            Base64.URL_SAFE or
                Base64.NO_WRAP or
                Base64.NO_PADDING
        )
    }

    private fun codeChallenge(verifier: String): String {
        val digest = MessageDigest
            .getInstance("SHA-256")
            .digest(verifier.toByteArray(Charsets.US_ASCII))

        return Base64.encodeToString(
            digest,
            Base64.URL_SAFE or
                Base64.NO_WRAP or
                Base64.NO_PADDING
        )
    }
}
