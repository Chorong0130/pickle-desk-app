package com.suin.pickledesk.data

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URL

/**
 * 출발 시각(wakeAlarm.departure*) 상태를 홈서버로 즉시 올린다.
 *
 * 전체 status.json을 GET→POST로 교체하지 않고 전용
 * POST /api/wake-alarm 으로 wakeAlarm 객체만 원자적으로 병합한다.
 * S25U에서 입력해도 토스 프론트가 30초 폴링으로 같은 값을 받아
 * 출발 60분 전 알람을 스스로 무장(또는 건너뛴 날짜면 취소)할 수 있다.
 */
object WakeAlarmSync {

  sealed interface Result {
    data class Success(
      val info: NightDeparture.Info,
      val updatedAt: String = ""
    ) : Result

    data class Failure(
      val message: String
    ) : Result
  }

  private const val TIMEOUT_MS = 10_000
  private const val MAX_RESPONSE_BYTES = 512 * 1024

  suspend fun push(
    context: Context,
    prefs: Prefs,
    info: NightDeparture.Info,
    updatedBy: String
  ): Result = withContext(Dispatchers.IO) {
    try {
      val resolved = ServerResolver.resolveStatus(prefs)
      val endpoint = ServerResolver.apiUrl(
        resolved.baseUrl,
        "/api/wake-alarm"
      )
      val payload = JSONObject().apply {
        put("departureDate", if (info.departMillis > 0L) info.departureDate else "")
        put("departureTime", if (info.departMillis > 0L) info.departureTime else "")
        put("departMillis", if (info.departMillis > 0L) info.departMillis else 0L)
        put("skippedDate", if (info.skipped) info.skippedDate else "")
        put("updatedBy", updatedBy)
      }.toString()

      val raw = postJson(endpoint, prefs.apiToken.trim(), payload)
      val root = JSONObject(raw)
      if (!root.optBoolean("ok", false)) {
        throw IOException("wake-alarm rejected")
      }
      val wakeAlarm = root.optJSONObject("wakeAlarm")
      val serverInfo = NightDeparture.fromJson(wakeAlarm)
        ?: info.copy(pendingSync = false)
      Result.Success(
        info = serverInfo,
        updatedAt = wakeAlarm?.optString("updatedAt", "").orEmpty()
      )
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Result.Failure(e.message ?: "서버에 연결하지 못했어요")
    }
  }

  private fun postJson(
    url: String,
    token: String,
    raw: String
  ): String {
    val parsedUrl = URL(url)
    require(ServerResolver.isAllowedUrl(parsedUrl)) {
      "허용되지 않은 서버 주소예요"
    }

    val body = raw.toByteArray(Charsets.UTF_8)
    val connection = parsedUrl.openConnection(Proxy.NO_PROXY)
      as HttpURLConnection

    try {
      connection.requestMethod = "POST"
      connection.connectTimeout = TIMEOUT_MS
      connection.readTimeout = TIMEOUT_MS
      connection.instanceFollowRedirects = false
      connection.useCaches = false
      connection.doInput = true
      connection.doOutput = true
      connection.setRequestProperty(
        "Content-Type",
        "application/json; charset=UTF-8"
      )
      connection.setRequestProperty("Accept", "application/json")
      connection.setRequestProperty(
        "Authorization",
        "Bearer $token"
      )
      connection.setRequestProperty("Cache-Control", "no-cache")
      connection.setFixedLengthStreamingMode(body.size)

      connection.outputStream.use { stream ->
        stream.write(body)
        stream.flush()
      }

      val responseCode = connection.responseCode
      if (responseCode !in 200..299) {
        throw IOException("HTTP $responseCode")
      }

      return connection.inputStream.use { stream ->
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
          val count = stream.read(buffer)
          if (count == -1) break
          if (output.size() + count > MAX_RESPONSE_BYTES) {
            throw IOException("Response exceeds limit")
          }
          output.write(buffer, 0, count)
        }
        String(output.toByteArray(), Charsets.UTF_8)
      }
    } finally {
      connection.disconnect()
    }
  }
}
