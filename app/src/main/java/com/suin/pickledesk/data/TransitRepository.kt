package com.suin.pickledesk.data

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.UUID

enum class TransitProvider {
    SEOUL_BUS,
    TAGO_BUS,
    SEOUL_SUBWAY,
    GYEONGGI_BUS
}

enum class TransitStatus {
    IDLE,
    LOADING,
    OK,
    NO_KEY,
    NO_DATA,
    ERROR
}

data class FavoriteTransit(
    val id: String,
    val label: String,
    val provider: TransitProvider,
    val stopId: String,
    val stopName: String,
    val routeName: String,
    val direction: String,
    val keywords: List<String>,
    val destination: String,
    val cityCode: String = "25",
    val travelMinutes: Int = 0,
    val routeId: String = "",
    val stopSeq: Int = 0
)

data class TransitSearchResult(
    val label: String,
    val stopId: String,
    val stopName: String,
    val routeName: String,
    val provider: TransitProvider,
    val detail: String
)

data class TransitArrival(
    val routeName: String,
    val direction: String,
    val firstMessage: String,
    val secondMessage: String,
    val remainingStops: Int?,
    val matchKeys: List<String> = emptyList(),
    val minutesUntil: Long? = null,
    val stopsBefore: Int? = null,
    val lastStationName: String = "",
    val nextStationName: String = "",
    val sectionName: String = "",
    val vehicleLabel: String = ""
)

data class TransitStopState(
    val favoriteId: String,
    val arrivals: List<TransitArrival> = emptyList(),
    val status: TransitStatus = TransitStatus.IDLE,
    val message: String? = null,
    val updatedAt: Long = 0L
)

data class TransitTripBriefing(
    val eventId: Long,
    val eventTitle: String,
    val eventStartMillis: Long,
    val eventLocation: String,
    val minutesUntilStart: Long,
    val matched: List<FavoriteTransit>,
    val subtitle: String = "",
    val eventEndMillis: Long = 0L,
    val hasExplicitTime: Boolean = true,
    val plan: TransitPlan? = null,
    val travelMinutes: Int,
    val departMillis: Long,
    val minutesUntilDeparture: Long
)

data class TransitNextSchedule(
    val millis: Long,
    val dateLabel: String,
    val title: String,
    val timeLabel: String,
    val memo: String,
    val hasExplicitTime: Boolean
)

