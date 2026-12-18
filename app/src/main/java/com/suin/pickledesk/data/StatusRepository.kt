package com.suin.pickledesk.data

import android.content.Context
import android.net.Network
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URL
import kotlin.coroutines.coroutineContext

internal object HttpClient {

  private const val MAX_RESPONSE_CHARS = 1_000_000

  fun get(
    url: String,
    apiToken: String = "",
    timeoutMs: Int = 10_000,
    requireOk: Boolean = false,
    network: Network? = null
  ): String {
    val parsedUrl = URL(url)

    require(
      ServerResolver.isAllowedUrl(parsedUrl)
    ) {
      "HTTPS or trusted LAN URL is required"
    }

    val connection = (network?.openConnection(parsedUrl, Proxy.NO_PROXY)
      ?: parsedUrl.openConnection()) as HttpURLConnection

    try {
      connection.requestMethod = "GET"
      connection.connectTimeout = timeoutMs
      connection.readTimeout = timeoutMs
      connection.instanceFollowRedirects = false
      connection.useCaches = false

      connection.setRequestProperty(
        "Accept",
        "application/json"
      )

      connection.setRequestProperty(
        "User-Agent",
        "PickleDesk/1.0"
      )

      connection.setRequestProperty(
        "Cache-Control",
        "no-cache"
      )

      val token = apiToken.trim()

      if (token.isNotEmpty()) {
        connection.setRequestProperty(
          "Authorization",
          "Bearer $token"
        )
      }

      val responseCode = connection.responseCode

      val success = if (requireOk) {
        responseCode == HttpURLConnection.HTTP_OK
      } else {
        responseCode in 200..299
      }

      if (!success) {
        throw IOException("HTTP $responseCode")
      }

      return connection.inputStream
        .bufferedReader(Charsets.UTF_8)
        .use { reader ->
          val result = StringBuilder()
          val buffer = CharArray(4096)

          while (true) {
            val count = reader.read(buffer)

            if (count == -1) {
              break
            }

            result.append(buffer, 0, count)

            if (result.length > MAX_RESPONSE_CHARS) {
              throw IOException(
                "Response exceeds size limit"
              )
            }
          }

          result.toString()
        }

    } finally {
      connection.disconnect()
    }
  }
}

class StatusRepository(
  context: Context,
  private val prefs: Prefs
) {

  companion object {
    private const val TAG = "StatusRepository"

    const val REFRESH_INTERVAL_MS = 30_000L
  }

  private val appContext = context.applicationContext

  private val builtInData: StatusData by lazy {
    try {
      val raw = appContext.assets
        .open("status.example.json")
        .bufferedReader(Charsets.UTF_8)
        .use { it.readText() }

      StatusParser.parse(raw)

    } catch (e: Exception) {
      Log.e(TAG, "Built-in data failed", e)
      StatusData()
    }
  }

  fun loadLocal(): StatusSnapshot {
    val cachedJson = prefs.getCachedJson()

    if (!cachedJson.isNullOrBlank()) {
      try {
        return StatusSnapshot(
          data = StatusParser.parse(
            cachedJson,
            builtInData
          ),
          source = DataSource.CACHE,
          fetchedAt = prefs.getCachedTime()
        )

      } catch (e: Exception) {
        Log.w(TAG, "Cache parsing failed", e)
      }
    }

    return StatusSnapshot(
      data = builtInData,
      source = DataSource.BUILT_IN
    )
  }

  suspend fun refresh(): StatusSnapshot {
    return withContext(Dispatchers.IO) {
      try {
        val resolved = ServerResolver.resolveStatus(
          prefs
        )

        val url = resolved.statusUrl
        val raw = resolved.json

        val data = StatusParser.parse(
          raw,
          builtInData
        )

        coroutineContext.ensureActive()

        val fetchedAt = System.currentTimeMillis()

        prefs.saveCache(
          json = raw,
          fetchedAt = fetchedAt,
          url = url
        )

        StatusSnapshot(
          data = data,
          source = DataSource.REMOTE,
          fetchedAt = fetchedAt
        )

      } catch (e: CancellationException) {
        throw e

      } catch (e: Exception) {
        coroutineContext.ensureActive()

        Log.w(TAG, "Remote refresh failed", e)

        loadLocal()
      }
    }
  }
}
