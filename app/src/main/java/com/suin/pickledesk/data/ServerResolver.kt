package com.suin.pickledesk.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.URI
import java.net.URL
import kotlin.coroutines.coroutineContext

object ServerResolver {

  private fun hostOf(base: String): String? =
    runCatching { URI(base).host }.getOrNull()

  // 기존 단일 호스트 참조와의 호환성을 유지한다.
  val LAN_HOST: String = hostOf(Prefs.LAN_SERVER_URL)
    ?: Prefs.LAN_SERVER_URLS.firstNotNullOfOrNull { hostOf(it) }.orEmpty()

  private val lanHosts = Prefs.LAN_SERVER_URLS
    .mapNotNull { hostOf(it)?.lowercase() }
    .toSet()

  private const val LAN_TIMEOUT_MS = 3_000
  private const val REMOTE_TIMEOUT_MS = 5_000
  private const val NTFY_TIMEOUT_MS = 8_000

  private const val CACHE_TTL_MS =
    30 * 60 * 1000L

  /**
   * 새 터널 주소를 자동으로 찾을 ntfy 토픽(선택).
   * 토픽이 비어 있으면 이 단계를 건너뛴다.
   */
  private val NTFY_URL: String =
    if (Prefs.DEFAULT_NTFY_TOPIC.isBlank()) {
      ""
    } else {
      "https://ntfy.sh/" +
        Prefs.DEFAULT_NTFY_TOPIC +
        "/json?poll=1&since=all"
    }

  /** ntfy 보고 중 어느 PC 를 우선할지. 비어 있으면 최신 메시지를 그대로 쓴다. */
  private val HOST_PATTERN: Regex? =
    if (Prefs.DEFAULT_NTFY_HOST.isBlank()) {
      null
    } else {
      Regex(
        "\\bhost\\s*:\\s*" +
          Regex.escape(Prefs.DEFAULT_NTFY_HOST) +
          "\\b",
        RegexOption.IGNORE_CASE
      )
    }

  private val TUNNEL_PATTERN = Regex(
    """\burl\s*:\s*(https://[a-z0-9-]+\.trycloudflare\.com)(?=\s|$)""",
    RegexOption.IGNORE_CASE
  )

  data class ResolvedStatus(
    val json: String,
    val baseUrl: String,
    val statusUrl: String
  )

  /**
   * HTTPS 또는 지정된 LAN 호스트만 허용한다.
   */
  internal fun isAllowedUrl(url: URL): Boolean {
    if (url.host.isNullOrBlank() ||
      url.userInfo != null ||
      url.ref != null
    ) {
      return false
    }

    return url.protocol.equals(
      "https",
      ignoreCase = true
    ) || (
      url.protocol.equals(
        "http",
        ignoreCase = true
      ) &&
        url.host.lowercase() in lanHosts
      )
  }

  /**
   * 서버 base 주소를 검증하고 정규화한다.
   */
  private fun normalizeBase(
    value: String
  ): String {
    val uri = URI(value.trim())

    require(
      uri.isAbsolute &&
        !uri.host.isNullOrBlank() &&
        uri.userInfo == null &&
        uri.fragment == null &&
        uri.rawQuery == null
    ) {
      "Invalid server base URL"
    }

    require(isAllowedUrl(uri.toURL())) {
      "HTTPS or trusted LAN URL is required"
    }

    return buildString {
      append(
        if (uri.scheme.equals(
            "https",
            ignoreCase = true
          )
        ) {
          "https"
        } else {
          "http"
        }
      )

      append("://")
      append(uri.rawAuthority)
      append(uri.rawPath.orEmpty().trimEnd('/'))
    }
  }

  /**
   * status.json 주소에서 서버 base 주소를 추출한다.
   *
   * https://example.com/status.json
   * -> https://example.com
   *
   * https://example.com/desk/status.json
   * -> https://example.com/desk
   */
  private fun statusToBase(
    statusUrl: String
  ): String {
    val uri = URI(statusUrl)

    val basePath = uri.rawPath.orEmpty()
      .substringBeforeLast('/', "")
      .trimEnd('/')

    return normalizeBase(
      "${uri.scheme}://${uri.rawAuthority}$basePath"
    )
  }

  /**
   * 유효하지 않은 캐시 주소는 무시한다.
   */
  private fun validBaseOrNull(
    value: String?
  ): String? {
    if (value.isNullOrBlank()) {
      return null
    }

    return try {
      normalizeBase(value)
    } catch (_: Exception) {
      null
    }
  }

  /**
   * 30분 이내에 성공한 서버 주소만 반환한다.
   */
  private fun freshCachedBase(
    prefs: Prefs
  ): String? {
    val cachedAt = prefs.resolvedBaseAt

    if (cachedAt <= 0L) {
      return null
    }

    val age = System.currentTimeMillis() - cachedAt

    if (age !in 0L..CACHE_TTL_MS) {
      return null
    }

    return validBaseOrNull(
      prefs.resolvedBaseUrl
    )
  }

  /**
   * CCTV 등에서 마지막으로 확인된 서버 주소를 사용한다.
   *
   * 성공 이력이 없으면 내장 기본 주소를 사용한다.
   * 네트워크 요청은 수행하지 않는다.
   */
  fun currentBase(
    prefs: Prefs
  ): String {
    return validBaseOrNull(
      prefs.resolvedBaseUrl
    ) ?: Prefs.DEFAULT_SERVER_URL
  }

  /**
   * 서버 base 주소와 API 경로를 결합한다.
   */
  fun apiUrl(
    base: String,
    path: String
  ): String {
    require(base.isNotBlank()) {
      "Server URL is not configured"
    }

    require(path.isNotBlank()) {
      "API path is required"
    }

    require(
      !path.startsWith("//") &&
        !path.contains('\\')
    ) {
      "Invalid API path"
    }

    val normalized = normalizeBase(base)

    return normalized + "/" + path.trimStart('/')
  }