class TransitRepository(
    context: Context,
    private val prefs: Prefs
) {

    companion object {

        private const val TAG = "TransitRepository"

        private const val PREFS_NAME = "pickle_desk_transit"
        private const val KEY_FAVORITES_JSON = "favorites_json"
        private const val KEY_MIGRATED_DEFAULT_1120 = "migrated_default_1120_v3"

        // 집 앞 1120번 양방향 정류장 2곳 (서울버스 arsId 기준).
        private val DEFAULT_FAVORITES = listOf(
            FavoriteTransit(
                id = "default-1120-10298",
                label = "1120 · 창5동현대1차 → 삼양동입구",
                provider = TransitProvider.SEOUL_BUS,
                stopId = "10298",
                stopName = "창5동현대1차아파트",
                routeName = "1120",
                direction = "삼양동입구",
                keywords = emptyList(),
                destination = "창5동현대1차아파트",
                cityCode = "25"
            ),
            FavoriteTransit(
                id = "default-1120-10297",
                label = "1120 · 창5동현대 → 하계동",
                provider = TransitProvider.SEOUL_BUS,
                stopId = "10297",
                stopName = "창5동현대아파트",
                routeName = "1120",
                direction = "하계동",
                keywords = emptyList(),
                destination = "창5동현대아파트",
                cityCode = "25"
            )
        )

        private val scheduleDatePattern = Regex(
            """^(\d{1,2})/(\d{1,2})\s*(?:\([월화수목금토일](?:요일)?\)|[월화수목금토일](?:요일)?)?$"""
        )

        private val scheduleRangePattern = Regex(
            """(?<!\d)(\d{2}):(\d{2})\s*[~～〜–—-]\s*(\d{2}):(\d{2})(?!\d)"""
        )

        private const val CONNECT_TIMEOUT_MS = 5000
        private const val READ_TIMEOUT_MS = 5000

        private const val BRIEFING_WINDOW_MS =
            24L * 60L * 60L * 1000L

        private const val MAX_BRIEFINGS = 3

        // 이동 70분 + 여유 10분 기본 가정
        private const val DEFAULT_TRAVEL_MINUTES = 80

        private const val SEOUL_BUS_URL =
            "http://ws.bus.go.kr/api/rest/stationinfo/getStationByUid"

        private const val TAGO_BUS_URL =
            "https://apis.data.go.kr/1613000/ArvlInfoInqireService/" +
                "getSttnAcctoArvlPrearngeInfoList"

        // 경기도 버스 실시간 도착(경기버스정보 v2, 노선별 정류소 도착정보 항목).
        private const val GYEONGGI_BUS_ARRIVAL_URL =
            "https://apis.data.go.kr/6410000/busarrivalservice/v2/" +
                "getBusArrivalItemv2"

        private const val MESSAGE_GYEONGGI_ARRIVAL_AUTH =
            "경기도 버스 실시간 도착은 공공데이터포털에서 " +
                "'경기도 버스도착정보' 활용신청 후 표시됩니다."

        private const val SEOUL_SUBWAY_URL =
            "http://swopenapi.seoul.go.kr/api/subway"

        private const val MESSAGE_NO_KEY =
            "설정에서 API 키를 입력하면 실시간 도착 시간이 표시됩니다."

        private const val MESSAGE_NO_STOP =
            "정류장 ID(arsId)를 입력해 주세요."

        private const val MESSAGE_NO_DATA =
            "도착 예정 차량이 없습니다."

        private const val MESSAGE_ERROR =
            "실시간 정보를 불러오지 못했습니다. 잠시 후 다시 시도해 주세요."

        /*
         * HOME과 WATCH에서 서로 다른 TransitRepository 인스턴스를
         * 생성하더라도 즐겨찾기 수정 작업이 충돌하지 않도록 한다.
         */
        private val storageLock = Any()

        private val subwayLineNames = mapOf(
            "1001" to "1호선",
            "1002" to "2호선",
            "1003" to "3호선",
            "1004" to "4호선",
            "1005" to "5호선",
            "1006" to "6호선",
            "1007" to "7호선",
            "1008" to "8호선",
            "1009" to "9호선",
            "1063" to "경의중앙선",
            "1065" to "공항철도",
            "1067" to "경춘선",
            "1075" to "수인분당선",
            "1077" to "신분당선",
            "1092" to "우이신설선",
            "1032" to "GTX-A"
        )

        private val NON_ARRIVAL_KEYWORDS = listOf(
            "운행종료",
            "출발대기",
            "막차",
            "종료"
        )

        private val remainingStopsPatterns = listOf(
            Regex("""(\d+)\s*번째\s*전"""),
            Regex("""(\d+)\s*정거장\s*전"""),
            Regex("""(\d+)\s*정류장\s*전"""),
            Regex("""(\d+)\s*개\s*정거장\s*전"""),
            Regex("""(\d+)\s*개\s*정류장\s*전"""),
            Regex("""(\d+)\s*역\s*전""")
        )
    }

    private val appContext = context.applicationContext

    private val storage: SharedPreferences? = try {
        appContext.getSharedPreferences(
            PREFS_NAME,
            Context.MODE_PRIVATE
        )
    } catch (e: Exception) {
        Log.e(
            TAG,
            "즐겨찾기 저장소 초기화 실패: ${e.javaClass.simpleName}"
        )
        null
    }

    private val _favorites = MutableStateFlow(
        readFavoritesFromStorage() ?: emptyList()
    )

    val favorites: StateFlow<List<FavoriteTransit>> =
        _favorites.asStateFlow()

    /*
     * 다른 TransitRepository 인스턴스에서 즐겨찾기가 변경되면
     * 현재 인스턴스의 StateFlow에도 반영한다.
     *
     * SharedPreferences는 리스너를 약한 참조로 관리하므로
     * 현재 인스턴스에서 리스너에 대한 참조를 유지한다.
     */
    private val preferencesListener =
        SharedPreferences.OnSharedPreferenceChangeListener { _, key ->

            if (key == KEY_FAVORITES_JSON || key == null) {
                synchronized(storageLock) {
                    readFavoritesFromStorage()?.let { updated ->
                        _favorites.value = updated
                    }
                }
            }
        }

    init {
        synchronized(storageLock) {
            try {
                storage?.registerOnSharedPreferenceChangeListener(
                    preferencesListener
                )

                readFavoritesFromStorage()?.let { saved ->
                    _favorites.value = saved
                }
            } catch (e: Exception) {
                Log.e(
                    TAG,
                    "즐겨찾기 변경 감지 초기화 실패: ${e.javaClass.simpleName}"
                )
            }
        }
    }

    // ---------------------------------------------------------
    // Default favorites
    // ---------------------------------------------------------

    /*
     * 기본 즐겨찾기: 집 앞 1120번 양방향 정류장 2곳(10298·10297)을
     * 한 번만 자동 등록한다.
     *
     * 이미 저장된 즐겨찾기가 있으면 같은 정류장·노선(stopId+routeName)이
     * 없는 항목만 중복 없이 병합한다. 사용자가 직접 지운 뒤에는
     * 마이그레이션 플래그 때문에 다시 살아나지 않는다.
     */
    fun seedDefaultsIfNeeded() {

        synchronized(storageLock) {
            try {
                val preferences = storage ?: return

                val migrated = preferences.getBoolean(
                    KEY_MIGRATED_DEFAULT_1120,
                    false
                )

                if (!preferences.contains(KEY_FAVORITES_JSON)) {

                    if (saveFavoritesToStorage(DEFAULT_FAVORITES)) {
                        preferences.edit()
                            .putBoolean(KEY_MIGRATED_DEFAULT_1120, true)
                            .apply()
                    }
                    return
                }

                val saved = readFavoritesFromStorage()
                    ?: _favorites.value

                if (migrated) {
                    _favorites.value = saved
                    return
                }

                val merged = mergeDefaultFavorites(saved)

                if (merged != saved) {
                    if (!saveFavoritesToStorage(merged)) {
                        return
                    }
                } else {
                    _favorites.value = merged
                }

                preferences.edit()
                    .putBoolean(KEY_MIGRATED_DEFAULT_1120, true)
                    .apply()

            } catch (e: Exception) {
                Log.e(
                    TAG,
                    "기본 즐겨찾기 초기화 실패: ${e.javaClass.simpleName}"
                )
            }
        }
    }

    private fun mergeDefaultFavorites(
        current: List<FavoriteTransit>
    ): List<FavoriteTransit> {

        val result = current.toMutableList()
        var changed = false

        DEFAULT_FAVORITES.forEach { default ->
            val index = result.indexOfFirst { existing ->
                existing.stopId.trim() == default.stopId.trim() &&
                    normalizeMatchText(existing.routeName) ==
                    normalizeMatchText(default.routeName)
            }

            if (index < 0) {
                result.add(default)
                changed = true
                return@forEach
            }

            // 같은 정류장·노선이 이미 있으면 중복으로 추가하지 않고
            // 방면(삼양동입구/하계동)과 예전 방면이 들어 있던 라벨만 맞춘다.
            val existing = result[index]
            val labelHasCurrentDirection =
                normalizeMatchText(existing.label)
                    .contains(normalizeMatchText(default.direction))

            val updated = existing.copy(
                stopName = existing.stopName.ifBlank { default.stopName },
                direction = default.direction,
                destination = existing.destination.ifBlank {
                    default.destination
                },
                label = if (
                    existing.label.isBlank() ||
                    !labelHasCurrentDirection
                ) {
                    default.label
                } else {
                    existing.label
                }
            )

            if (updated != existing) {
                result[index] = updated
                changed = true
            }
        }

        return if (changed) result else current
    }

    // ---------------------------------------------------------
    // Favorite CRUD
    // ---------------------------------------------------------

    fun addFavorite(favorite: FavoriteTransit) {

        synchronized(storageLock) {
            try {
                val current = readFavoritesFromStorage()
                    ?: _favorites.value

                val normalized = normalizeFavorite(favorite)

                val updated = if (
                    current.any { it.id == normalized.id }
                ) {
                    current.map {
                        if (it.id == normalized.id) {
                            normalized
                        } else {
                            it
                        }
                    }
                } else {
                    current + normalized
                }

                saveFavoritesToStorage(updated)

            } catch (e: Exception) {
                Log.e(
                    TAG,
                    "즐겨찾기 추가 실패: ${e.javaClass.simpleName}"
                )
            }
        }
    }

    fun updateFavorite(favorite: FavoriteTransit) {

        synchronized(storageLock) {
            try {
                val current = readFavoritesFromStorage()
                    ?: _favorites.value

                if (current.none { it.id == favorite.id }) {
                    return
                }

                val normalized = normalizeFavorite(favorite)

                val updated = current.map { item ->
                    if (item.id == favorite.id) {
                        normalized
                    } else {
                        item
                    }
                }

                saveFavoritesToStorage(updated)

            } catch (e: Exception) {
                Log.e(
                    TAG,
                    "즐겨찾기 수정 실패: ${e.javaClass.simpleName}"
                )
            }
        }
    }

    fun removeFavorite(id: String) {

        synchronized(storageLock) {
            try {
                val current = readFavoritesFromStorage()
                    ?: _favorites.value

                val updated = current.filterNot {
                    it.id == id
                }

                saveFavoritesToStorage(updated)

            } catch (e: Exception) {
                Log.e(
                    TAG,
                    "즐겨찾기 삭제 실패: ${e.javaClass.simpleName}"
                )
            }
        }
    }

    private fun normalizeFavorite(
        favorite: FavoriteTransit
    ): FavoriteTransit {

        val stopName = favorite.stopName.trim()
        val routeName = favorite.routeName.trim()

        val defaultLabel = listOf(
            stopName,
            routeName
        ).filter {
            it.isNotBlank()
        }.joinToString(" ")

        return favorite.copy(
            id = favorite.id.trim().ifBlank {
                UUID.randomUUID().toString()
            },
            label = favorite.label.trim().ifBlank {
                defaultLabel.ifBlank {
                    "새 정류장·노선"
                }
            },
            stopId = favorite.stopId.trim(),
            stopName = stopName,
            routeName = routeName,
            direction = favorite.direction.trim(),
            keywords = favorite.keywords
                .map { it.trim() }
                .filter { it.isNotBlank() }
                .distinct(),
            destination = favorite.destination.trim(),
            cityCode = favorite.cityCode.trim().ifBlank {
                "25"
            }
        )
    }

    // ---------------------------------------------------------
    // SharedPreferences persistence
    // ---------------------------------------------------------

    private fun readFavoritesFromStorage(): List<FavoriteTransit>? {

        return try {

            val preferences = storage ?: return null

            val rawJson = preferences.getString(
                KEY_FAVORITES_JSON,
                null
            ) ?: return emptyList()

            if (rawJson.isBlank()) {
                return emptyList()
            }

            val array = JSONArray(rawJson)
            val result = mutableListOf<FavoriteTransit>()

            for (index in 0 until array.length()) {

                val item = array.optJSONObject(index)
                    ?: continue

                try {
                    val providerName = jsonString(
                        item,
                        "provider"
                    )

                    val provider = TransitProvider.values()
                        .firstOrNull {
                            it.name == providerName
                        } ?: continue

                    val id = jsonString(item, "id")

                    if (id.isBlank()) {
                        continue
                    }

                    val keywordsArray =
                        item.optJSONArray("keywords")

                    val keywords = mutableListOf<String>()

                    if (keywordsArray != null) {
                        for (
                            keywordIndex in
                            0 until keywordsArray.length()
                        ) {
                            if (
                                keywordsArray.isNull(keywordIndex)
                            ) {
                                continue
                            }

                            val keyword = keywordsArray
                                .optString(keywordIndex, "")
                                .trim()

                            if (keyword.isNotBlank()) {
                                keywords.add(keyword)
                            }
                        }
                    }

                    result.add(
                        FavoriteTransit(
                            id = id,
                            label = jsonString(item, "label"),
                            provider = provider,
                            stopId = jsonString(item, "stopId"),
                            stopName = jsonString(item, "stopName"),
                            routeName = jsonString(item, "routeName"),
                            direction = jsonString(item, "direction"),
                            keywords = keywords.distinct(),
                            destination = jsonString(
                                item,
                                "destination"
                            ),
                            cityCode = jsonString(
                                item,
                                "cityCode"
                            ).ifBlank {
                                "25"
                            },
                            travelMinutes = item.optInt(
                                "travelMinutes", 0
                            ).coerceAtLeast(0),
                            routeId = jsonString(item, "routeId"),
                            stopSeq = item.optInt("stopSeq", 0)
                        )
                    )

                } catch (e: Exception) {
                    Log.w(
                        TAG,
                        "즐겨찾기 항목 파싱 실패: ${e.javaClass.simpleName}"
                    )
                }
            }

            result.distinctBy { it.id }

        } catch (e: Exception) {
            Log.e(
                TAG,
                "즐겨찾기 불러오기 실패: ${e.javaClass.simpleName}"
            )
            null
        }
    }

    private fun saveFavoritesToStorage(
        items: List<FavoriteTransit>
    ): Boolean {

        return try {
            val preferences = storage ?: return false

            val array = JSONArray()

            items.forEach { favorite ->

                val keywordsArray = JSONArray()

                favorite.keywords.forEach { keyword ->
                    keywordsArray.put(keyword)
                }

                val item = JSONObject().apply {
                    put("id", favorite.id)
                    put("label", favorite.label)
                    put("provider", favorite.provider.name)
                    put("stopId", favorite.stopId)
                    put("stopName", favorite.stopName)
                    put("routeName", favorite.routeName)
                    put("direction", favorite.direction)
                    put("keywords", keywordsArray)
                    put("destination", favorite.destination)
                    put("cityCode", favorite.cityCode)
                    put("travelMinutes", favorite.travelMinutes)
                    put("routeId", favorite.routeId)
                    put("stopSeq", favorite.stopSeq)
                }

                array.put(item)
            }

            preferences.edit()
                .putString(
                    KEY_FAVORITES_JSON,
                    array.toString()
                )
                .apply()

            _favorites.value = items.toList()

            true
        } catch (e: Exception) {
            Log.e(
                TAG,
                "즐겨찾기 저장 실패: ${e.javaClass.simpleName}"
            )
            false
        }
    }

    // ---------------------------------------------------------
    // Real-time transit arrivals
    // ---------------------------------------------------------

    // Search is invoked only by an explicit user action.
    suspend fun searchStops(
        provider: TransitProvider,
        query: String,
        cityCode: String = "25",
        byRoute: Boolean = false
    ): List<TransitSearchResult> = withContext(Dispatchers.IO) {
        val term = query.trim()
        if (term.isBlank()) return@withContext emptyList()
        if (provider == TransitProvider.SEOUL_SUBWAY) {
            return@withContext listOf(TransitSearchResult(
                label = term, stopId = term, stopName = term,
                routeName = "", provider = provider, detail = "역명"
            ))
        }
        val apiKey = when (provider) {
            TransitProvider.SEOUL_BUS -> prefs.transitSeoulBusApiKey.trim()
            TransitProvider.TAGO_BUS -> prefs.transitPublicApiKey.trim()
            TransitProvider.GYEONGGI_BUS -> prefs.transitPublicApiKey.trim()
            TransitProvider.SEOUL_SUBWAY -> error("Unexpected provider")
        }
        if (apiKey.isBlank()) {
            throw IOException(MESSAGE_NO_KEY)
        }
        val key = encodeApiKey(apiKey)
        val encoded = urlEncode(term)
        val city = urlEncode(cityCode.trim().ifBlank { "25" })
        try {
            val results = when (provider) {
                TransitProvider.SEOUL_BUS -> {
                    val base = "http://ws.bus.go.kr/api/rest"
                    if (byRoute) {
                        val routes = searchSeoulBlocks(httpGet(
                            "$base/busRouteInfo/getBusRouteList?ServiceKey=$key&strSrch=$encoded"
                        )).sortedBy { xmlTag(it, "busRouteNm") != term }
                        routes.filter { xmlTag(it, "busRouteId").isNotBlank() }
                            .take(3).flatMap { route ->
                                val id = urlEncode(xmlTag(route, "busRouteId"))
                                val name = xmlTag(route, "busRouteNm")
                                searchSeoulBlocks(httpGet(
                                    "$base/busRouteInfo/getStaionByRoute?ServiceKey=$key&busRouteId=$id"
                                )).mapNotNull { block ->
                                    seoulSearchResult(block, name)
                                }
                            }
                    } else {
                        searchSeoulBlocks(httpGet(
                            "$base/stationinfo/getStationByName?ServiceKey=$key&stSrch=$encoded"
                        )).mapNotNull { seoulSearchResult(it, "") }
                    }
                }
                TransitProvider.TAGO_BUS -> {
                    val base = "https://apis.data.go.kr/1613000"
                    val params = "serviceKey=$key&cityCode=$city&numOfRows=200&pageNo=1&_type=xml"
                    if (byRoute) {
                        val routes = searchTagoBlocks(httpGet(
                            "$base/BusRouteInfoInqireService/getRouteNoList?$params&routeNo=$encoded"
                        )).sortedBy { xmlTag(it, "routeno") != term }
                        routes.filter { xmlTag(it, "routeid").isNotBlank() }
                            .take(3).flatMap { route ->
                                val id = urlEncode(xmlTag(route, "routeid"))
                                val name = xmlTag(route, "routeno")
                                searchTagoBlocks(httpGet(
                                    "$base/BusRouteInfoInqireService/getRouteAcctoThrghSttnList?$params&routeId=$id"
                                )).mapNotNull { tagoSearchResult(it, name) }
                            }
                    } else {
                        searchTagoBlocks(httpGet(
                            "$base/BusSttnInfoInqireService/getSttnNoList?$params&nodeNm=$encoded"
                        )).mapNotNull { tagoSearchResult(it, "") }
                    }
                }
                TransitProvider.GYEONGGI_BUS -> emptyList()
                TransitProvider.SEOUL_SUBWAY -> emptyList()
            }
            results.distinctBy { Triple(it.provider, it.stopId, it.routeName) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "정류장 검색 실패 (${provider.name}): ${e.javaClass.simpleName}")
            throw IOException("검색에 실패했습니다. API 키와 네트워크를 확인하세요.")
        }
    }

    private fun searchSeoulBlocks(response: String): List<String> {
        val code = xmlTag(response, "headerCd")
        if (code == "4") return emptyList()
        if (code != "0") throw IOException("서울버스 XML 응답 오류")
        return xmlBlocks(response, "itemList").ifEmpty {
            xmlBlocks(response, "item")
        }
    }

    private fun searchTagoBlocks(response: String): List<String> {
        val code = xmlTag(response, "resultCode").ifBlank {
            xmlTag(response, "returnReasonCode")
        }
        checkTagoResultCode(code)
        if (code == "03" || code == "3") return emptyList()
        if (code.isBlank()) throw IOException("TAGO 응답 구조 오류")
        return xmlBlocks(response, "item")
    }

    private fun seoulSearchResult(
        block: String,
        route: String
    ): TransitSearchResult? {
        val id = xmlTag(block, "arsId").replace("-", "")
        val name = xmlTag(block, "stNm").ifBlank { xmlTag(block, "stationNm") }
        if (!id.matches(Regex("[0-9]{5}")) || id == "00000" || name.isBlank()) return null
        return TransitSearchResult(
            label = listOf(name, route).filter { it.isNotBlank() }.joinToString(" "),
            stopId = id,
            stopName = name,
            routeName = route,
            provider = TransitProvider.SEOUL_BUS,
            detail = id
        )
    }

    private fun tagoSearchResult(
        block: String,
        route: String
    ): TransitSearchResult? {
        val id = xmlTag(block, "nodeid")
        val name = xmlTag(block, "nodenm")
        val number = xmlTag(block, "nodeNo")
        if (id.isBlank() || name.isBlank()) return null
        return TransitSearchResult(
            label = listOf(name, route).filter { it.isNotBlank() }.joinToString(" "),
            stopId = id,
            stopName = name,
            routeName = route,
            provider = TransitProvider.TAGO_BUS,
            detail = number.ifBlank { id }
        )
    }

    suspend fun loadArrivals(
        favorite: FavoriteTransit
    ): TransitStopState {

        return try {

            withContext(Dispatchers.IO) {

                val apiKey = when (favorite.provider) {

                    TransitProvider.SEOUL_BUS ->
                        prefs.transitSeoulBusApiKey.trim()

                    TransitProvider.SEOUL_SUBWAY ->
                        prefs.transitSubwayApiKey.trim()

                    TransitProvider.TAGO_BUS ->
                        prefs.transitPublicApiKey.trim()

                    TransitProvider.GYEONGGI_BUS ->
                        prefs.transitPublicApiKey.trim()
                }

                if (apiKey.isBlank()) {
                    return@withContext TransitStopState(
                        favoriteId = favorite.id,
                        status = TransitStatus.NO_KEY,
                        message = MESSAGE_NO_KEY,
                        updatedAt = System.currentTimeMillis()
                    )
                }

                if (favorite.stopId.isBlank()) {

                    val stopMessage = when (favorite.provider) {

                        TransitProvider.SEOUL_BUS ->
                            MESSAGE_NO_STOP

                        TransitProvider.TAGO_BUS ->
                            "정류장 ID(nodeId)를 입력해 주세요."

                        TransitProvider.GYEONGGI_BUS ->
                            "정류소 ID(stationId)를 입력해 주세요."

                        TransitProvider.SEOUL_SUBWAY ->
                            "조회할 지하철 역명을 입력해 주세요."
                    }

                    return@withContext TransitStopState(
                        favoriteId = favorite.id,
                        status = TransitStatus.NO_DATA,
                        message = stopMessage,
                        updatedAt = System.currentTimeMillis()
                    )
                }

                val arrivals = when (favorite.provider) {

                    TransitProvider.SEOUL_BUS ->
                        loadSeoulBusArrivals(
                            favorite,
                            apiKey
                        )

                    TransitProvider.TAGO_BUS ->
                        loadTagoBusArrivals(
                            favorite,
                            apiKey
                        )

                    TransitProvider.GYEONGGI_BUS ->
                        loadGyeonggiBusArrivals(
                            favorite,
                            apiKey
                        )

                    TransitProvider.SEOUL_SUBWAY ->
                        loadSeoulSubwayArrivals(
                            favorite,
                            apiKey
                        )
                }

                if (arrivals.isEmpty()) {
                    TransitStopState(
                        favoriteId = favorite.id,
                        status = TransitStatus.NO_DATA,
                        message = MESSAGE_NO_DATA,
                        updatedAt = System.currentTimeMillis()
                    )
                } else {
                    TransitStopState(
                        favoriteId = favorite.id,
                        arrivals = arrivals,
                        status = TransitStatus.OK,
                        message = null,
                        updatedAt = System.currentTimeMillis()
                    )
                }
            }

        } catch (e: Exception) {

            /*
             * API 키가 포함된 URL이나 예외 메시지를
             * 로그에 직접 출력하지 않는다.
             */
            Log.e(
                TAG,
                "실시간 도착정보 조회 실패 " +
                    "(${favorite.provider.name}): " +
                    e.javaClass.simpleName
            )

            TransitStopState(
                favoriteId = favorite.id,
                status = TransitStatus.ERROR,
                message = if (e is BusRouteAuthException) {
                    e.message ?: MESSAGE_ERROR
                } else {
                    MESSAGE_ERROR
                },
                updatedAt = System.currentTimeMillis()
            )
        }
    }

    // ---------------------------------------------------------
    // 노선번호 검색 (서울·경기 통합)
    // ---------------------------------------------------------

    private val busRouteSearch = BusRouteSearch(prefs)

    suspend fun searchBusRoutes(
        region: BusRegion,
        query: String
    ): BusRouteSearchResponse = busRouteSearch.searchRoutes(region, query)

    suspend fun loadBusRouteStops(
        route: BusRouteSummary
    ): BusRouteStopsResponse = busRouteSearch.loadRouteStops(route)

    fun favoriteFromBusRoute(
        route: BusRouteSummary,
        stop: BusRouteStop
    ): FavoriteTransit = busRouteSearch.favoriteFor(route, stop)

    // ---------------------------------------------------------
    // Seoul Bus API
    // ---------------------------------------------------------

    private fun loadSeoulBusArrivals(
        favorite: FavoriteTransit,
        apiKey: String
    ): List<TransitArrival> {

        val requestUrl = buildString {
            append(SEOUL_BUS_URL)
            append("?ServiceKey=")
            append(encodeApiKey(apiKey))
            append("&arsId=")
            append(urlEncode(favorite.stopId.trim()))
            append("&resultType=json")
        }

        val response = httpGet(requestUrl)

        if (response.isBlank()) {
            return emptyList()
        }

        val arrivals = when {
            response.startsWith("{") ->
                parseSeoulBusJson(
                    response,
                    favorite
                )

            response.startsWith("<") ->
                parseSeoulBusXml(
                    response,
                    favorite
                )

            else ->
                throw IOException("지원하지 않는 서울버스 응답 형식")
        }

        return selectBusRoutes(
            arrivals = arrivals,
            requestedRoute = favorite.routeName
        )
    }

    private fun parseSeoulBusJson(
        response: String,
        favorite: FavoriteTransit
    ): List<TransitArrival> {

        val root = JSONObject(response)

        val header = root.optJSONObject("msgHeader")

        if (header != null) {

            val headerCode = jsonString(
                header,
                "headerCd"
            )

            when {
                headerCode == "4" ->
                    return emptyList()

                headerCode.isNotBlank() &&
                    headerCode != "0" ->
                    throw IOException("서울버스 API 응답 오류")
            }
        }

        val body = root.optJSONObject("msgBody")
            ?: return emptyList()

        val items = jsonObjects(
            body.opt("itemList")
        )

        return items.mapNotNull { item ->

            createSeoulBusArrival(
                routeName = jsonString(item, "rtNm"),
                busRouteAbrv = jsonString(
                    item,
                    "busRouteAbrv"
                ),
                direction = jsonString(item, "adirection"),
                firstMessage = jsonString(item, "arrmsg1"),
                secondMessage = jsonString(item, "arrmsg2"),
                fallbackDirection = favorite.direction,
                arrivalSeconds1 = jsonString(item, "traTime1"),
                lastStation1 = jsonString(item, "stationNm1"),
                nextStation = jsonString(item, "nxtStn"),
                section = jsonString(item, "sectNm"),
                vehicleNumber1 = jsonString(item, "plainNo1"),
                vehicleId1 = jsonString(item, "vehId1"),
                stopOrder = jsonString(item, "staOrd"),
                vehicleOrder1 = jsonString(item, "sectOrd1"),
                arrivalSeconds2 = jsonString(item, "traTime2"),
                lastStation2 = jsonString(item, "stationNm2"),
                vehicleNumber2 = jsonString(item, "plainNo2"),
                vehicleId2 = jsonString(item, "vehId2"),
                vehicleOrder2 = jsonString(item, "sectOrd2")
            )
        }
    }

    private fun parseSeoulBusXml(
        response: String,
        favorite: FavoriteTransit
    ): List<TransitArrival> {

        val headerCode = xmlTag(
            response,
            "headerCd"
        )

        when {
            headerCode == "4" ->
                return emptyList()

            headerCode.isNotBlank() &&
                headerCode != "0" ->
                throw IOException("서울버스 XML 응답 오류")
        }

        val blocks = xmlBlocks(
            response,
            "itemList"
        )

        return blocks.mapNotNull { block ->

            createSeoulBusArrival(
                routeName = xmlTag(block, "rtNm"),
                busRouteAbrv = xmlTag(block, "busRouteAbrv"),
                direction = xmlTag(block, "adirection"),
                firstMessage = xmlTag(block, "arrmsg1"),
                secondMessage = xmlTag(block, "arrmsg2"),
                fallbackDirection = favorite.direction,
                arrivalSeconds1 = xmlTag(block, "traTime1"),
                lastStation1 = xmlTag(block, "stationNm1"),
                nextStation = xmlTag(block, "nxtStn"),
                section = xmlTag(block, "sectNm"),
                vehicleNumber1 = xmlTag(block, "plainNo1"),
                vehicleId1 = xmlTag(block, "vehId1"),
                stopOrder = xmlTag(block, "staOrd"),
                vehicleOrder1 = xmlTag(block, "sectOrd1"),
                arrivalSeconds2 = xmlTag(block, "traTime2"),
                lastStation2 = xmlTag(block, "stationNm2"),
                vehicleNumber2 = xmlTag(block, "plainNo2"),
                vehicleId2 = xmlTag(block, "vehId2"),
                vehicleOrder2 = xmlTag(block, "sectOrd2")
            )
        }
    }

    private fun createSeoulBusArrival(
        routeName: String,
        busRouteAbrv: String,
        direction: String,
        firstMessage: String,
        secondMessage: String,
        fallbackDirection: String,
        arrivalSeconds1: String = "",
        lastStation1: String = "",
        nextStation: String = "",
        section: String = "",
        vehicleNumber1: String = "",
        vehicleId1: String = "",
        stopOrder: String = "",
        vehicleOrder1: String = "",
        arrivalSeconds2: String = "",
        lastStation2: String = "",
        vehicleNumber2: String = "",
        vehicleId2: String = "",
        vehicleOrder2: String = ""
    ): TransitArrival? {
        val first = firstMessage.trim()
        val second = secondMessage.trim()
        if (first.isBlank() && second.isBlank()) return null

        val useSecond = first.isBlank()
        val primary = first.ifBlank { second }
        val originalRouteName = routeName.trim()
        val abbreviatedRouteName = busRouteAbrv.trim()
        val displayRouteName = abbreviatedRouteName
            .ifBlank { originalRouteName }
        val matchKeys = listOf(
            originalRouteName,
            abbreviatedRouteName
        ).filter { it.isNotBlank() }

        val seconds = if (useSecond) arrivalSeconds2 else arrivalSeconds1
        val lastStation = if (useSecond) lastStation2 else lastStation1
        val vehicleNumber = if (useSecond) vehicleNumber2 else vehicleNumber1
        val vehicleId = if (useSecond) vehicleId2 else vehicleId1
        val vehicleOrder = if (useSecond) vehicleOrder2 else vehicleOrder1

        val targetOrder = stopOrder.trim().toIntOrNull()
            ?.takeIf { it > 0 }
        val currentOrder = vehicleOrder.trim().toIntOrNull()
            ?.takeIf { it > 0 }
        val orderDifference = if (
            targetOrder != null && currentOrder != null
        ) {
            (targetOrder - currentOrder).takeIf { it >= 0 }
        } else {
            null
        }
        val nonArrival = isNonArrivalMessage(primary)
        val stops = if (nonArrival) {
            null
        } else {
            parseRemainingStops(primary) ?: orderDifference
        }

        return TransitArrival(
            routeName = displayRouteName,
            direction = direction.trim().ifBlank {
                fallbackDirection
            },
            firstMessage = primary,
            secondMessage = if (useSecond) "" else second,
            remainingStops = stops,
            matchKeys = matchKeys,
            minutesUntil = seoulArrivalMinutes(
                seconds.trim().toLongOrNull(),
                primary
            ),
            stopsBefore = stops,
            lastStationName = cleanArrivalField(lastStation),
            nextStationName = cleanArrivalField(nextStation),
            sectionName = cleanArrivalField(section),
            vehicleLabel = cleanArrivalField(vehicleNumber).ifBlank {
                cleanArrivalField(vehicleId)
            }
        )
    }

    private fun parseRemainingStops(message: String): Int? {
        return remainingStopsPatterns.firstNotNullOfOrNull { pattern ->
            pattern.find(message)?.groupValues?.getOrNull(1)?.toIntOrNull()
        }
    }

    private fun cleanArrivalField(value: String): String {
        return value.trim().takeUnless {
            it.equals("null", ignoreCase = true)
        }.orEmpty()
    }

    private fun roundedArrivalMinutes(seconds: Long?): Long? {
        val value = seconds?.takeIf { it >= 0L }
            ?: return null
        return value / 60L + if (value % 60L >= 30L) 1L else 0L
    }

    /*
     * 서울버스 arrmsg1에는 운행종료·출발대기 같은 안내 문구가 오지만
     * 같은 응답의 traTime1은 0으로 내려온다. 이 0을 도착 시간으로 해석하면
     * UI에서 "곧 도착"으로 잘못 표시되므로, 안내 문구면 null로 둔다.
     * traTime이 0이어도 arrmsg1에 "곧 도착"이 없으면 원문을 그대로 쓰게 null.
     */
    private fun isNonArrivalMessage(message: String): Boolean {
        val text = message.trim()
        if (text.isBlank()) return false
        return NON_ARRIVAL_KEYWORDS.any { text.contains(it) }
    }

    private fun seoulArrivalMinutes(
        seconds: Long?,
        message: String
    ): Long? {
        if (isNonArrivalMessage(message)) return null
        val minutes = roundedArrivalMinutes(seconds)
        if (minutes == 0L && !message.contains("곧 도착")) return null
        return minutes
    }

    private fun selectBusRoutes(
        arrivals: List<TransitArrival>,
        requestedRoute: String
    ): List<TransitArrival> {
        val requested = normalizeMatchText(requestedRoute)

        /*
         * 특정 노선이 지정되지 않은 경우에만 정류장의
         * 도착정보 중 최대 2개를 반환한다.
         */
        if (requested.isBlank()) {
            return arrivals.take(2)
        }

        /*
         * 서울 버스 API의 원래 노선명과 약칭을 모두 비교한다.
         *
         * matchKeys가 없는 TAGO 등 기존 데이터는
         * routeName으로 동일하게 비교한다.
         *
         * 요청한 노선이 없으면 빈 목록을 반환하여
         * 다른 노선의 도착정보가 잘못 표시되지 않도록 한다.
         */
        return arrivals.filter { arrival ->
            val matchKeys = arrival.matchKeys
                .ifEmpty { listOf(arrival.routeName) }

            matchKeys.any { route ->
                normalizeMatchText(route) == requested
            }
        }
    }

    // ---------------------------------------------------------
    // TAGO Bus API
    // ---------------------------------------------------------

    private fun loadTagoBusArrivals(
        favorite: FavoriteTransit,
        apiKey: String
    ): List<TransitArrival> {
        val requestUrl = buildString {
            append(TAGO_BUS_URL)
            append("?serviceKey=")
            append(encodeApiKey(apiKey))
            append("&cityCode=")
            append(urlEncode(favorite.cityCode.trim().ifBlank { "25" }))
            append("&nodeId=")
            append(urlEncode(favorite.stopId.trim()))
            append("&numOfRows=20&pageNo=1&_type=json")
        }

        val response = httpGet(requestUrl)
        if (response.isBlank()) return emptyList()

        val arrivals = when {
            response.startsWith("{") -> parseTagoJson(response, favorite)
            response.startsWith("<") -> parseTagoXml(response, favorite)
            else -> throw IOException("지원하지 않는 TAGO 응답 형식")
        }
        return selectBusRoutes(arrivals, favorite.routeName)
    }

    private data class TagoArrivalItem(
        val routeName: String,
        val seconds: Long,
        val remainingStops: Int?
    )

    private fun parseTagoJson(
        response: String,
        favorite: FavoriteTransit
    ): List<TransitArrival> {
        val root = JSONObject(response)
        val envelope = root.optJSONObject("response")
            ?: throw IOException("TAGO 응답 구조 오류")
        val header = envelope.optJSONObject("header")
        val resultCode = header?.let { jsonString(it, "resultCode") }.orEmpty()
        checkTagoResultCode(resultCode)
        if (resultCode == "03" || resultCode == "3") return emptyList()

        val body = envelope.optJSONObject("body") ?: return emptyList()
        val items = body.optJSONObject("items") ?: return emptyList()
        val rows = jsonObjects(items.opt("item")).mapNotNull { item ->
            createTagoItem(
                routeName = jsonString(item, "routeno"),
                arrivalTime = jsonString(item, "arrtime"),
                remainingStops = jsonString(item, "arrprevstationcnt")
            )
        }
        return groupTagoArrivals(rows, favorite.direction)
    }

    private fun parseTagoXml(
        response: String,
        favorite: FavoriteTransit
    ): List<TransitArrival> {
        val resultCode = xmlTag(response, "resultCode").ifBlank {
            xmlTag(response, "returnReasonCode")
        }
        checkTagoResultCode(resultCode)
        if (resultCode == "03" || resultCode == "3") return emptyList()

        val rows = xmlBlocks(response, "item").mapNotNull { block ->
            createTagoItem(
                routeName = xmlTag(block, "routeno"),
                arrivalTime = xmlTag(block, "arrtime"),
                remainingStops = xmlTag(block, "arrprevstationcnt")
            )
        }
        return groupTagoArrivals(rows, favorite.direction)
    }

    private fun checkTagoResultCode(code: String) {
        if (code.isNotBlank() && code !in setOf("0", "00", "03", "3")) {
            throw IOException("TAGO API 응답 오류")
        }
    }

    private fun createTagoItem(
        routeName: String,
        arrivalTime: String,
        remainingStops: String
    ): TagoArrivalItem? {
        val seconds = arrivalTime.toLongOrNull() ?: return null
        if (routeName.isBlank() || seconds < 0L) return null
        return TagoArrivalItem(
            routeName = routeName.trim(),
            seconds = seconds,
            remainingStops = remainingStops.toIntOrNull()?.takeIf { it >= 0 }
        )
    }

    private fun groupTagoArrivals(
        rows: List<TagoArrivalItem>,
        direction: String
    ): List<TransitArrival> {
        return rows.groupBy { normalizeMatchText(it.routeName) }.values.map { group ->
            val sorted = group.sortedBy { it.seconds }
            val first = sorted.first()
            val second = sorted.getOrNull(1)
            TransitArrival(
                routeName = first.routeName,
                direction = direction,
                firstMessage = formatArrivalSeconds(first.seconds),
                secondMessage = second?.let { formatArrivalSeconds(it.seconds) }.orEmpty(),
                remainingStops = first.remainingStops,
                minutesUntil = roundedArrivalMinutes(first.seconds),
                stopsBefore = first.remainingStops
            )
        }
    }

    private fun formatArrivalSeconds(seconds: Long): String {
        if (seconds < 60L) return "곧 도착"
        val minutes = seconds / 60L
        val remainder = seconds % 60L
        return if (remainder == 0L) {
            "${minutes}분 후"
        } else {
            "${minutes}분 ${remainder}초 후"
        }
    }

    // ---------------------------------------------------------
    // Gyeonggi Bus API (경기버스정보 v2)
    // ---------------------------------------------------------

    private fun loadGyeonggiBusArrivals(
        favorite: FavoriteTransit,
        apiKey: String
    ): List<TransitArrival> {
        val routeId = favorite.routeId.trim()
        if (routeId.isBlank() || favorite.stopSeq <= 0) {
            throw BusRouteAuthException(
                "경기 노선 정보가 없습니다. 노선 검색에서 정류장을 다시 저장해 주세요."
            )
        }

        val requestUrl = buildString {
            append(GYEONGGI_BUS_ARRIVAL_URL)
            append("?serviceKey=").append(encodeApiKey(apiKey))
            append("&stationId=").append(urlEncode(favorite.stopId.trim()))
            append("&routeId=").append(urlEncode(routeId))
            append("&staOrder=").append(favorite.stopSeq)
            append("&format=json")
        }

        val response = try {
            httpGet(requestUrl)
        } catch (e: IOException) {
            val raw = e.message.orEmpty()
            if (raw.contains("401") || raw.contains("403")) {
                throw BusRouteAuthException(MESSAGE_GYEONGGI_ARRIVAL_AUTH)
            }
            throw e
        }
        if (response.isBlank()) return emptyList()

        if (response.startsWith("{")) {
            val root = JSONObject(response)
            val envelope = root.optJSONObject("response") ?: root
            val header = envelope.optJSONObject("msgHeader")
                ?: envelope.optJSONObject("header")
            val resultCode = header?.let {
                jsonString(it, "headerCd").ifBlank { jsonString(it, "resultCode") }
            }.orEmpty()
            if (resultCode == "03" || resultCode == "3" || resultCode == "4") {
                return emptyList()
            }
            if (resultCode.isNotBlank() && resultCode != "0" && resultCode != "00") {
                throw IOException("경기도버스 응답 오류($resultCode)")
            }
            val body = envelope.optJSONObject("msgBody")
                ?: envelope.optJSONObject("body") ?: return emptyList()
            val item = body.optJSONObject("busArrivalItem") ?: return emptyList()
            if (jsonString(item, "flag").equals("STOP", true)) return emptyList()
            return gyeonggiArrivalFrom(
                routeName = jsonString(item, "routeName").ifBlank { favorite.routeName },
                flag = jsonString(item, "flag"),
                seconds1 = firstLong(item, "predictTimeSec1", "predictTime1"),
                seconds2 = firstLong(item, "predictTimeSec2", "predictTime2"),
                location1 = jsonString(item, "locationNo1").toIntOrNull(),
                lastStation = jsonString(item, "stationNm1"),
                nextStation = jsonString(item, "routeDestName"),
                favorite = favorite
            )
        }

        if (response.startsWith("<")) {
            val resultCode = xmlTag(response, "headerCd")
                .ifBlank { xmlTag(response, "resultCode") }
            if (resultCode == "03" || resultCode == "3" || resultCode == "4") {
                return emptyList()
            }
            if (resultCode.isNotBlank() && resultCode != "0" && resultCode != "00") {
                throw IOException("경기도버스 응답 오류($resultCode)")
            }
            val block = xmlBlocks(response, "busArrivalItem").firstOrNull()
                ?: return emptyList()
            return gyeonggiArrivalFrom(
                routeName = xmlTag(block, "routeName").ifBlank { favorite.routeName },
                flag = xmlTag(block, "flag"),
                seconds1 = firstLongFromText(
                    xmlTag(block, "predictTimeSec1"),
                    xmlTag(block, "predictTime1")
                ),
                seconds2 = firstLongFromText(
                    xmlTag(block, "predictTimeSec2"),
                    xmlTag(block, "predictTime2")
                ),
                location1 = xmlTag(block, "locationNo1").toIntOrNull(),
                lastStation = xmlTag(block, "stationNm1"),
                nextStation = xmlTag(block, "routeDestName"),
                favorite = favorite
            )
        }

        return emptyList()
    }

    /** predictTimeSec*(초)를 우선 쓰고, 없으면 predictTime*(분)을 초로 바꾼다. */
    private fun firstLong(
        item: JSONObject,
        secondsKey: String,
        minutesKey: String
    ): Long? {
        val seconds = jsonString(item, secondsKey).toLongOrNull()
        if (seconds != null && seconds >= 0L) return seconds
        return firstLongFromText("", jsonString(item, minutesKey))
    }

    private fun firstLongFromText(seconds: String, minutes: String): Long? {
        val sec = seconds.trim().toLongOrNull()
        if (sec != null && sec >= 0L) return sec
        val min = minutes.trim().toLongOrNull()
        return if (min != null && min >= 0L) min * 60L else null
    }

    private fun gyeonggiArrivalFrom(
        routeName: String,
        flag: String,
        seconds1: Long?,
        seconds2: Long?,
        location1: Int?,
        lastStation: String,
        nextStation: String,
        favorite: FavoriteTransit
    ): List<TransitArrival> {
        if (flag.equals("STOP", true)) return emptyList()
        val first = seconds1?.takeIf { it >= 0L } ?: return emptyList()
        val second = seconds2?.takeIf { it >= 0L }
        return listOf(
            TransitArrival(
                routeName = routeName.ifBlank { favorite.routeName },
                direction = favorite.direction,
                firstMessage = formatArrivalSeconds(first),
                secondMessage = second?.let { formatArrivalSeconds(it) }.orEmpty(),
                remainingStops = location1?.takeIf { it >= 0 },
                minutesUntil = roundedArrivalMinutes(first),
                stopsBefore = location1?.takeIf { it >= 0 },
                lastStationName = lastStation,
                nextStationName = nextStation
            )
        )
    }

    // ---------------------------------------------------------
    // Seoul Subway API
    // ---------------------------------------------------------

    private fun loadSeoulSubwayArrivals(
        favorite: FavoriteTransit,
        apiKey: String
    ): List<TransitArrival> {
        val stationName = favorite.stopId.trim()
        val requestUrl = buildString {
            append(SEOUL_SUBWAY_URL)
            append('/')
            append(encodeApiKey(apiKey).replace("+", "%20"))
            append("/json/realtimeStationArrival/0/10/")
            append(urlEncode(stationName).replace("+", "%20"))
        }

        val response = httpGet(requestUrl)
        if (response.isBlank()) return emptyList()
        return parseSubwayJson(response, favorite)
    }

    private fun parseSubwayJson(
        response: String,
        favorite: FavoriteTransit
    ): List<TransitArrival> {
        val root = JSONObject(response)
        val error = root.optJSONObject("errorMessage")
            ?: root.optJSONObject("RESULT")
        val code = error?.let { jsonString(it, "code").ifBlank { jsonString(it, "CODE") } }.orEmpty()
            .ifBlank { jsonString(root, "code") }

        if (code == "INFO-200") return emptyList()
        if (code.isNotBlank() && code !in setOf("INFO-000", "0", "200")) {
            throw IOException("서울 지하철 API 응답 오류")
        }
        val rows = jsonObjects(root.opt("realtimeArrivalList"))
        val requested = normalizeMatchText(favorite.routeName)
        val requestedId = subwayLineNames.entries.firstOrNull {
            normalizeMatchText(it.value) == requested || it.key == requested
        }?.key

        val matched = if (requestedId == null) emptyList() else rows.filter {
            jsonString(it, "subwayId") == requestedId
        }
        val selected = matched.ifEmpty { rows.take(2) }

        return selected.mapNotNull { item ->
            val subwayId = jsonString(item, "subwayId")
            val lineName = subwayLineNames[subwayId] ?: subwayId.ifBlank { favorite.routeName }
            val updnLine = jsonString(item, "updnLine")
            val terminal = jsonString(item, "bstatnNm")
            val direction = jsonString(item, "trainLineNm").ifBlank {
                listOf(updnLine, terminal).filter { it.isNotBlank() }.joinToString(" · ")
            }.ifBlank { favorite.direction }
            val currentLocation = jsonString(item, "arvlMsg3")
            val seconds = jsonString(item, "barvlDt").toLongOrNull()?.takeIf { it >= 0L }
            val first = jsonString(item, "arvlMsg2").ifBlank {
                seconds?.let { formatArrivalSeconds(it) }.orEmpty()
            }.ifBlank { currentLocation }
            if (first.isBlank()) return@mapNotNull null
            val nonArrival = isNonArrivalMessage(first) ||
                isNonArrivalMessage(currentLocation)

            TransitArrival(
                routeName = lineName,
                direction = direction,
                firstMessage = first,
                secondMessage = currentLocation.takeUnless { it == first }.orEmpty(),
                remainingStops = if (nonArrival) null else parseRemainingStops(first),
                minutesUntil = if (nonArrival) null else roundedArrivalMinutes(seconds),
                stopsBefore = if (nonArrival) null else parseRemainingStops(first),
                lastStationName = currentLocation
            )
        }
    }

    // ---------------------------------------------------------
    // HTTP and response parsing helpers
    // ---------------------------------------------------------

    private fun httpGet(requestUrl: String): String {
        val connection = URL(requestUrl).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "GET"
            connection.connectTimeout = CONNECT_TIMEOUT_MS
            connection.readTimeout = READ_TIMEOUT_MS
            connection.useCaches = false
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("Accept", "application/json, application/xml, text/xml, */*")

            val statusCode = connection.responseCode
            if (statusCode !in 200..299) {
                throw IOException("HTTP $statusCode")
            }
            if (statusCode == HttpURLConnection.HTTP_NO_CONTENT) return ""

            return connection.inputStream.bufferedReader(Charsets.UTF_8).use {
                it.readText()
            }.trimStart('\uFEFF').trim()
        } finally {
            connection.disconnect()
        }
    }

    private fun encodeApiKey(apiKey: String): String {
        val trimmed = apiKey.trim()
        // 공공데이터포털의 Encoding 키와 Decoding 키를 모두 지원한다.
        val decoded = if (Regex("%[0-9a-fA-F]{2}").containsMatchIn(trimmed)) {
            try {
                URLDecoder.decode(trimmed.replace("+", "%2B"), "UTF-8")
            } catch (_: IllegalArgumentException) {
                trimmed
            }
        } else {
            trimmed
        }
        return urlEncode(decoded)
    }

    private fun urlEncode(value: String): String = URLEncoder.encode(value, "UTF-8")

    private fun xmlTag(xml: String, tagName: String): String {
        val tag = Regex.escape(tagName)
        val pattern = Regex(
            """<(?:[\w.-]+:)?$tag(?:\s[^>]*)?>(.*?)</(?:[\w.-]+:)?$tag\s*>""",
            setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)
        )
        val raw = pattern.find(xml)?.groupValues?.getOrNull(1)?.trim().orEmpty()
        if (raw.startsWith("<![CDATA[") && raw.endsWith("]]>") ) {
            return raw.removePrefix("<![CDATA[").removeSuffix("]]>").trim()
        }
        return Regex("&(?:amp|lt|gt|quot|apos|#[0-9]+|#x[0-9a-fA-F]+);").replace(raw) { match ->
            when (match.value) {
                "&amp;" -> "&"
                "&lt;" -> "<"
                "&gt;" -> ">"
                "&quot;" -> "\""
                "&apos;" -> "'"
                else -> {
                    val entity = match.value.removePrefix("&#").removeSuffix(";")
                    val codePoint = if (entity.startsWith("x")) {
                        entity.drop(1).toIntOrNull(16)
                    } else {
                        entity.toIntOrNull()
                    }
                    if (codePoint != null && Character.isValidCodePoint(codePoint)) {
                        String(Character.toChars(codePoint))
                    } else {
                        match.value
                    }
                }
            }
        }.trim()
    }

    private fun xmlBlocks(xml: String, tagName: String): List<String> {
        val tag = Regex.escape(tagName)
        return Regex(
            """<(?:[\w.-]+:)?$tag(?:\s[^>]*)?>(.*?)</(?:[\w.-]+:)?$tag\s*>""",
            setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)
        ).findAll(xml).map { it.groupValues[1] }.toList()
    }

    private fun jsonString(item: JSONObject, key: String): String {
        if (item.isNull(key)) return ""
        return item.optString(key, "").trim().takeUnless { it.equals("null", ignoreCase = true) }.orEmpty()
    }

    private fun jsonObjects(value: Any?): List<JSONObject> {
        return when (value) {
            is JSONObject -> listOf(value)
            is JSONArray -> (0 until value.length()).mapNotNull { value.optJSONObject(it) }
            else -> emptyList()
        }
    }

    // ---------------------------------------------------------
    // Calendar matching and trip briefings
    // ---------------------------------------------------------

    private fun normalizeMatchText(value: String): String {
        return value.lowercase(Locale.ROOT).filterNot { it.isWhitespace() }
    }

    fun matchFavorites(event: CalendarEvent): List<FavoriteTransit> {
        return matchFavoriteTexts(
            listOf(event.title, event.notes, event.location)
        )
    }

    private fun matchFavoriteTexts(texts: List<String>): List<FavoriteTransit> {
        val eventTexts = texts
            .map { normalizeMatchText(it) }
            .filter { it.isNotBlank() }

        val matched = favorites.value.filter { favorite ->
            val candidates = (favorite.keywords + listOf(favorite.destination, favorite.stopName))
                .map { normalizeMatchText(it) }
                .filter { it.isNotBlank() }
                .distinct()

            candidates.any { keyword ->
                eventTexts.any { text -> text.contains(keyword) }
            }
        }

        // 여러 항목이 매칭되면 즐겨찾기 순서를 그대로 따른다.
        return matched
    }

    private data class ParsedScheduleStart(
        val millis: Long,
        val hasExplicitTime: Boolean,
        val endMillis: Long = 0L
    )

    private fun parseScheduleStart(
        item: ScheduleItem,
        today: Calendar
    ): ParsedScheduleStart? {
        val date = scheduleDatePattern.matchEntire(item.date.trim())
            ?: return null
        val month = date.groupValues[1].toIntOrNull() ?: return null
        val day = date.groupValues[2].toIntOrNull() ?: return null
        if (month !in 1..12 || day !in 1..31) return null

        val text = "${item.title} ${item.sub}"
        val range = scheduleRangePattern.find(text)
        val single = if (range == null) {
            Regex("""(?<!\d)(\d{1,2}):(\d{2})(?!\d)""").find(text)
        } else {
            null
        }
        val time = range ?: single
        val hour = time?.groupValues?.get(1)?.toIntOrNull() ?: 8
        val minute = time?.groupValues?.get(2)?.toIntOrNull() ?: 0
        if (hour !in 0..23 || minute !in 0..59) return null

        val endHour = range?.groupValues?.get(3)?.toIntOrNull()
        val endMinute = range?.groupValues?.get(4)?.toIntOrNull()
        if (range != null && (
                endHour == null || endHour !in 0..23 ||
                    endMinute == null || endMinute !in 0..59
            )
        ) return null

        val cutoff = (today.clone() as Calendar).apply {
            add(Calendar.MONTH, -6)
        }
        val start = (today.clone() as Calendar).apply {
            isLenient = false
            set(Calendar.MONTH, month - 1)
            set(Calendar.DAY_OF_MONTH, day)
        }

        return try {
            if (start.timeInMillis <= cutoff.timeInMillis) {
                start.add(Calendar.YEAR, 1)
                if (start.get(Calendar.DAY_OF_MONTH) != day) return null
            }
            start.set(Calendar.HOUR_OF_DAY, hour)
            start.set(Calendar.MINUTE, minute)
            start.set(Calendar.SECOND, 0)
            start.set(Calendar.MILLISECOND, 0)
            val startMillis = start.timeInMillis
            val endMillis = if (endHour != null && endMinute != null) {
                (start.clone() as Calendar).apply {
                    set(Calendar.HOUR_OF_DAY, endHour)
                    set(Calendar.MINUTE, endMinute)
                    if (timeInMillis < startMillis) {
                        add(Calendar.DAY_OF_MONTH, 1)
                    }
                }.timeInMillis
            } else {
                0L
            }
            ParsedScheduleStart(
                millis = startMillis,
                hasExplicitTime = time != null,
                endMillis = endMillis
            )
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    private fun favoriteForLeg(
        leg: TransitLeg,
        favorites: List<FavoriteTransit>
    ): FavoriteTransit? {
        val stopId = leg.stopId.trim()
        val route = normalizeMatchText(leg.routeName)
        if (stopId.isBlank() || route.isBlank()) return null

        val candidates = favorites.filter { favorite ->
            favorite.stopId.trim() == stopId &&
                normalizeMatchText(favorite.routeName) == route
        }
        val direction = normalizeMatchText(leg.direction)
        return candidates.firstOrNull { favorite ->
            direction.isNotBlank() &&
                normalizeMatchText(favorite.direction) == direction
        } ?: candidates.firstOrNull()
    }

    private fun resolveTravelMinutes(
        plan: TransitPlan?,
        matched: List<FavoriteTransit>
    ): Int {
        return plan?.totalMinutes?.takeIf { it > 0 }
            ?: matched.firstOrNull { it.travelMinutes > 0 }?.travelMinutes
            ?: DEFAULT_TRAVEL_MINUTES
    }

    fun trackingStopsFor(
        briefing: TransitTripBriefing,
        favorites: List<FavoriteTransit>
    ): List<FavoriteTransit> {
        val trackingStops = briefing.plan?.trackingStops.orEmpty()
        val legs = briefing.plan?.legs.orEmpty()

        // 실시간 조회용 정류장이 지정되면 해당 목록을 우선 사용한다.
        val targets = if (trackingStops.isNotEmpty()) {
            trackingStops.filter {
                it.stopId.isNotBlank() &&
                    it.routeName.isNotBlank()
            }
        } else {
            // 별도 정류장 목록이 없으면 기존 추적 방식을 유지한다.
            if (legs.isEmpty()) return briefing.matched

            val leg = legs.firstOrNull {
                it.stopId.isNotBlank() &&
                    it.routeName.isNotBlank()
            } ?: return emptyList()

            listOf(leg)
        }

        // 기존 즐겨찾기를 재사용하고 없으면 임시 항목을 생성한다.
        return targets.map { leg ->
            val stopId = leg.stopId.trim()
            val routeName = leg.routeName.trim()

            favoriteForLeg(leg, favorites) ?: FavoriteTransit(
                id = "plan:$stopId:$routeName",
                label = listOf(
                    leg.stopName.ifBlank { stopId },
                    routeName
                ).joinToString(" · "),
                provider = TransitProvider.SEOUL_BUS,
                stopId = stopId,
                stopName = leg.stopName.trim(),
                routeName = routeName,
                direction = leg.direction.trim(),
                keywords = emptyList(),
                destination = ""
            )
        }.distinctBy { it.id }
    }

    fun nextScheduleAfter(
        schedule: List<ScheduleItem>,
        afterMillis: Long,
        now: Long = System.currentTimeMillis()
    ): TransitNextSchedule? {
        val today = Calendar.getInstance().apply {
            timeInMillis = now
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val windowMillis = 7L * 24L * 60L * 60L * 1000L
        val endMillis = if (now > Long.MAX_VALUE - windowMillis) {
            Long.MAX_VALUE
        } else {
            now + windowMillis
        }

        val next = schedule.asSequence()
            .mapNotNull { item ->
                val parsed = parseScheduleStart(item, today)
                    ?: return@mapNotNull null
                if (parsed.millis <= afterMillis ||
                    parsed.millis > endMillis
                ) {
                    return@mapNotNull null
                }
                item to parsed
            }
            .minByOrNull { (_, parsed) -> parsed.millis }
            ?: return null

        val (item, parsed) = next
        val date = Date(parsed.millis)
        return TransitNextSchedule(
            millis = parsed.millis,
            dateLabel = item.date.ifBlank {
                SimpleDateFormat("M/d (E)", Locale.KOREAN).format(date)
            },
            title = item.title,
            timeLabel = SimpleDateFormat("HH:mm", Locale.KOREA).format(date),
            memo = item.sub,
            hasExplicitTime = parsed.hasExplicitTime
        )
    }

    fun buildScheduleBriefings(
        schedule: List<ScheduleItem>,
        now: Long = System.currentTimeMillis()
    ): List<TransitTripBriefing> {
        val today = Calendar.getInstance().apply {
            timeInMillis = now
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val endMillis = today.timeInMillis + 48L * 60L * 60L * 1000L
        val savedFavorites = favorites.value

        return schedule.asSequence()
            .mapNotNull { item ->
                val parsed = parseScheduleStart(item, today)
                    ?: return@mapNotNull null
                val start = parsed.millis
                if (start <= now || start > endMillis) {
                    return@mapNotNull null
                }

                val plan = item.transit
                val legs = plan?.legs.orEmpty()
                val matched = if (legs.isNotEmpty()) {
                    legs.mapNotNull { leg ->
                        favoriteForLeg(leg, savedFavorites)
                    }.distinctBy { it.id }
                } else {
                    matchFavoriteTexts(
                        listOf("${item.title} ${item.sub}")
                    )
                }
                if (legs.isEmpty() && matched.isEmpty()) {
                    return@mapNotNull null
                }

                val travel = resolveTravelMinutes(plan, matched)
                val depart = start - travel * 60_000L
                val hash = "${item.date}|${item.title}|${item.sub}".hashCode()
                TransitTripBriefing(
                    eventId = -kotlin.math.abs(hash.toLong()) - 1L,
                    eventTitle = item.title,
                    eventStartMillis = start,
                    eventLocation = "",
                    minutesUntilStart = (start - now) / 60_000L,
                    matched = matched,
                    subtitle = item.sub,
                    eventEndMillis = parsed.endMillis,
                    hasExplicitTime = parsed.hasExplicitTime,
                    plan = plan,
                    travelMinutes = travel,
                    departMillis = depart,
                    minutesUntilDeparture = (depart - now) / 60_000L
                )
            }
            .sortedBy { it.eventStartMillis }
            .take(MAX_BRIEFINGS)
            .toList()
    }

    fun buildBriefings(
        snapshot: CalendarSnapshot,
        now: Long = System.currentTimeMillis()
    ): List<TransitTripBriefing> {
        val endMillis = if (now > Long.MAX_VALUE - BRIEFING_WINDOW_MS) {
            Long.MAX_VALUE
        } else {
            now + BRIEFING_WINDOW_MS
        }

        return snapshot.events.asSequence()
            .filter { !it.allDay && it.beginMillis > now && it.beginMillis <= endMillis }
            .sortedBy { it.beginMillis }
            .mapNotNull { event ->
                val matched = matchFavorites(event)
                if (matched.isEmpty()) {
                    null
                } else {
                    val travel = resolveTravelMinutes(null, matched)
                    val depart = event.beginMillis - travel * 60_000L
                    TransitTripBriefing(
                        eventId = event.id,
                        eventTitle = event.title,
                        eventStartMillis = event.beginMillis,
                        eventLocation = event.location,
                        minutesUntilStart = (event.beginMillis - now) / 60_000L,
                        matched = matched,
                        eventEndMillis = event.endMillis,
                        hasExplicitTime = true,
                        plan = null,
                        travelMinutes = travel,
                        departMillis = depart,
                        minutesUntilDeparture = (depart - now) / 60_000L
                    )
                }
            }
            .take(MAX_BRIEFINGS)
            .toList()
    }
}
