package com.suin.pickledesk.data

import android.content.Context
import com.suin.pickledesk.BuildConfig
import java.net.URI

class Prefs(context: Context) {

  companion object {

    /**
     * local.properties(DESK_SERVER_URL)에서 주입된 기본 서버 주소.
     *
     * 저장소에는 실제 주소가 들어가지 않는다. 비어 있으면
     * 앱은 설정 화면에서 입력한 주소만 사용한다.
     */
    val DEFAULT_SERVER_URL: String =
      BuildConfig.DEFAULT_SERVER_URL.trim().trimEnd('/')

    val DEFAULT_STATUS_URL: String =
      if (DEFAULT_SERVER_URL.isBlank()) {
        ""
      } else {
        DEFAULT_SERVER_URL + "/status.json"
      }

    /** 집 PC LAN 주소(선택). 비어 있으면 LAN 후보를 건너뛴다. */
    val LAN_SERVER_URL: String =
      BuildConfig.DEFAULT_LAN_SERVER_URL.trim().trimEnd('/')

    val LAN_SERVER_URLS: List<String> =
      (BuildConfig.DEFAULT_LAN_SERVER_URLS.split(',') + LAN_SERVER_URL)
        .map { it.trim().trimEnd('/') }
        .filter { it.isNotBlank() }
        .distinct()

    val HOME_SSID: String = BuildConfig.DEFAULT_HOME_SSID.trim()

    /** 홈서버 API 토큰(선택). 비어 있으면 인증 헤더 없이 읽기만 한다. */
    val DEFAULT_API_TOKEN: String =
      BuildConfig.DEFAULT_API_TOKEN.trim()

    /** 새 터널 주소를 알려 주는 ntfy 비공개 토픽(선택). */
    val DEFAULT_NTFY_TOPIC: String =
      BuildConfig.DEFAULT_NTFY_TOPIC.trim()

    /** ntfy 메시지 중 우선할 PC 호스트 이름(선택). */
    val DEFAULT_NTFY_HOST: String =
      BuildConfig.DEFAULT_NTFY_HOST.trim()

    private const val KEY_API_TOKEN =
      "api_token"

    private const val KEY_STATUS_URL =
      "status_url"

    private const val KEY_CACHE_JSON =
      "cache_json"

    private const val KEY_CACHE_TIME =
      "cache_time"

    private const val KEY_CACHE_URL =
      "cache_url"

    private const val KEY_RESOLVED_BASE_URL =
      "resolved_base_url"

    private const val KEY_RESOLVED_BASE_AT =
      "resolved_base_at"

    private const val KEY_SPOTIFY_CLIENT_ID =
      "spotify_client_id"

    private const val KEY_SPOTIFY_ACCESS_TOKEN =
      "spotify_access_token"

    private const val KEY_SPOTIFY_REFRESH_TOKEN =
      "spotify_refresh_token"

    private const val KEY_SPOTIFY_EXPIRES_AT =
      "spotify_expires_at"

    private const val KEY_SPOTIFY_CODE_VERIFIER =
      "spotify_code_verifier"

    private const val KEY_SENSOR_ENABLED_PREFIX =
      "sensor_enabled_"

    private const val KEY_TRANSIT_SEOUL_API_KEY =
      "transit_seoul_api_key"

    private const val KEY_TRANSIT_SEOUL_BUS_API_KEY =
      "transit_seoul_bus_api_key"

    private const val KEY_TRANSIT_SUBWAY_API_KEY =
      "transit_subway_api_key"

    private const val KEY_TRANSIT_PUBLIC_API_KEY =
      "transit_public_api_key"

    fun normalizeStatusUrl(
      value: String
    ): String {
      val input = value.trim().ifBlank {
        DEFAULT_STATUS_URL
      }

      require(input.isNotBlank()) {
        "status.json URL is not configured"
      }

      val uri = URI(input)

      require(
        uri.scheme.equals(
          "https",
          ignoreCase = true
        ) &&
          !uri.host.isNullOrBlank() &&
          uri.userInfo == null &&
          uri.fragment == null
      ) {
        "A valid HTTPS URL is required"
      }

      val path = uri.rawPath.orEmpty()
        .trimEnd('/')

      val statusPath = if (
        path.endsWith(
          ".json",
          ignoreCase = true
        )
      ) {
        path
      } else {
        "$path/status.json"
      }

      return buildString {
        append("https://")
        append(uri.rawAuthority)
        append(statusPath)

        uri.rawQuery?.let {
          append('?')
          append(it)
        }
      }
    }
  }

  private val settings = context.applicationContext
    .getSharedPreferences(
      "pickle_desk_settings",
      Context.MODE_PRIVATE
    )

  private val cache = context.applicationContext
    .getSharedPreferences(
      "pickle_desk_cache",
      Context.MODE_PRIVATE
    )