  /**
   * ntfy NDJSON 메시지에서 최신 터널 주소를 추출한다.
   *
   * 1. 지정된 PC의 host가 포함된 최신 메시지
   * 2. 그 외 최신 URL 메시지
   */
  private fun fetchNtfyBase(): String? {
    val raw = HttpClient.get(
      url = NTFY_URL,
      apiToken = "",
      timeoutMs = NTFY_TIMEOUT_MS,
      requireOk = true
    )

    var latestFallback: String? = null

    for (line in raw.lines().asReversed()) {
      if (line.isBlank()) {
        continue
      }

      val message = try {
        val json = JSONObject(line)

        val event = json.optString("event")

        if (event.isNotBlank() &&
          event != "message"
        ) {
          continue
        }

        json.optString("message", "")

      } catch (_: Exception) {
        continue
      }

      val match = TUNNEL_PATTERN.find(message)
        ?: continue

      val base = validBaseOrNull(
        match.groupValues[1]
      ) ?: continue

      if (HOST_PATTERN != null &&
        HOST_PATTERN.containsMatchIn(message)
      ) {
        return base
      }

      if (latestFallback == null) {
        latestFallback = base
      }
    }

    return latestFallback
  }

  /**
   * 서버 후보를 순서대로 확인한다.
   *
   * 첫 HTTP 200 응답을 성공으로 처리하고,
   * 성공한 서버 주소와 시각을 저장한다.
   */
  suspend fun resolveStatus(
    prefs: Prefs
  ): ResolvedStatus = resolveCandidates(prefs, httpsOnly = false)

  internal suspend fun resolveHttps(prefs: Prefs): ResolvedStatus =
    resolveCandidates(prefs, httpsOnly = true)

  private suspend fun resolveCandidates(
    prefs: Prefs,
    httpsOnly: Boolean
  ): ResolvedStatus {
    return withContext(Dispatchers.IO) {
      val token = prefs.apiToken
      val attemptedUrls = mutableSetOf<String>()

      var lastError: Exception? = null

      suspend fun tryCandidate(
        base: String,
        customStatusUrl: String? = null
      ): ResolvedStatus? {
        coroutineContext.ensureActive()

        return try {
          val normalizedBase = normalizeBase(base)

          if (httpsOnly && !normalizedBase.startsWith("https://")) {
            return null
          }

          val statusUrl = customStatusUrl
            ?: apiUrl(
              normalizedBase,
              "/status.json"
            )

          if (!attemptedUrls.add(statusUrl)) {
            return null
          }

          val parsedUrl = URL(statusUrl)

          val timeout = if (
            parsedUrl.protocol.equals(
              "http",
              ignoreCase = true
            ) &&
            parsedUrl.host.lowercase() in lanHosts
          ) {
            LAN_TIMEOUT_MS
          } else {
            REMOTE_TIMEOUT_MS
          }

          val raw = HttpClient.get(
            url = statusUrl,
            apiToken = token,
            timeoutMs = timeout,
            requireOk = true
          )

          coroutineContext.ensureActive()

          prefs.saveResolvedBase(
            baseUrl = normalizedBase,
            resolvedAt = System.currentTimeMillis()
          )

          ResolvedStatus(
            json = raw,
            baseUrl = normalizedBase,
            statusUrl = statusUrl
          )

        } catch (e: CancellationException) {
          throw e

        } catch (e: Exception) {
          coroutineContext.ensureActive()
          lastError = e
          null
        }
      }

      // 1. 사용자가 직접 설정한 HTTPS 주소
      val manualStatusUrl = try {
        Prefs.normalizeStatusUrl(
          prefs.statusUrl
        ).takeIf {
          it != Prefs.DEFAULT_STATUS_URL
        }

      } catch (e: Exception) {
        lastError = e
        null
      }

      if (manualStatusUrl != null) {
        val manualBase = try {
          statusToBase(manualStatusUrl)

        } catch (e: Exception) {
          lastError = e
          null
        }

        if (manualBase != null) {
          val result = tryCandidate(
            base = manualBase,
            customStatusUrl = manualStatusUrl
          )

          if (result != null) {
            return@withContext result
          }
        }
      }

      // 2. 집 내부 LAN 주소(설정한 경우에만)
      if (!httpsOnly) {
        for (base in Prefs.LAN_SERVER_URLS) {
          tryCandidate(base)?.let { return@withContext it }
        }
      }

      // 3. 빌드에 주입된 기본 서버 주소(local.properties DESK_SERVER_URL)
      if (Prefs.DEFAULT_SERVER_URL.isNotBlank()) {
        tryCandidate(
          Prefs.DEFAULT_SERVER_URL
        )?.let {
          return@withContext it
        }
      }

      // 4. 30분 이내 성공한 캐시 주소
      freshCachedBase(prefs)?.let { cachedBase ->
        tryCandidate(cachedBase)?.let {
          return@withContext it
        }
      }

      // 5. ntfy 에서 최신 터널 주소 조회(토픽을 설정한 경우에만)
      if (NTFY_URL.isNotBlank()) {
        coroutineContext.ensureActive()

        val discoveredBase = try {
          fetchNtfyBase()

        } catch (e: CancellationException) {
          throw e

        } catch (e: Exception) {
          coroutineContext.ensureActive()
          lastError = e
          null
        }

        coroutineContext.ensureActive()

        if (discoveredBase != null) {
          tryCandidate(discoveredBase)?.let {
            return@withContext it
          }
        }
      }

      // 기존 StatusRepository의 캐시 폴백으로 전달
      throw IOException(
        "All server candidates failed",
        lastError
      )
    }
  }
}
