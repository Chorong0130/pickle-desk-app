package com.suin.pickledesk.data

import android.net.Network
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * status.json 부분 수정 결과.
 */
sealed interface SaveOutcome {

  data class Success(
    val raw: String,
    val data: StatusData
  ) : SaveOutcome

  data class Failure(
    val message: String
  ) : SaveOutcome
}

/**
 * 집 PC 홈서버의 status.json을 읽어 일부 필드만 바꿔
 * POST /api/status 로 저장한다.
 */
class StatusEditor(
  private val prefs: Prefs
) {

  companion object {

    private const val TIMEOUT_MS = 10_000

    private const val MAX_RESPONSE_BYTES =
      1024 * 1024

    private val editMutex = Mutex()
  }

  suspend fun edit(
    mutate: (JSONObject) -> Unit
  ): SaveOutcome = withContext(Dispatchers.IO) {

    editMutex.withLock {

      try {
        val resolved =
          ServerResolver.resolveStatus(prefs)

        val root = JSONObject(resolved.json)

        mutate(root)

        val endpoint =
          resolved.baseUrl.trimEnd('/') +
            "/api/status"

        val response = postStatus(
          url = endpoint,
          token = prefs.apiToken,
          raw = root.toString()
        )

        val parsed =
          StatusParser.parse(response)

        prefs.saveCache(
          json = response,
          fetchedAt = System.currentTimeMillis(),
          url = resolved.statusUrl
        )

        SaveOutcome.Success(
          raw = response,
          data = parsed
        )

      } catch (e: CancellationException) {

        throw e

      } catch (e: HttpStatusException) {

        SaveOutcome.Failure(
          "저장이 거부되었어요 (HTTP ${e.code})"
        )

      } catch (e: IllegalArgumentException) {

        SaveOutcome.Failure(
          e.message ?: "입력값을 확인해 주세요"
        )

      } catch (e: JSONException) {

        SaveOutcome.Failure(
          "서버 데이터 형식이 올바르지 않아요"
        )

      } catch (e: ResponseSizeException) {

        SaveOutcome.Failure(
          "서버 응답이 너무 커요"
        )

      } catch (e: Exception) {

        SaveOutcome.Failure(
          "서버에 연결하지 못했어요"
        )
      }
    }
  }

  internal suspend fun reportHome(
    base: String,
    network: Network?
  ) = editMutex.withLock {
    val token = prefs.apiToken.trim()
    require(token.isNotEmpty())
    val endpoint = ServerResolver.apiUrl(base, "/api/status")
    val raw = HttpClient.get(
      url = endpoint,
      apiToken = token,
      timeoutMs = 5_000,
      requireOk = true,
      network = network
    )
    val root = JSONObject(raw)
    val response = if (root.opt("phone_at_home") == true) {
      raw
    } else {
      root.remove("deviceSchedule")
      root.remove("cctv")
      root.put("phone_at_home", true)
      postStatus(endpoint, token, root.toString(), network)
    }
    check(JSONObject(response).opt("phone_at_home") == true)
    StatusParser.parse(response)
    prefs.saveCache(
      json = response,
      fetchedAt = System.currentTimeMillis(),
      url = ServerResolver.apiUrl(base, "/status.json")
    )
  }

  private fun postStatus(
    url: String,
    token: String,
    raw: String,
    network: Network? = null
  ): String {

    val parsedUrl = URL(url)

    require(ServerResolver.isAllowedUrl(parsedUrl)) {
      "허용되지 않은 서버 주소예요"
    }

    val body = raw.toByteArray(Charsets.UTF_8)

    val connection = (network?.openConnection(parsedUrl, Proxy.NO_PROXY)
      ?: parsedUrl.openConnection()) as HttpURLConnection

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

      connection.setRequestProperty(
        "Accept",
        "application/json"
      )

      connection.setRequestProperty(
        "Authorization",
        "Bearer ${token.trim()}"
      )

      connection.setRequestProperty(
        "Cache-Control",
        "no-cache"
      )

      // 실제 UTF-8 바이트 길이를
      // HTTP Content-Length로 지정한다.
      connection.setFixedLengthStreamingMode(
        body.size
      )

      connection.outputStream.use { stream ->
        stream.write(body)
        stream.flush()
      }

      val responseCode =
        connection.responseCode

      if (responseCode !in 200..299) {
        throw HttpStatusException(responseCode)
      }

      return connection.inputStream.use { stream ->

        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8192)

        while (true) {
          val count = stream.read(buffer)

          if (count == -1) {
            break
          }

          if (
            output.size() + count >
              MAX_RESPONSE_BYTES
          ) {
            throw ResponseSizeException()
          }

          output.write(buffer, 0, count)
        }

        String(
          output.toByteArray(),
          Charsets.UTF_8
        )
      }

    } finally {

      connection.disconnect()
    }
  }

  private class HttpStatusException(
    val code: Int
  ) : IOException("HTTP $code")

  private class ResponseSizeException :
    IOException("Response exceeds 1 MiB")
}

/**
 * 일정 추가 또는 수정.
 *
 * index == null 이면 추가, 아니면 그 항목을 교체한다.
 * keepTransit == true 면 기존 transit 객체를 그대로 둔다.
 */
