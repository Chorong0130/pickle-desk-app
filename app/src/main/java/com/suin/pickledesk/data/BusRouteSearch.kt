package com.suin.pickledesk.data

import android.util.Log
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** 노선번호 검색 지역 필터. */
enum class BusRegion(val label: String) {
    ALL("전체"),
    SEOUL("서울"),
    GYEONGGI("경기")
}

/** 검색된 버스 노선 한 건. */
data class BusRouteSummary(
    val region: BusRegion,
    val routeId: String,
    val routeName: String,
    val startStation: String,
    val endStation: String,
    val routeType: String = "",
    val areaName: String = ""
)

/** 노선도(경유 정류소) 한 건. */
data class BusRouteStop(
    val seq: Int,
    val name: String,
    val stopNumber: String,
    val stopId: String,
    val direction: String = "",
    val isTurnPoint: Boolean = false
)

data class BusRouteSearchResponse(
    val routes: List<BusRouteSummary> = emptyList(),
    val notices: List<String> = emptyList()
)

data class BusRouteStopsResponse(
    val route: BusRouteSummary,
    val stops: List<BusRouteStop> = emptyList(),
    val notice: String = ""
)

/** API 키가 비어 있거나 활용신청이 안 돼 있을 때 사용자에게 그대로 보여 줄 안내. */
class BusRouteAuthException(message: String) : IOException(message)

/**
 * 서울·경기 통합 버스 노선 번호 검색.
 *
 * - 서울: ws.bus.go.kr/api/rest/busRouteInfo (getBusRouteList / getStaionByRoute)
 * - 경기: apis.data.go.kr/6410000/busrouteservice/v2
 *         (getBusRouteListv2 / getBusRouteStationListv2)
 *
 * 두 API 모두 공공데이터포털 인증키(PUBLIC_DATA_API_KEY) 하나로 호출한다.
 */
class BusRouteSearch(private val prefs: Prefs) {

    companion object {
        private const val TAG = "BusRouteSearch"

        private const val CONNECT_TIMEOUT_MS = 6000
        private const val READ_TIMEOUT_MS = 12000

        private const val SEOUL_ROUTE_LIST_URL =
            "http://ws.bus.go.kr/api/rest/busRouteInfo/getBusRouteList"

        // 원 API 오타(getStaionByRoute)를 그대로 쓴다.
        private const val SEOUL_ROUTE_STOPS_URL =
            "http://ws.bus.go.kr/api/rest/busRouteInfo/getStaionByRoute"

        // 노선정보 권한이 없을 때 정류장 대체 조회용(버스도착정보 조회 서비스).
        private const val SEOUL_ARRIVE_ALL_URL =
            "http://ws.bus.go.kr/api/rest/arrive/getArrInfoByRouteAll"

        private const val GYEONGGI_ROUTE_LIST_URL =
            "https://apis.data.go.kr/6410000/busrouteservice/v2/getBusRouteListv2"

        private const val GYEONGGI_ROUTE_STOPS_URL =
            "https://apis.data.go.kr/6410000/busrouteservice/v2/getBusRouteStationListv2"

        const val MESSAGE_NO_KEY =
            "설정(⚙)에서 공공데이터포털 API 키를 입력해 주세요."

        const val MESSAGE_SEOUL_AUTH =
            "서울 버스 노선 정보 권한이 없습니다. 공공데이터포털에서 " +
                "'서울특별시_노선정보조회 서비스'를 활용신청(무료·자동승인)한 뒤 다시 시도해 주세요."

        const val MESSAGE_GYEONGGI_AUTH =
            "경기 버스 노선 정보 권한이 없습니다. 공공데이터포털에서 " +
                "'경기도_버스노선 조회'를 활용신청(무료·자동승인)한 뒤 다시 시도해 주세요."

        const val MESSAGE_NETWORK =
            "노선 정보를 불러오지 못했습니다. 네트워크와 API 키를 확인해 주세요."

        private val SEOUL_ROUTE_TYPES = mapOf(
            "1" to "공항",
            "2" to "마을",
            "3" to "간선",
            "4" to "지선",
            "5" to "순환",
            "6" to "광역",
            "7" to "인천",
            "8" to "경기",
            "9" to "폐지",
            "10" to "관광",
            "13" to "동행",
            "14" to "한강",
            "15" to "심야",
            "0" to "공용"
        )
    }

