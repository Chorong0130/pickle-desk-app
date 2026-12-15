package com.suin.pickledesk.data

import android.app.Activity
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.suin.pickledesk.BuildConfig
import com.suin.pickledesk.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.URL
import javax.net.ssl.HttpsURLConnection

/**
 * 인앱 업데이트 상태.
 */
sealed interface UpdateState {

    data class Idle(
        val checked: Boolean = false
    ) : UpdateState

    object Checking : UpdateState

    data class Available(
        val version: String,
        val url: String,
        val size: Long = -1L
    ) : UpdateState

    data class Downloading(
        val percent: Int
    ) : UpdateState

    data class ReadyToInstall(
        val file: File,
        val release: Available,
        val permissionRequired: Boolean = false
    ) : UpdateState

    data class Error(
        val messageRes: Int,
        val retry: Available? = null
    ) : UpdateState
}

/**
 * 공개 GitHub Releases 를 APK 배포처로 쓰는 인앱 업데이터.
 *
 * - `releases/latest` 로 최신 태그와 .apk 자산을 조회한다.
 * - 현재 BuildConfig.VERSION_NAME 보다 높을 때만 업데이트를 제안한다.
 * - 자동 확인은 6시간에 한 번, 수동 확인은 제한 없이.
 * - 내려받은 APK 는 cacheDir/update/update.apk 에 두고 FileProvider 로
 *   시스템 설치 프로그램에 넘긴다.
 */
