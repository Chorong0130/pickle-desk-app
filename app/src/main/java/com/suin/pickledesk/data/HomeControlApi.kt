package com.suin.pickledesk.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

internal class HomeControlApi(private val prefs: Prefs) {
    private val token: String
        get() = prefs.apiToken.trim().also {
            require(it.isNotEmpty()) { "API 토큰이 필요합니다." }
        }

    // Pin the endpoint and credential for a viewer/producer session.
    internal class Session(private val base: String, private val token: String) {
        private fun endpoint(path: String): URL = URL(
            ServerResolver.apiUrl(base, path)
        ).also {
            require(ServerResolver.isAllowedUrl(it)) { "허용되지 않은 서버 주소" }
        }

        private fun checked(json: JSONObject): JSONObject = json.also {
            if (!it.optBoolean("ok", false)) throw IOException("서버 요청 실패")
        }

        suspend fun get(path: String, requireOk: Boolean = true): JSONObject = withContext(Dispatchers.IO) {
            val url = endpoint(path)
            val result = JSONObject(HttpClient.get(url.toString(), token, 4000, requireOk))
            if (requireOk || result.has("ok")) checked(result) else result
        }

        private fun exchange(path: String, body: JSONObject? = null): ByteArray? {
            val connection = endpoint(path).openConnection() as HttpURLConnection
            try {
                connection.requestMethod = if (body == null) "GET" else "POST"
                connection.connectTimeout = 4000
                connection.readTimeout = 4000
                connection.instanceFollowRedirects = false
                connection.useCaches = false
                connection.setRequestProperty("Authorization", "Bearer $token")
                connection.setRequestProperty("Cache-Control", "no-store")
                connection.setRequestProperty("Accept", if (body == null) "image/jpeg" else "application/json")
                if (body != null) {
                    val bytes = body.toString().toByteArray(Charsets.UTF_8)
                    require(bytes.size <= 1024 * 1024) { "요청 크기 1MB 초과" }
                    connection.doOutput = true
                    connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                    connection.setFixedLengthStreamingMode(bytes.size)
                    connection.outputStream.use { it.write(bytes) }
                }
                val code = connection.responseCode
                if (body == null && code == 404) return null
                if (code !in 200..299) throw HomeHttpException(code)
                val limit = if (body == null) 1024 * 1024 else 65536
                return connection.inputStream.use { stream ->
                    val out = ByteArrayOutputStream()
                    val buffer = ByteArray(8192)
                    while (true) {
                        val n = stream.read(buffer)
                        if (n < 0) break
                        if (out.size() + n > limit) throw IOException("응답 크기 제한 초과")
                        out.write(buffer, 0, n)
                    }
                    out.toByteArray()
                }
            } finally {
                connection.disconnect()
            }
        }

        suspend fun post(path: String, body: JSONObject = JSONObject()): JSONObject =
            withContext(Dispatchers.IO) {
                val raw = requireNotNull(exchange(path, body))
                checked(JSONObject(String(raw, Charsets.UTF_8)))
            }

        suspend fun request(viewer: String) = post("/api/cctv/live/request",
            JSONObject().put("ttl", 45).put("viewer", viewer))
        suspend fun stop() = post("/api/cctv/live/stop")
        suspend fun status() = get("/api/cctv/live/status")
        suspend fun frame(bytes: ByteArray, timestamp: Long) = withContext(Dispatchers.IO) {
            post("/api/cctv/live/frame", JSONObject()
                .put("imageBase64", Base64.encodeToString(bytes, Base64.NO_WRAP))
                .put("timestamp", timestamp))
        }
        suspend fun latest(): Bitmap? = withContext(Dispatchers.IO) {
            val bytes = exchange("/api/cctv/live/latest.jpg") ?: return@withContext null
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            require(bounds.outWidth in 1..4096 && bounds.outHeight in 1..4096 &&
                bounds.outWidth.toLong() * bounds.outHeight <= 8_000_000L) { "잘못된 JPEG 크기" }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                ?: throw IOException("JPEG 디코딩 실패")
        }
        suspend fun events(since: Long) = get("/api/cctv/events?since=$since&limit=20")
        suspend fun pcStatus() = get("/api/pc/status", requireOk = false)
        suspend fun monitorOff() = post("/api/pc/monitor/off")
        suspend fun restart(dryRun: Boolean) = post("/api/pc/restart", JSONObject()
            .put("confirm", "RESTART").put("delay", 3).put("dryRun", dryRun))
    }

    fun session(): Session = Session(ServerResolver.currentBase(prefs), token)
}

internal class HomeHttpException(val code: Int) : IOException("HTTP $code")

internal fun parseServerTime(value: String): Long {
    value.toLongOrNull()?.let { return it }
    // Android 24/25 do not require java.time desugaring.
    val normalized = value.replace(Regex("(\\.\\d{3})\\d+"), "$1")
    for (pattern in listOf("yyyy-MM-dd'T'HH:mm:ss.SSSXXX", "yyyy-MM-dd'T'HH:mm:ssXXX")) {
        val parsed = runCatching {
            java.text.SimpleDateFormat(pattern, java.util.Locale.US).apply {
                isLenient = false
            }.parse(normalized)?.time
        }.getOrNull()
        if (parsed != null) return parsed
    }
    return 0L
}

internal fun serverIso(time: Long): String = java.text.SimpleDateFormat(
    "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", java.util.Locale.US
).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }.format(java.util.Date(time))