    suspend fun searchRoutes(
        region: BusRegion,
        query: String
    ): BusRouteSearchResponse = withContext(Dispatchers.IO) {
        val term = query.trim()
        if (term.isBlank()) return@withContext BusRouteSearchResponse()

        val apiKey = prefs.transitPublicApiKey.trim()
        if (apiKey.isBlank()) throw BusRouteAuthException(MESSAGE_NO_KEY)

        val routes = mutableListOf<BusRouteSummary>()
        val notices = mutableListOf<String>()

        if (region == BusRegion.ALL || region == BusRegion.SEOUL) {
            try {
                routes += searchSeoulRoutes(apiKey, term)
            } catch (e: CancellationException) {
                throw e
            } catch (e: BusRouteAuthException) {
                notices += e.message ?: MESSAGE_SEOUL_AUTH
            } catch (e: Exception) {
                Log.w(TAG, "서울 노선 검색 실패: ${e.javaClass.simpleName}")
                notices += "서울: " + (e.message ?: MESSAGE_NETWORK)
            }
        }

        if (region == BusRegion.ALL || region == BusRegion.GYEONGGI) {
            try {
                routes += searchGyeonggiRoutes(apiKey, term)
            } catch (e: CancellationException) {
                throw e
            } catch (e: BusRouteAuthException) {
                notices += e.message ?: MESSAGE_GYEONGGI_AUTH
            } catch (e: Exception) {
                Log.w(TAG, "경기 노선 검색 실패: ${e.javaClass.simpleName}")
                notices += "경기: " + (e.message ?: MESSAGE_NETWORK)
            }
        }

        val target = normalizeRoute(term)
        val sorted = routes.sortedWith(
            compareBy<BusRouteSummary> {
                val name = normalizeRoute(it.routeName)
                when {
                    name == target -> 0
                    name.startsWith(target) -> 1
                    else -> 2
                }
            }.thenBy { it.region.ordinal }
                .thenBy { it.routeName.length }
                .thenBy { it.routeName }
        )

        BusRouteSearchResponse(sorted, notices)
    }

    suspend fun loadRouteStops(
        route: BusRouteSummary
    ): BusRouteStopsResponse = withContext(Dispatchers.IO) {
        val apiKey = prefs.transitPublicApiKey.trim()
        if (apiKey.isBlank()) throw BusRouteAuthException(MESSAGE_NO_KEY)

        when (route.region) {
            BusRegion.SEOUL -> loadSeoulStops(apiKey, route)
            BusRegion.GYEONGGI -> loadGyeonggiStops(apiKey, route)
            BusRegion.ALL -> BusRouteStopsResponse(route)
        }
    }

    /** 정류장 한 건을 탭했을 때 저장할 즐겨찾기 항목으로 바꾼다. */
    fun favoriteFor(
        route: BusRouteSummary,
        stop: BusRouteStop
    ): FavoriteTransit {
        val stopName = stop.name.trim()
        val routeName = route.routeName.trim()
        val direction = stop.direction.trim()
        val label = buildString {
            append(routeName)
            if (stopName.isNotBlank()) {
                append(" · ")
                append(stopName)
            }
            if (direction.isNotBlank()) {
                append(" → ")
                append(direction)
            }
        }.trim()

        val isSeoul = route.region == BusRegion.SEOUL
        return FavoriteTransit(
            id = UUID.randomUUID().toString(),
            label = label.ifBlank { "새 정류장·노선" },
            provider = if (isSeoul) TransitProvider.SEOUL_BUS else TransitProvider.GYEONGGI_BUS,
            stopId = stop.stopId.trim(),
            stopName = stopName,
            routeName = routeName,
            direction = direction,
            keywords = emptyList(),
            destination = stopName,
            cityCode = if (isSeoul) "25" else "31",
            travelMinutes = 0,
            routeId = route.routeId.trim(),
            stopSeq = stop.seq
        )
    }