  private val checklist = context.applicationContext
    .getSharedPreferences(
      "pickle_desk_checklist",
      Context.MODE_PRIVATE
    )

  var statusUrl: String
    get() = settings.getString(
      KEY_STATUS_URL,
      DEFAULT_STATUS_URL
    ).orEmpty().trim().ifBlank {
      DEFAULT_STATUS_URL
    }.let { stored ->
      if (stored.contains("raw.githubusercontent.com/")) {
        DEFAULT_STATUS_URL
      } else {
        stored
      }
    }

    set(value) {
      settings.edit()
        .putString(
          KEY_STATUS_URL,
          value.trim()
        )
        .apply()
    }

  var apiToken: String
    get() = settings.getString(
      KEY_API_TOKEN,
      ""
    ).orEmpty().trim().ifBlank {
      DEFAULT_API_TOKEN
    }

    set(value) {
      settings.edit()
        .putString(
          KEY_API_TOKEN,
          value.trim()
        )
        .apply()
    }

  fun saveCache(
    json: String,
    fetchedAt: Long,
    url: String
  ) {
    cache.edit()
      .putString(KEY_CACHE_JSON, json)
      .putLong(KEY_CACHE_TIME, fetchedAt)
      .putString(KEY_CACHE_URL, url)
      .apply()
  }

  fun getCachedJson(): String? {
    return cache.getString(KEY_CACHE_JSON, null)
  }

  fun getCachedTime(): Long {
    return cache.getLong(KEY_CACHE_TIME, 0L)
  }

  fun getCachedUrl(): String? {
    return cache.getString(KEY_CACHE_URL, null)
  }

  val resolvedBaseUrl: String?
    get() = cache.getString(
      KEY_RESOLVED_BASE_URL,
      null
    )

  val resolvedBaseAt: Long
    get() = cache.getLong(
      KEY_RESOLVED_BASE_AT,
      0L
    )

  fun saveResolvedBase(
    baseUrl: String,
    resolvedAt: Long
  ) {
    cache.edit()
      .putString(
        KEY_RESOLVED_BASE_URL,
        baseUrl.trim()
      )
      .putLong(
        KEY_RESOLVED_BASE_AT,
        resolvedAt
      )
      .apply()
  }

  var nightModeEnabled: Boolean
    get() = settings.getBoolean("night_mode_enabled", !android.os.Build.MODEL.startsWith("SM-"))
    set(value) { settings.edit().putBoolean("night_mode_enabled", value).apply() }
  var nightModeStart: String
    get() = settings.getString("night_mode_start", "23:30") ?: "23:30"
    set(value) { settings.edit().putString("night_mode_start", value).apply() }
  var nightModeEnd: String
    get() = settings.getString("night_mode_end", "06:00") ?: "06:00"
    set(value) { settings.edit().putString("night_mode_end", value).apply() }
  var nightModeBrightness: String
    get() = settings.getString("night_mode_brightness", "0.02") ?: "0.02"
    set(value) { settings.edit().putString("night_mode_brightness", value).apply() }

  // ------------------------------------------------------
  // Spotify
  // ------------------------------------------------------

  var spotifyClientId: String
    get() = settings.getString(
      KEY_SPOTIFY_CLIENT_ID,
      ""
    ).orEmpty().trim().ifBlank {
      BuildConfig.DEFAULT_SPOTIFY_CLIENT_ID.trim()
    }

    set(value) {
      settings.edit()
        .putString(
          KEY_SPOTIFY_CLIENT_ID,
          value.trim()
        )
        .apply()
    }

  var spotifyAccessToken: String
    get() = settings.getString(
      KEY_SPOTIFY_ACCESS_TOKEN,
      ""
    ).orEmpty()

    set(value) {
      settings.edit()
        .putString(
          KEY_SPOTIFY_ACCESS_TOKEN,
          value
        )
        .apply()
    }

  var spotifyRefreshToken: String
    get() = settings.getString(
      KEY_SPOTIFY_REFRESH_TOKEN,
      ""
    ).orEmpty()

    set(value) {
      settings.edit()
        .putString(
          KEY_SPOTIFY_REFRESH_TOKEN,
          value
        )
        .apply()
    }

  var spotifyExpiresAt: Long
    get() = settings.getLong(
      KEY_SPOTIFY_EXPIRES_AT,
      0L
    )

    set(value) {
      settings.edit()
        .putLong(KEY_SPOTIFY_EXPIRES_AT, value)
        .apply()
    }

  var spotifyCodeVerifier: String
    get() = settings.getString(
      KEY_SPOTIFY_CODE_VERIFIER,
      ""
    ).orEmpty()

    set(value) {
      settings.edit()
        .putString(
          KEY_SPOTIFY_CODE_VERIFIER,
          value
        )
        .apply()
    }