class AppUpdater(
    context: Context,
    private val prefs: Prefs,
    private val scope: CoroutineScope
) {

    companion object {
        private const val API_URL =
            "https://api.github.com/repos/" +
                "Chorong0130/pickle-desk-app/releases/latest"

        private const val RELEASE_PATH =
            "/Chorong0130/pickle-desk-app/releases/download/"

        private const val CHECK_INTERVAL_MS =
            6L * 60L * 60L * 1000L

        private const val CONNECT_TIMEOUT = 15_000
        private const val READ_TIMEOUT = 30_000
        private const val MAX_REDIRECTS = 5

        private const val APK_MIME =
            "application/vnd.android.package-archive"

        private val SEMVER = Regex(
            """(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)(?:-([0-9A-Za-z-]+(?:\.[0-9A-Za-z-]+)*))?(?:\+([0-9A-Za-z-]+(?:\.[0-9A-Za-z-]+)*))?"""
        )
    }

    private val appContext = context.applicationContext

    private val _state = MutableStateFlow<UpdateState>(
        restoreCachedState()
    )

    val state: StateFlow<UpdateState> =
        _state.asStateFlow()

    // ---------------------------------------------------------
    // Update check
    // ---------------------------------------------------------

    fun check(manual: Boolean = false) {
        val previous = _state.value

        if (
            previous is UpdateState.Checking ||
            previous is UpdateState.Downloading
        ) {
            return
        }

        val now = System.currentTimeMillis()
        val elapsed = now - prefs.updateLastCheckedAt

        if (
            !manual &&
            prefs.updateLastCheckedAt > 0L &&
            elapsed in 0L until CHECK_INTERVAL_MS
        ) {
            return
        }

        _state.value = UpdateState.Checking

        scope.launch {
            try {
                val release = withContext(Dispatchers.IO) {
                    prefs.updateLastCheckedAt =
                        System.currentTimeMillis()

                    val result = fetchLatestRelease()

                    saveCachedRelease(result)

                    result
                }

                _state.value =
                    release ?: UpdateState.Idle(checked = true)

            } catch (e: CancellationException) {
                _state.value = previous
                throw e

            } catch (e: Exception) {
                _state.value = if (manual) {
                    UpdateState.Error(
                        messageRes = R.string.update_check_failed,
                        retry = releaseFrom(previous)
                    )
                } else {
                    previous
                }
            }
        }
    }

    private fun fetchLatestRelease():
        UpdateState.Available? {

        val connection = openHttps(
            address = API_URL,
            githubApi = true
        )

        val json = try {
            connection.inputStream
                .bufferedReader(Charsets.UTF_8)
                .use { reader ->
                    JSONObject(reader.readText())
                }
        } finally {
            connection.disconnect()
        }

        val version = normalizeVersion(
            json.getString("tag_name")
        )

        if (
            compareVersions(
                version,
                BuildConfig.VERSION_NAME
            ) <= 0
        ) {
            return null
        }

        val assets = json.getJSONArray("assets")

        val candidates = mutableListOf<JSONObject>()

        for (index in 0 until assets.length()) {
            val asset = assets.optJSONObject(index)
                ?: continue

            val name = asset.optString("name")

            val uploaded =
                asset.optString("state", "uploaded") ==
                    "uploaded"

            if (
                uploaded &&
                name.endsWith(".apk", ignoreCase = true)
            ) {
                candidates.add(asset)
            }
        }

        val asset = selectApk(candidates)

        val url = asset.getString(
            "browser_download_url"
        )

        validateAssetUrl(url)

        return UpdateState.Available(
            version = version,
            url = url,
            size = asset.optLong("size", -1L)
        )
    }

    private fun selectApk(
        assets: List<JSONObject>
    ): JSONObject {

        if (assets.isEmpty()) {
            throw IOException("No APK asset")
        }

        val arm64 = assets.filter {
            val name = it.optString("name").lowercase()

            name.contains("arm64-v8a") ||
                name.contains("arm64")
        }

        if (arm64.size == 1) {
            return arm64.first()
        }

        if (arm64.size > 1) {
            throw IOException("Ambiguous arm64 APK assets")
        }

        val universal = assets.filter {
            it.optString("name")
                .contains("universal", ignoreCase = true)
        }

        if (universal.size == 1) {
            return universal.first()
        }

        if (assets.size == 1) {
            return assets.first()
        }

        throw IOException("Ambiguous APK assets")
    }

    // ---------------------------------------------------------
    // Cached release
    // ---------------------------------------------------------

    private fun saveCachedRelease(
        release: UpdateState.Available?
    ) {
        val json = JSONObject()

        if (release != null) {
            json.put("version", release.version)
            json.put("url", release.url)
            json.put("size", release.size)
        }

        prefs.updateReleaseJson = json.toString()
    }

    private fun restoreCachedState(): UpdateState {
        val cached = prefs.updateReleaseJson
            ?: return UpdateState.Idle()

        return try {
            val json = JSONObject(cached)

            val version = json.optString("version")
            val url = json.optString("url")

            if (
                version.isBlank() ||
                url.isBlank() ||
                compareVersions(
                    version,
                    BuildConfig.VERSION_NAME
                ) <= 0
            ) {
                UpdateState.Idle(checked = true)
            } else {
                validateAssetUrl(url)

                UpdateState.Available(
                    version = version,
                    url = url,
                    size = json.optLong("size", -1L)
                )
            }
        } catch (e: Exception) {
            UpdateState.Idle()
        }
    }

    private fun releaseFrom(
        state: UpdateState
    ): UpdateState.Available? {
        return when (state) {
            is UpdateState.Available -> state

            is UpdateState.ReadyToInstall ->
                state.release

            is UpdateState.Error ->
                state.retry

            else -> null
        }
    }

    // ---------------------------------------------------------
    // Download
    // ---------------------------------------------------------

    fun downloadOrInstall(activity: Activity) {
        val current = _state.value

        if (current is UpdateState.ReadyToInstall) {
            install(activity, current)
            return
        }

        val release = when (current) {
            is UpdateState.Available -> current

            is UpdateState.Error ->
                current.retry ?: return

            else -> return
        }

        _state.value = UpdateState.Downloading(
            percent = 0
        )

        scope.launch {
            try {
                val file = withContext(Dispatchers.IO) {
                    downloadApk(release)
                }

                val ready = UpdateState.ReadyToInstall(
                    file = file,
                    release = release
                )

                _state.value = ready

                if (
                    !activity.isFinishing &&
                    !activity.isDestroyed
                ) {
                    install(activity, ready)
                }

            } catch (e: CancellationException) {
                _state.value = release
                throw e

            } catch (e: Exception) {
                _state.value = UpdateState.Error(
                    messageRes =
                        R.string.update_download_failed,
                    retry = release
                )
            }
        }
    }

    private suspend fun downloadApk(
        release: UpdateState.Available
    ): File {

        validateAssetUrl(release.url)

        val directory = File(
            appContext.cacheDir,
            "update"
        )

        if (
            !directory.isDirectory &&
            !directory.mkdirs()
        ) {
            throw IOException("Cannot create update cache")
        }

        val output = File(directory, "update.apk")
        val partial = File(directory, "update.apk.part")

        // Reuse a previously downloaded valid APK.
        if (output.isFile) {
            val valid = try {
                verifyApk(output, release)
                true
            } catch (e: Exception) {
                false
            }

            if (valid) {
                return output
            }

            if (!output.delete()) {
                throw IOException("Cannot remove stale APK")
            }
        }

        if (partial.exists() && !partial.delete()) {
            throw IOException("Cannot remove partial APK")
        }

        try {
            val connection = openHttps(release.url)

            try {
                val contentLength = connection
                    .getHeaderField("Content-Length")
                    ?.toLongOrNull()
                    ?: -1L

                if (
                    contentLength > 0L &&
                    release.size > 0L &&
                    contentLength != release.size
                ) {
                    throw IOException("APK size mismatch")
                }

                val total = if (release.size > 0L) {
                    release.size
                } else {
                    contentLength
                }

                var downloaded = 0L
                var lastPercent = Int.MIN_VALUE

                if (total <= 0L) {
                    _state.value =
                        UpdateState.Downloading(-1)
                }

                connection.inputStream.use { input ->
                    FileOutputStream(partial).use { stream ->
                        val buffer = ByteArray(64 * 1024)

                        while (true) {
                            currentCoroutineContext()
                                .ensureActive()

                            val count = input.read(buffer)

                            if (count < 0) break

                            stream.write(buffer, 0, count)

                            downloaded += count.toLong()

                            if (
                                total > 0L &&
                                downloaded > total
                            ) {
                                throw IOException(
                                    "APK too large"
                                )
                            }

                            val percent = if (total > 0L) {
                                (
                                    downloaded.toDouble() /
                                        total.toDouble() *
                                        100.0
                                    )
                                    .toInt()
                                    .coerceIn(0, 99)
                            } else {
                                -1
                            }

                            if (percent != lastPercent) {
                                _state.value =
                                    UpdateState.Downloading(
                                        percent
                                    )
                                lastPercent = percent
                            }
                        }

                        stream.flush()
                    }
                }

                if (downloaded <= 0L) {
                    throw IOException("Empty APK")
                }

                if (
                    total > 0L &&
                    downloaded != total
                ) {
                    throw IOException("Incomplete APK")
                }
            } finally {
                connection.disconnect()
            }

            currentCoroutineContext().ensureActive()

            // Rename first so PackageManager receives
            // an archive with an .apk extension.
            if (!partial.renameTo(output)) {
                throw IOException("Cannot finalize APK")
            }

            try {
                verifyApk(output, release)
            } catch (e: Exception) {
                output.delete()
                throw e
            }

            _state.value = UpdateState.Downloading(100)

            return output

        } finally {
            partial.delete()
        }
    }

    // ---------------------------------------------------------
    // APK validation
    // ---------------------------------------------------------

    @Suppress("DEPRECATION")
    private fun verifyApk(
        file: File,
        release: UpdateState.Available
    ) {
        if (
            release.size > 0L &&
            file.length() != release.size
        ) {
            throw IOException("Invalid APK size")
        }

        val info = appContext.packageManager
            .getPackageArchiveInfo(
                file.absolutePath,
                0
            )
            ?: throw IOException("Invalid APK archive")

        if (info.packageName != appContext.packageName) {
            throw IOException("Package name mismatch")
        }

        val versionCode = if (
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
        ) {
            info.longVersionCode
        } else {
            info.versionCode.toLong()
        }

        if (
            versionCode <= BuildConfig.VERSION_CODE.toLong()
        ) {
            throw IOException(
                "APK versionCode is not newer"
            )
        }

        val versionName = info.versionName
            ?: throw IOException("Missing APK versionName")

        if (
            compareVersions(
                versionName,
                release.version
            ) != 0
        ) {
            throw IOException("APK versionName mismatch")
        }
    }

    // ---------------------------------------------------------
    // Package installer
    // ---------------------------------------------------------

    private fun install(
        activity: Activity,
        ready: UpdateState.ReadyToInstall
    ) {
        try {
            if (!ready.file.isFile) {
                throw IOException("APK cache missing")
            }

            if (
                Build.VERSION.SDK_INT >=
                Build.VERSION_CODES.O &&
                !activity.packageManager
                    .canRequestPackageInstalls()
            ) {
                _state.value = ready.copy(
                    permissionRequired = true
                )

                val permissionIntent = Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse(
                        "package:${activity.packageName}"
                    )
                )

                activity.startActivity(permissionIntent)

                return
            }

            val uri = FileProvider.getUriForFile(
                activity,
                "${activity.packageName}.fileprovider",
                ready.file
            )

            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, APK_MIME)
                addFlags(
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
                clipData = ClipData.newRawUri(
                    "PickleDesk APK",
                    uri
                )
            }

            _state.value = ready.copy(
                permissionRequired = false
            )

            activity.startActivity(intent)

        } catch (e: Exception) {
            _state.value = UpdateState.Error(
                messageRes = R.string.update_install_failed,
                retry = ready.release
            )
        }
    }

    // ---------------------------------------------------------
    // HTTPS networking
    // ---------------------------------------------------------

    private fun validateHttps(url: URL) {
        val uri = url.toURI()

        require(
            url.protocol.equals("https", ignoreCase = true) &&
                !uri.host.isNullOrBlank() &&
                uri.userInfo == null &&
                uri.fragment == null
        ) { "HTTPS URL required" }
    }

    private fun validateAssetUrl(address: String) {
        val url = URL(address)

        validateHttps(url)

        require(
            url.host.equals("github.com", ignoreCase = true) &&
                url.path.startsWith(RELEASE_PATH)
        ) { "Unexpected GitHub asset URL" }
    }

    private fun openHttps(
        address: String,
        githubApi: Boolean = false
    ): HttpsURLConnection {

        var url = URL(address)

        for (hop in 0..MAX_REDIRECTS) {
            validateHttps(url)

            val connection =
                url.openConnection() as HttpsURLConnection

            try {
                connection.instanceFollowRedirects = false
                connection.requestMethod = "GET"
                connection.connectTimeout = CONNECT_TIMEOUT
                connection.readTimeout = READ_TIMEOUT
                connection.useCaches = false

                connection.setRequestProperty(
                    "User-Agent",
                    "PickleDesk/${BuildConfig.VERSION_NAME}"
                )
                connection.setRequestProperty(
                    "Accept-Encoding",
                    "identity"
                )

                if (
                    githubApi &&
                    url.host.equals(
                        "api.github.com",
                        ignoreCase = true
                    )
                ) {
                    connection.setRequestProperty(
                        "Accept",
                        "application/vnd.github+json"
                    )
                    connection.setRequestProperty(
                        "X-GitHub-Api-Version",
                        "2022-11-28"
                    )
                }

                val code = connection.responseCode

                if (
                    code == 301 || code == 302 ||
                    code == 303 || code == 307 ||
                    code == 308
                ) {
                    val location = connection
                        .getHeaderField("Location")
                        ?: throw IOException(
                            "Missing redirect location"
                        )

                    val next = URL(url, location)

                    validateHttps(next)

                    connection.disconnect()

                    url = next

                    continue
                }

                if (code != 200) {
                    throw IOException("HTTP $code")
                }

                return connection

            } catch (e: Exception) {
                connection.disconnect()
                throw e
            }
        }

        throw IOException("Too many HTTPS redirects")
    }

    // ---------------------------------------------------------
    // Semantic version comparison
    // ---------------------------------------------------------

    private data class SemVer(
        val major: String,
        val minor: String,
        val patch: String,
        val preRelease: List<String>
    )

    private fun normalizeVersion(
        version: String
    ): String {
        val input = version.trim()

        return if (
            input.startsWith("v", ignoreCase = true)
        ) {
            input.substring(1)
        } else {
            input
        }
    }

    private fun parseVersion(
        version: String
    ): SemVer {
        val normalized = normalizeVersion(version)

        val match = SEMVER.matchEntire(normalized)
            ?: throw IllegalArgumentException(
                "Invalid semantic version: $normalized"
            )

        val preRelease = match.groupValues[4]
            .takeIf { it.isNotEmpty() }
            ?.split(".")
            ?: emptyList()

        require(
            preRelease.none {
                isNumeric(it) && it.length > 1 &&
                    it.startsWith("0")
            }
        ) { "Invalid numeric prerelease identifier" }

        return SemVer(
            major = match.groupValues[1],
            minor = match.groupValues[2],
            patch = match.groupValues[3],
            preRelease = preRelease
        )
    }

    private fun isNumeric(value: String): Boolean {
        return value.isNotEmpty() &&
            value.all { it in '0'..'9' }
    }

    private fun compareNumeric(
        a: String,
        b: String
    ): Int {
        val lengthResult = a.length.compareTo(b.length)

        return if (lengthResult != 0) {
            lengthResult
        } else {
            a.compareTo(b)
        }
    }

    private fun compareVersions(
        first: String,
        second: String
    ): Int {
        val a = parseVersion(first)
        val b = parseVersion(second)

        compareNumeric(a.major, b.major).let {
            if (it != 0) return it
        }

        compareNumeric(a.minor, b.minor).let {
            if (it != 0) return it
        }

        compareNumeric(a.patch, b.patch).let {
            if (it != 0) return it
        }

        if (
            a.preRelease.isEmpty() &&
            b.preRelease.isEmpty()
        ) {
            return 0
        }

        if (a.preRelease.isEmpty()) return 1
        if (b.preRelease.isEmpty()) return -1

        val count = minOf(
            a.preRelease.size,
            b.preRelease.size
        )

        for (index in 0 until count) {
            val left = a.preRelease[index]
            val right = b.preRelease[index]

            val leftNumeric = isNumeric(left)
            val rightNumeric = isNumeric(right)

            val result = when {
                leftNumeric && rightNumeric ->
                    compareNumeric(left, right)

                leftNumeric -> -1
                rightNumeric -> 1
                else -> left.compareTo(right)
            }

            if (result != 0) {
                return result
            }
        }

        return a.preRelease.size.compareTo(
            b.preRelease.size
        )
    }
}