    // ---------------------------------------------------------
    // 서울 버스
    // ---------------------------------------------------------

    private fun searchSeoulRoutes(
        apiKey: String,
        term: String
    ): List<BusRouteSummary> {
        val url = buildString {
            append(SEOUL_ROUTE_LIST_URL)
            append("?ServiceKey=").append(encodeApiKey(apiKey))
            append("&strSrch=").append(urlEncode(term))
            append("&resultType=json")
        }
        val (code, body) = httpGet(url)
        if (isAuthFailure(code, body)) throw BusRouteAuthException(MESSAGE_SEOUL_AUTH)
        if (code !in 200..299) throw IOException("HTTP $code")
        return parseSeoulRouteList(body)
    }

    private fun parseSeoulRouteList(body: String): List<BusRouteSummary> {
        if (body.trimStart().startsWith("{")) {
            val root = JSONObject(body)
            val headerCode = root.optJSONObject("msgHeader")
                ?.let { jsonText(it, "headerCd") }.orEmpty()
            if (headerCode == "4") return emptyList()
            if (headerCode.isNotBlank() && headerCode != "0") {
                throw IOException("서울버스 응답 오류($headerCode)")
            }
            val array = root.optJSONObject("msgBody")?.optJSONArray("itemList")
                ?: return emptyList()
            val out = ArrayList<BusRouteSummary>()
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: continue
                val id = jsonText(item, "busRouteId")
                val name = jsonText(item, "busRouteNm")
                    .ifBlank { jsonText(item, "busRouteAbrv") }
                if (id.isBlank() || name.isBlank()) continue
                out += BusRouteSummary(
                    region = BusRegion.SEOUL,
                    routeId = id,
                    routeName = name,
                    startStation = jsonText(item, "stStationNm"),
                    endStation = jsonText(item, "edStationNm"),
                    routeType = SEOUL_ROUTE_TYPES[jsonText(item, "routeType")].orEmpty(),
                    areaName = jsonText(item, "corpNm")
                        .substringBefore("  ")
                        .trim()
                )
            }
            return out
        }