  fun clearSpotifyTokens() {
    settings.edit()
      .remove(KEY_SPOTIFY_ACCESS_TOKEN)
      .remove(KEY_SPOTIFY_REFRESH_TOKEN)
      .remove(KEY_SPOTIFY_EXPIRES_AT)
      .remove(KEY_SPOTIFY_CODE_VERIFIER)
      .apply()
  }

  // ------------------------------------------------------
  // Sensor utilization settings
  // ------------------------------------------------------

  /**
  * Returns whether utilization of a particular sensor
  * has been enabled by the user.
  *
  * All utilization features are disabled by default.
  */
  fun isSensorEnabled(
    sensorKey: String
  ): Boolean {
    return settings.getBoolean(
      KEY_SENSOR_ENABLED_PREFIX + sensorKey,
      false
    )
  }

  /**
  * Persists the utilization state of a sensor.
  */
  fun setSensorEnabled(
    sensorKey: String,
    enabled: Boolean
  ) {
    settings.edit()
      .putBoolean(
        KEY_SENSOR_ENABLED_PREFIX + sensorKey,
        enabled
      )
      .apply()
  }

  // ------------------------------------------------------
  // Checklist
  // ------------------------------------------------------

  /**
  * Returns the stored checklist state.
  */
  fun isChecked(
    key: String
  ): Boolean {
    return checklist.getBoolean(
      key,
      false
    )
  }

  /**
  * Persists a checklist item's checked state.
  */
  fun setChecked(
    key: String,
    checked: Boolean
  ) {
    checklist.edit()
      .putBoolean(
        key,
        checked
      )
      .apply()
  }

  // ------------------------------------------------------
  // Transit API keys
  // ------------------------------------------------------

  /**
   * 공공데이터포털(data.go.kr) 인증키.
   *
   * TAGO 버스 도착정보와 서울 버스(ws.bus.go.kr)에
   * 함께 사용한다. 저장값이 없으면 빌드 시 주입된
   * 기본 키를 사용한다.
   */
  var transitPublicApiKey: String
    get() = settings.getString(
      KEY_TRANSIT_PUBLIC_API_KEY,
      ""
    ).orEmpty().trim().ifBlank {
      BuildConfig.DEFAULT_PUBLIC_DATA_API_KEY.trim()
    }

    set(value) {
      settings.edit()
        .putString(
          KEY_TRANSIT_PUBLIC_API_KEY,
          value.trim()
        )
        .apply()
    }

  /**
   * 서울 버스(ws.bus.go.kr) 전용 키.
   *
   * 공공데이터포털 키와 같으므로 따로 입력하지 않아도
   * [transitPublicApiKey] 값을 그대로 사용한다.
   */
  var transitSeoulBusApiKey: String
    get() {
      val stored = settings.getString(
        KEY_TRANSIT_SEOUL_BUS_API_KEY,
        ""
      ).orEmpty().trim()

      return stored.ifBlank {
        transitPublicApiKey
      }
    }

    set(value) {
      settings.edit()
        .putString(
          KEY_TRANSIT_SEOUL_BUS_API_KEY,
          value.trim()
        )
        .apply()
    }

  /**
   * 서울 지하철(swopenapi.seoul.go.kr) 전용 키.
   *
   * 서울 열린데이터광장의 실시간 지하철 인증키다.
   * 이전 버전의 서울 버스/지하철 공용 저장값이 있으면
   * 마이그레이션을 위해 그것을 먼저 사용한다.
   */
  var transitSubwayApiKey: String
    get() {
      val stored = settings.getString(
        KEY_TRANSIT_SUBWAY_API_KEY,
        ""
      ).orEmpty().trim()

      if (stored.isNotBlank()) {
        return stored
      }

      val legacy = settings.getString(
        KEY_TRANSIT_SEOUL_API_KEY,
        ""
      ).orEmpty().trim()

      if (legacy.isNotBlank()) {
        return legacy
      }

      return BuildConfig.DEFAULT_SEOUL_SUBWAY_API_KEY
        .trim()
    }

    set(value) {
      settings.edit()
        .putString(
          KEY_TRANSIT_SUBWAY_API_KEY,
          value.trim()
        )
        .apply()
    }

  // ---------------------------------------------------------
  // App updater
  // ---------------------------------------------------------

  /** 마지막으로 GitHub Releases 를 확인한 시각(ms). */
  var updateLastCheckedAt: Long
    get() = settings.getLong(
      "update_last_checked_at",
      0L
    )

    set(value) {
      settings.edit()
        .putLong("update_last_checked_at", value)
        .apply()
    }

  /** 마지막 업데이트 조회 결과 JSON(버전·주소·크기). */
  var updateReleaseJson: String?
    get() = settings.getString(
      "update_release_json",
      null
    )

    set(value) {
      settings.edit()
        .putString("update_release_json", value)
        .apply()
    }
}