fun setScheduleItem(
  root: JSONObject,
  index: Int?,
  date: String,
  title: String,
  sub: String,
  keepTransit: Boolean,
  transit: JSONObject? = null
) {

  val cleanDate = date.trim()
  val cleanTitle = title.trim()
  val cleanSub = sub.trim()

  require(isValidScheduleDate(cleanDate)) {
    "일정 날짜 형식이 올바르지 않아요"
  }

  require(cleanTitle.isNotBlank()) {
    "일정 제목을 입력해 주세요"
  }

  require(index == null || index >= 0) {
    "잘못된 일정 번호예요"
  }

  val schedule = getStatusArray(
    root = root,
    key = "schedule",
    create = index == null
  )

  val item = if (index == null) {

    JSONObject()

  } else {

    require(index in 0 until schedule.length()) {
      "존재하지 않는 일정이에요"
    }

    val existing = schedule.optJSONObject(index)

    requireNotNull(existing) {
      "일정 데이터 형식이 올바르지 않아요"
    }

    // 기존 일정의 알 수 없는 확장 필드도 유지한다.
    JSONObject(existing.toString())
  }

  item.put("date", cleanDate)
  item.put("title", cleanTitle)
  item.put("sub", cleanSub)

  if (keepTransit && index != null) {

    // 기존 transit 객체를 그대로 유지한다.

  } else if (transit != null) {

    item.put("transit", JSONObject(transit.toString()))

  } else {

    item.remove("transit")
  }

  if (index == null) {

    schedule.put(item)

  } else {

    schedule.put(index, item)
  }
}

/**
 * 지정한 서버 일정 삭제.
 */
fun removeScheduleItem(
  root: JSONObject,
  index: Int
) {

  val schedule = getStatusArray(
    root = root,
    key = "schedule",
    create = false
  )

  require(index in 0 until schedule.length()) {
    "존재하지 않는 일정이에요"
  }

  schedule.remove(index)
}

/**
 * 자동 기상 알람 서버 설정.
 */
fun setWakeAlarm(
  root: JSONObject,
  enabled: Boolean,
  prepMinutes: Int,
  updatedBy: String
) {

  require(prepMinutes in 1..240) {
    "준비시간은 1~240분이어야 해요"
  }

  require(updatedBy.isNotBlank()) {
    "수정자 정보가 비어 있어요"
  }

  val alarm = getStatusObject(root, "wakeAlarm")

  alarm.put("enabled", enabled)
  alarm.put("prepMinutes", prepMinutes)
  alarm.put("updatedBy", updatedBy.trim())
  alarm.put("updatedAt", statusEditorTimestamp())
}

/**
 * 기존 금전 정보 항목 수정.
 */
fun setMoneyItem(
  root: JSONObject,
  index: Int,
  label: String,
  value: String
) {

  require(label.isNotBlank()) {
    "금전 항목 이름을 입력해 주세요"
  }

  require(value.isNotBlank()) {
    "금전 항목 값을 입력해 주세요"
  }

  val money = getStatusArray(
    root = root,
    key = "money",
    create = false
  )

  require(index in 0 until money.length()) {
    "존재하지 않는 금전 항목이에요"
  }

  val existing = money.optJSONObject(index)

  requireNotNull(existing) {
    "금전 데이터 형식이 올바르지 않아요"
  }

  val item = JSONObject(existing.toString())

  item.put("label", label.trim())
  item.put("value", value.trim())

  money.put(index, item)
}

/**
 * 이동 탭 설정 수정. null 이면 그 필드는 유지한다.
 */
fun setTransitSettings(
  root: JSONObject,
  home: String?,
  memo: String?,
  favoritesJson: String?
) {

  val favorites = favoritesJson?.let { raw ->

    val array = try {

      JSONArray(raw)

    } catch (e: JSONException) {

      throw IllegalArgumentException(
        "즐겨찾기는 JSON 배열이어야 해요"
      )
    }

    for (index in 0 until array.length()) {

      require(array.optJSONObject(index) != null) {
        "즐겨찾기 항목 형식이 올바르지 않아요"
      }
    }

    array
  }

  val transit = getStatusObject(root, "transit")

  if (home != null) {
    transit.put("home", home.trim())
  }

  if (memo != null) {
    transit.put("memo", memo.trim())
  }

  if (favorites != null) {
    transit.put("favorites", favorites)
  }
}

private fun getStatusArray(
  root: JSONObject,
  key: String,
  create: Boolean
): JSONArray {

  val existing = root.optJSONArray(key)

  if (existing != null) {
    return existing
  }

  require(root.isNull(key)) {
    "$key 데이터 형식이 올바르지 않아요"
  }

  require(create) {
    "존재하지 않는 항목이에요"
  }

  return JSONArray().also {
    root.put(key, it)
  }
}

private fun getStatusObject(
  root: JSONObject,
  key: String
): JSONObject {

  val existing = root.optJSONObject(key)

  if (existing != null) {
    return existing
  }

  require(root.isNull(key)) {
    "$key 데이터 형식이 올바르지 않아요"
  }

  return JSONObject().also {
    root.put(key, it)
  }
}

private fun isValidScheduleDate(
  value: String
): Boolean {

  val pattern = Regex(
    """^(\d{1,2})/(\d{1,2})\s*(?:\([월화수목금토일]\)|[월화수목금토일])$"""
  )

  val match =
    pattern.matchEntire(value)
      ?: return false

  val month =
    match.groupValues[1].toIntOrNull()
      ?: return false

  val day =
    match.groupValues[2].toIntOrNull()
      ?: return false

  if (month !in 1..12) {
    return false
  }

  val maxDays = intArrayOf(
    31, 29, 31, 30,
    31, 30, 31, 31,
    30, 31, 30, 31
  )

  return day in 1..maxDays[month - 1]
}

private fun statusEditorTimestamp(): String {

  return SimpleDateFormat(
    "yyyy-MM-dd'T'HH:mm:ss.SSSXXX",
    Locale.US
  ).apply {

    timeZone = TimeZone.getDefault()

  }.format(Date())
}