        val headerCode = xmlTag(body, "headerCd")
        if (headerCode == "4") return emptyList()
        if (headerCode.isNotBlank() && headerCode != "0") {
            throw IOException("서울버스 응답 오류($headerCode)")
        }
        return xmlBlocks(body, "itemList").mapNotNull { block ->
            val id = xmlTag(block, "busRouteId")
            val name = xmlTag(block, "busRouteNm")
                .ifBlank { xmlTag(block, "busRouteAbrv") }
            if (id.isBlank() || name.isBlank()) return@mapNotNull null
            BusRouteSummary(
                region = BusRegion.SEOUL,
                routeId = id,
                routeName = name,
                startStation = xmlTag(block, "stStationNm"),
                endStation = xmlTag(block, "edStationNm"),
                routeType = SEOUL_ROUTE_TYPES[xmlTag(block, "routeType")].orEmpty(),
                areaName = xmlTag(block, "corpNm").substringBefore("  ").trim()
            )
        }
    }

    private fun loadSeoulStops(
        apiKey: String,
        route: BusRouteSummary
    ): BusRouteStopsResponse {
        val url = buildString {
            append(SEOUL_ROUTE_STOPS_URL)
            append("?ServiceKey=").append(encodeApiKey(apiKey))
            append("&busRouteId=").append(urlEncode(route.routeId))
            append("&resultType=json")
        }
        val (code, body) = httpGet(url)
        if (isAuthFailure(code, body)) {
            // 노선정보 조회 권한이 없어도 버스도착정보 조회 권한이 있으면
            // 경유노선 전체 정류소 도착예정정보 API로 정류장 목록을 대신 보여 준다.
            val fallback = loadSeoulStopsFromArriveAll(apiKey, route)
            if (fallback.isNotEmpty()) {
                return BusRouteStopsResponse(
                    route = route,
                    stops = fallback,
                    notice = "정류장 목록을 도착정보 API로 표시하고 있습니다."
                )
            }
            throw BusRouteAuthException(MESSAGE_SEOUL_AUTH)
        }
        if (code !in 200..299) throw IOException("HTTP $code")
        return BusRouteStopsResponse(route, parseSeoulStops(body, route))
    }

    private fun parseSeoulStops(
        body: String,
        route: BusRouteSummary
    ): List<BusRouteStop> {
        if (body.trimStart().startsWith("{")) {
            val root = JSONObject(body)
            val headerCode = root.optJSONObject("msgHeader")
                ?.let { jsonText(it, "headerCd") }.orEmpty()
            if (headerCode == "4") return emptyList()
            if (headerCode.isNotBlank() && headerCode != "0") {
                throw IOException("서울버스 응답 오류($headerCode)")
            }
            val array = root.optJSONObject("msgBody")?.optJSONArray("itemList")
                ?: return emptyList()
            val out = ArrayList<BusRouteStop>()
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: continue
                val seq = jsonText(item, "seq").toIntOrNull() ?: continue
                val name = jsonText(item, "stationNm")
                if (name.isBlank()) continue
                val arsId = normalizeStopNumber(jsonText(item, "arsId"))
                val stationNo = normalizeStopNumber(jsonText(item, "stationNo"))
                val stationId = jsonText(item, "station")
                val number = arsId.ifBlank { stationNo }
                out += BusRouteStop(
                    seq = seq,
                    name = name,
                    stopNumber = number,
                    stopId = number.ifBlank { stationId },
                    direction = jsonText(item, "direction")
                        .ifBlank { route.endStation },
                    isTurnPoint = jsonText(item, "transYn").equals("Y", true)
                )
            }
            return out.sortedBy { it.seq }
        }

        val headerCode = xmlTag(body, "headerCd")
        if (headerCode == "4") return emptyList()
        if (headerCode.isNotBlank() && headerCode != "0") {
            throw IOException("서울버스 응답 오류($headerCode)")
        }
        return xmlBlocks(body, "itemList").mapNotNull { block ->
            val seq = xmlTag(block, "seq").toIntOrNull() ?: return@mapNotNull null
            val name = xmlTag(block, "stationNm")
            if (name.isBlank()) return@mapNotNull null
            val arsId = normalizeStopNumber(xmlTag(block, "arsId"))
            val stationNo = normalizeStopNumber(xmlTag(block, "stationNo"))
            val stationId = xmlTag(block, "station")
            val number = arsId.ifBlank { stationNo }
            BusRouteStop(
                seq = seq,
                name = name,
                stopNumber = number,
                stopId = number.ifBlank { stationId },
                direction = xmlTag(block, "direction").ifBlank { route.endStation },
                isTurnPoint = xmlTag(block, "transYn").equals("Y", true)
            )
        }.sortedBy { it.seq }
    }

    private fun loadSeoulStopsFromArriveAll(
        apiKey: String,
        route: BusRouteSummary
    ): List<BusRouteStop> {
        val url = buildString {
            append(SEOUL_ARRIVE_ALL_URL)
            append("?ServiceKey=").append(encodeApiKey(apiKey))
            append("&busRouteId=").append(urlEncode(route.routeId))
            append("&resultType=json")
        }
        val (code, body) = httpGet(url)
        if (code !in 200..299) return emptyList()
        if (!body.trimStart().startsWith("{")) return emptyList()
        val root = JSONObject(body)
        val headerCode = root.optJSONObject("msgHeader")
            ?.let { jsonText(it, "headerCd") }.orEmpty()
        if (headerCode.isNotBlank() && headerCode != "0") return emptyList()
        val array = root.optJSONObject("msgBody")?.optJSONArray("itemList")
            ?: return emptyList()
        val out = ArrayList<BusRouteStop>()
        for (index in 0 until array.length()) {
            val item = array.optJSONObject(index) ?: continue
            val seq = jsonText(item, "staOrd").toIntOrNull() ?: continue
            val name = jsonText(item, "stNm")
            if (name.isBlank()) continue
            val arsId = normalizeStopNumber(jsonText(item, "arsId"))
            val stId = jsonText(item, "stId")
            out += BusRouteStop(
                seq = seq,
                name = name,
                stopNumber = arsId,
                stopId = arsId.ifBlank { stId },
                direction = jsonText(item, "dir").ifBlank { route.endStation },
                isTurnPoint = false
            )
        }
        return out.sortedBy { it.seq }
    }

    // ---------------------------------------------------------
    // 경기 버스 (경기버스정보 v2)
    // ---------------------------------------------------------

    private fun searchGyeonggiRoutes(
        apiKey: String,
        term: String
    ): List<BusRouteSummary> {
        val url = buildString {
            append(GYEONGGI_ROUTE_LIST_URL)
            append("?serviceKey=").append(encodeApiKey(apiKey))
            append("&keyword=").append(urlEncode(term))
            append("&format=json")
        }
        val (code, body) = httpGet(url)
        if (isAuthFailure(code, body)) throw BusRouteAuthException(MESSAGE_GYEONGGI_AUTH)
        if (code !in 200..299) throw IOException("HTTP $code")
        return parseGyeonggiRouteList(body)
    }

    private fun parseGyeonggiRouteList(body: String): List<BusRouteSummary> {
        if (body.trimStart().startsWith("{")) {
            val root = JSONObject(body)
            val response = root.optJSONObject("response") ?: root
            val header = response.optJSONObject("msgHeader")
                ?: response.optJSONObject("header")
            val headerCode = header?.let {
                jsonText(it, "headerCd").ifBlank { jsonText(it, "resultCode") }
            }.orEmpty()
            if (isNoResultCode(headerCode)) return emptyList()
            if (headerCode.isNotBlank() && headerCode != "0" && headerCode != "00") {
                throw IOException("경기버스 응답 오류($headerCode)")
            }
            val bodyObj = response.optJSONObject("msgBody")
                ?: response.optJSONObject("body") ?: return emptyList()
            return jsonObjects(bodyObj.opt("busRouteList")).mapNotNull { item ->
                val id = jsonText(item, "routeId")
                val name = jsonText(item, "routeName")
                if (id.isBlank() || name.isBlank()) return@mapNotNull null
                BusRouteSummary(
                    region = BusRegion.GYEONGGI,
                    routeId = id,
                    routeName = name,
                    startStation = jsonText(item, "startStationName"),
                    endStation = jsonText(item, "endStationName"),
                    routeType = jsonText(item, "routeTypeName"),
                    areaName = jsonText(item, "regionName")
                        .ifBlank { jsonText(item, "adminName") }
                )
            }
        }

        val headerCode = xmlTag(body, "headerCd").ifBlank { xmlTag(body, "resultCode") }
        if (isNoResultCode(headerCode)) return emptyList()
        if (headerCode.isNotBlank() && headerCode != "0" && headerCode != "00") {
            throw IOException("경기버스 응답 오류($headerCode)")
        }
        return xmlBlocks(body, "busRouteList").mapNotNull { block ->
            val id = xmlTag(block, "routeId")
            val name = xmlTag(block, "routeName")
            if (id.isBlank() || name.isBlank()) return@mapNotNull null
            BusRouteSummary(
                region = BusRegion.GYEONGGI,
                routeId = id,
                routeName = name,
                startStation = xmlTag(block, "startStationName"),
                endStation = xmlTag(block, "endStationName"),
                routeType = xmlTag(block, "routeTypeName"),
                areaName = xmlTag(block, "regionName").ifBlank { xmlTag(block, "adminName") }
            )
        }
    }

    private fun loadGyeonggiStops(
        apiKey: String,
        route: BusRouteSummary
    ): BusRouteStopsResponse {
        val url = buildString {
            append(GYEONGGI_ROUTE_STOPS_URL)
            append("?serviceKey=").append(encodeApiKey(apiKey))
            append("&routeId=").append(urlEncode(route.routeId))
            append("&format=json")
        }
        val (code, body) = httpGet(url)
        if (isAuthFailure(code, body)) throw BusRouteAuthException(MESSAGE_GYEONGGI_AUTH)
        if (code !in 200..299) throw IOException("HTTP $code")
        return BusRouteStopsResponse(route, parseGyeonggiStops(body, route))
    }

    private data class GyeonggiStopRow(
        val seq: Int,
        val name: String,
        val stopId: String,
        val number: String,
        val turnSeq: Int,
        val isTurn: Boolean
    )

    private fun parseGyeonggiStops(
        body: String,
        route: BusRouteSummary
    ): List<BusRouteStop> {
        val rows = ArrayList<GyeonggiStopRow>()

        if (body.trimStart().startsWith("{")) {
            val root = JSONObject(body)
            val response = root.optJSONObject("response") ?: root
            val header = response.optJSONObject("msgHeader")
                ?: response.optJSONObject("header")
            val headerCode = header?.let {
                jsonText(it, "headerCd").ifBlank { jsonText(it, "resultCode") }
            }.orEmpty()
            if (isNoResultCode(headerCode)) return emptyList()
            if (headerCode.isNotBlank() && headerCode != "0" && headerCode != "00") {
                throw IOException("경기버스 응답 오류($headerCode)")
            }
            val bodyObj = response.optJSONObject("msgBody")
                ?: response.optJSONObject("body") ?: return emptyList()
            jsonObjects(bodyObj.opt("busRouteStationList")).forEach { item ->
                val seq = jsonText(item, "stationSeq").toIntOrNull() ?: return@forEach
                val name = jsonText(item, "stationName")
                if (name.isBlank()) return@forEach
                rows += GyeonggiStopRow(
                    seq = seq,
                    name = name,
                    stopId = jsonText(item, "stationId"),
                    number = normalizeStopNumber(jsonText(item, "mobileNo")),
                    turnSeq = jsonText(item, "turnSeq").toIntOrNull() ?: 0,
                    isTurn = jsonText(item, "turnYn").equals("Y", true)
                )
            }
        } else {
            val headerCode = xmlTag(body, "headerCd")
                .ifBlank { xmlTag(body, "resultCode") }
            if (isNoResultCode(headerCode)) return emptyList()
            if (headerCode.isNotBlank() && headerCode != "0" && headerCode != "00") {
                throw IOException("경기버스 응답 오류($headerCode)")
            }
            xmlBlocks(body, "busRouteStationList").forEach { block ->
                val seq = xmlTag(block, "stationSeq").toIntOrNull() ?: return@forEach
                val name = xmlTag(block, "stationName")
                if (name.isBlank()) return@forEach
                rows += GyeonggiStopRow(
                    seq = seq,
                    name = name,
                    stopId = xmlTag(block, "stationId"),
                    number = normalizeStopNumber(xmlTag(block, "mobileNo")),
                    turnSeq = xmlTag(block, "turnSeq").toIntOrNull() ?: 0,
                    isTurn = xmlTag(block, "turnYn").equals("Y", true)
                )
            }
        }

        val turnSeq = rows.map { it.turnSeq }.firstOrNull { it > 0 } ?: 0
        return rows.sortedBy { it.seq }.map { row ->
            // 회차점(turnSeq)을 기준으로 전반부는 종점 방향, 후반부는 기점 방향이다.
            val direction = when {
                turnSeq > 0 && row.seq <= turnSeq ->
                    "${route.endStation.ifBlank { "종점" }} 방면"
                turnSeq > 0 ->
                    "${route.startStation.ifBlank { "기점" }} 방면"
                route.endStation.isNotBlank() -> "${route.endStation} 방면"
                else -> ""
            }
            BusRouteStop(
                seq = row.seq,
                name = row.name,
                stopNumber = row.number,
                stopId = row.stopId,
                direction = direction,
                isTurnPoint = row.isTurn || (turnSeq > 0 && row.seq == turnSeq)
            )
        }
    }

    // ---------------------------------------------------------
    // HTTP / 파싱 도우미
    // ---------------------------------------------------------

    private data class HttpResult(val code: Int, val body: String)

    private fun httpGet(requestUrl: String): HttpResult {
        val connection = URL(requestUrl).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "GET"
            connection.connectTimeout = CONNECT_TIMEOUT_MS
            connection.readTimeout = READ_TIMEOUT_MS
            connection.useCaches = false
            connection.instanceFollowRedirects = false
            connection.setRequestProperty(
                "Accept",
                "application/json, application/xml, text/xml, */*"
            )
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                .orEmpty()
                .trimStart('\uFEFF')
                .trim()
            return HttpResult(code, body)
        } finally {
            connection.disconnect()
        }
    }

    private fun isAuthFailure(code: Int, body: String): Boolean {
        if (code == 401 || code == 403) return true
        val text = body.lowercase()
        return text.contains("service_key_is_not_registered") ||
            text.contains("등록되지 않은 서비스키") ||
            text.contains("invalid service key") ||
            text.contains("unauthorized")
    }

    private fun isNoResultCode(code: String): Boolean {
        return code == "4" || code == "03" || code == "3"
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

    private fun urlEncode(value: String): String =
        URLEncoder.encode(value, "UTF-8")

    private fun normalizeRoute(value: String): String =
        value.lowercase().filterNot { it.isWhitespace() }

    private fun normalizeStopNumber(value: String): String {
        val trimmed = value.trim()
        if (trimmed.isBlank() || trimmed == "0" || trimmed == "00000") return ""
        return trimmed
    }

    private fun jsonText(obj: JSONObject, key: String): String {
        if (!obj.has(key) || obj.isNull(key)) return ""
        val text = obj.opt(key)?.toString()?.trim().orEmpty()
        return if (text.equals("null", ignoreCase = true)) "" else text
    }

    private fun jsonObjects(value: Any?): List<JSONObject> = when (value) {
        is JSONObject -> listOf(value)
        is JSONArray -> (0 until value.length()).mapNotNull { value.optJSONObject(it) }
        else -> emptyList()
    }

    private fun xmlTag(xml: String, tagName: String): String {
        val tag = Regex.escape(tagName)
        val pattern = Regex(
            """<(?:[\w.-]+:)?$tag(?:\s[^>]*)?>(.*?)</(?:[\w.-]+:)?$tag\s*>""",
            setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)
        )
        val raw = pattern.find(xml)?.groupValues?.getOrNull(1)?.trim().orEmpty()
        if (raw.startsWith("<![CDATA[") && raw.endsWith("]]>")) {
            return raw.removePrefix("<![CDATA[").removeSuffix("]]>").trim()
        }
        return Regex("&(?:amp|lt|gt|quot|apos|#[0-9]+|#x[0-9a-fA-F]+);")
            .replace(raw) { match ->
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
}
