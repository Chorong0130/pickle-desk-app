package com.suin.pickledesk.data

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import kotlinx.coroutines.Dispatchers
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
import java.util.Calendar
import java.util.Locale
import java.util.UUID

enum class TransitProvider {
    SEOUL_BUS,
    TAGO_BUS,
    SEOUL_SUBWAY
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
    val cityCode: String = "25"
)

data class TransitArrival(
    val routeName: String,
    val direction: String,
    val firstMessage: String,
    val secondMessage: String,
    val remainingStops: Int?,
    val matchKeys: List<String> = emptyList()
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
    val subtitle: String = ""
)

class TransitRepository(
    context: Context,
    private val prefs: Prefs
) {

    companion object {

        private const val TAG = "TransitRepository"

        private const val PREFS_NAME = "pickle_desk_transit"
        private const val KEY_FAVORITES_JSON = "favorites_json"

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

        private const val SEOUL_BUS_URL =
            "http://ws.bus.go.kr/api/rest/stationinfo/getStationByUid"

        private const val TAGO_BUS_URL =
            "https://apis.data.go.kr/1613000/ArvlInfoInqireService/" +
                "getSttnAcctoArvlPrearngeInfoList"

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
     * 신규 설치에서는 즐겨찾기를 비워 두고 사용자가 직접 추가한다.
     * 특정인의 통근 경로를 코드에 넣지 않기 위한 선택이다.
     *
     * 빈 배열을 한 번 저장해 두는 이유는 "아직 초기화되지 않음"과
     * "사용자가 전부 삭제함"을 구분하기 위해서다.
     */
    fun seedDefaultsIfNeeded() {

        synchronized(storageLock) {
            try {
                val preferences = storage ?: return

                if (preferences.contains(KEY_FAVORITES_JSON)) {
                    readFavoritesFromStorage()?.let { saved ->
                        _favorites.value = saved
                    }
                    return
                }

                saveFavoritesToStorage(emptyList())

                Unit

            } catch (e: Exception) {
                Log.e(
                    TAG,
                    "기본 즐겨찾기 초기화 실패: ${e.javaClass.simpleName}"
                )
            }
        }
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
                            }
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
                message = MESSAGE_ERROR,
                updatedAt = System.currentTimeMillis()
            )
        }
    }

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
                fallbackDirection = favorite.direction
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
                fallbackDirection = favorite.direction
            )
        }
    }

    private fun createSeoulBusArrival(
        routeName: String,
        busRouteAbrv: String,
        direction: String,
        firstMessage: String,
        secondMessage: String,
        fallbackDirection: String
    ): TransitArrival?
    {
        val first = firstMessage.trim()
        val second = secondMessage.trim()
        if (first.isBlank() && second.isBlank()) return null

        val primary = first.ifBlank { second }

        val originalRouteName = routeName.trim()
        val abbreviatedRouteName = busRouteAbrv.trim()

        /*
         * 경기 직행좌석 노선은 서울 버스 API에서
         * 3500포천, 3100의정부 같은 이름으로 내려올 수 있다.
         *
         * 화면에는 약칭을 우선 표시하고, 노선 매칭에는
         * 원래 노선명과 약칭을 모두 사용한다.
         */
        val displayRouteName = abbreviatedRouteName
            .ifBlank { originalRouteName }

        val matchKeys = listOf(
            originalRouteName,
            abbreviatedRouteName
        ).filter { it.isNotBlank() }

        return TransitArrival(
            routeName = displayRouteName,
            direction = direction.trim().ifBlank {
                fallbackDirection
            },
            firstMessage = primary,
            secondMessage = if (first.isBlank()) "" else second,
            remainingStops = parseRemainingStops(primary),
            matchKeys = matchKeys
        )
    }

    private fun parseRemainingStops(message: String): Int? {
        return remainingStopsPatterns.firstNotNullOfOrNull { pattern ->
            pattern.find(message)?.groupValues?.getOrNull(1)?.toIntOrNull()
        }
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
                remainingStops = first.remainingStops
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

            TransitArrival(
                routeName = lineName,
                direction = direction,
                firstMessage = first,
                secondMessage = currentLocation.takeUnless { it == first }.orEmpty(),
                remainingStops = parseRemainingStops(first)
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

    private fun parseScheduleStart(
        item: ScheduleItem,
        today: Calendar
    ): Long? {
        val date = scheduleDatePattern.matchEntire(item.date.trim())
            ?: return null
        val month = date.groupValues[1].toIntOrNull() ?: return null
        val day = date.groupValues[2].toIntOrNull() ?: return null

        val range = scheduleRangePattern.find("${item.title} ${item.sub}")
        val hour = range?.groupValues?.get(1)?.toIntOrNull() ?: 8
        val minute = range?.groupValues?.get(2)?.toIntOrNull() ?: 0
        if (hour !in 0..23 || minute !in 0..59) return null
        if (range != null) {
            val endHour = range.groupValues[3].toIntOrNull() ?: return null
            val endMinute = range.groupValues[4].toIntOrNull() ?: return null
            if (endHour !in 0..23 || endMinute !in 0..59) return null
        }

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
                // 윤년 날짜가 다음 해에 존재하지 않으면 제외한다.
                if (start.get(Calendar.DAY_OF_MONTH) != day) return null
            }
            start.set(Calendar.HOUR_OF_DAY, hour)
            start.set(Calendar.MINUTE, minute)
            start.timeInMillis
        } catch (_: IllegalArgumentException) {
            null
        }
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

        return schedule.asSequence()
            .mapNotNull { item ->
                val start = parseScheduleStart(item, today)
                    ?: return@mapNotNull null
                if (start <= now || start > endMillis) {
                    return@mapNotNull null
                }
                val matched = matchFavoriteTexts(
                    listOf("${item.title} ${item.sub}")
                )
                if (matched.isEmpty()) return@mapNotNull null

                val hash = "${item.date}|${item.title}|${item.sub}".hashCode()
                TransitTripBriefing(
                    eventId = -kotlin.math.abs(hash.toLong()) - 1L,
                    eventTitle = item.title,
                    eventStartMillis = start,
                    eventLocation = "",
                    minutesUntilStart = (start - now) / 60_000L,
                    matched = matched,
                    subtitle = item.sub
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
                    TransitTripBriefing(
                        eventId = event.id,
                        eventTitle = event.title,
                        eventStartMillis = event.beginMillis,
                        eventLocation = event.location,
                        minutesUntilStart = (event.beginMillis - now) / 60_000L,
                        matched = matched
                    )
                }
            }
            .take(MAX_BRIEFINGS)
            .toList()
    }
}
