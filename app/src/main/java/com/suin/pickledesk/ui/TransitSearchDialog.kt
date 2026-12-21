package com.suin.pickledesk.ui

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Divider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.suin.pickledesk.data.BusRegion
import com.suin.pickledesk.data.BusRouteStop
import com.suin.pickledesk.data.BusRouteSummary
import com.suin.pickledesk.data.FavoriteTransit
import com.suin.pickledesk.data.TransitProvider
import com.suin.pickledesk.data.TransitRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * 노선 번호 검색 → 노선도(정류장 목록) → 정류장 탭 한 번으로 즐겨찾기 저장.
 *
 * - 지역 칩: 전체 / 서울 / 경기
 * - 1단계: 노선 카드 목록 (지역 배지 · 노선번호 · 기점 ↔ 종점)
 * - 2단계: 정류장 목록 (순번 · 정류장명 · 정류소번호 · 방면/회차지)
 *   정류장을 누르면 즉시 "자주 타는 정류장·노선"에 저장된다. (중복 방지)
 */
@Composable
fun TransitSearchDialog(
    repository: TransitRepository,
    favorites: List<FavoriteTransit>,
    onSave: (FavoriteTransit) -> Unit,
    onManualInput: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var region by remember { mutableStateOf(BusRegion.ALL) }
    var query by remember { mutableStateOf("") }
    var searching by remember { mutableStateOf(false) }
    var loadingStops by remember { mutableStateOf(false) }
    var hasSearched by remember { mutableStateOf(false) }
    var results by remember { mutableStateOf<List<BusRouteSummary>>(emptyList()) }
    var notices by remember { mutableStateOf<List<String>>(emptyList()) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var selectedRoute by remember { mutableStateOf<BusRouteSummary?>(null) }
    var stops by remember { mutableStateOf<List<BusRouteStop>>(emptyList()) }
    var stopsNotice by remember { mutableStateOf("") }
    var stopFilter by remember { mutableStateOf("") }
    var savedMessage by remember { mutableStateOf<String?>(null) }

    fun toast(text: String) {
        try {
            Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
        } catch (_: Exception) {
        }
    }

    fun runSearch() {
        val term = query.trim()
        if (term.isBlank() || searching) return
        selectedRoute = null
        stops = emptyList()
        stopsNotice = ""
        savedMessage = null
        errorMessage = null
        notices = emptyList()
        results = emptyList()
        hasSearched = true
        searching = true
        scope.launch {
            try {
                val response = repository.searchBusRoutes(region, term)
                results = response.routes
                notices = response.notices
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                errorMessage = e.message ?: "노선 검색에 실패했습니다."
            } finally {
                searching = false
            }
        }
    }

    fun openRoute(route: BusRouteSummary) {
        if (loadingStops) return
        selectedRoute = route
        stops = emptyList()
        stopsNotice = ""
        stopFilter = ""
        savedMessage = null
        errorMessage = null
        loadingStops = true
        scope.launch {
            try {
                val response = repository.loadBusRouteStops(route)
                stops = response.stops
                stopsNotice = response.notice
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                errorMessage = e.message ?: "정류장 목록을 불러오지 못했습니다."
            } finally {
                loadingStops = false
            }
        }
    }

    fun isSaved(route: BusRouteSummary, stop: BusRouteStop): Boolean {
        val provider = providerFor(route.region)
        return favorites.any { saved ->
            saved.provider == provider &&
                saved.stopId.trim() == stop.stopId.trim() &&
                normalizeRouteName(saved.routeName) == normalizeRouteName(route.routeName) &&
                if (provider == TransitProvider.GYEONGGI_BUS) {
                    saved.routeId.trim() == route.routeId.trim() &&
                        saved.stopSeq == stop.seq
                } else {
                    true
                }
        }
    }

    fun saveStop(route: BusRouteSummary, stop: BusRouteStop) {
        if (stop.stopId.isBlank()) {
            savedMessage = "정류소 번호가 없어 저장할 수 없습니다."
            return
        }
        if (isSaved(route, stop)) {
            savedMessage = "이미 저장된 정류장입니다."
            toast("이미 저장된 정류장입니다.")
            return
        }
        val favorite = repository.favoriteFromBusRoute(route, stop)
        onSave(favorite)
        savedMessage = "✓ 저장됨: ${favorite.label}"
        toast("자주 타는 정류장·노선에 저장했습니다.")
    }

    val activeRoute = selectedRoute

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = if (activeRoute == null) {
                    "🚌 노선번호로 정류장 찾기"
                } else {
                    "${activeRoute.routeName} 정류장"
                },
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 470.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (activeRoute == null) {
                    // 지역 필터: 전체 / 서울 / 경기
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        BusRegion.values().forEach { option ->
                            val selected = region == option
                            val chipPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                            if (selected) {
                                Button(
                                    onClick = { if (!searching) region = option },
                                    enabled = !searching,
                                    contentPadding = chipPadding
                                ) {
                                    Text(option.label, fontSize = 12.sp)
                                }
                            } else {
                                OutlinedButton(
                                    onClick = { if (!searching) region = option },
                                    enabled = !searching,
                                    contentPadding = chipPadding
                                ) {
                                    Text(option.label, fontSize = 12.sp)
                                }
                            }
                        }
                    }

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedTextField(
                            value = query,
                            onValueChange = { query = it },
                            enabled = !searching,
                            modifier = Modifier.weight(1f),
                            label = { Text("노선 번호 (예: 1120, 3500)") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(onSearch = { runSearch() })
                        )
                        Button(
                            enabled = !searching && query.isNotBlank(),
                            onClick = { runSearch() }
                        ) {
                            Text("검색")
                        }
                    }

                    if (searching) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        Text("노선 검색 중…", fontSize = 12.sp)
                    }
                    errorMessage?.let {
                        Text(it, fontSize = 12.sp, color = DeskColors.Yellow)
                    }
                    notices.forEach {
                        Text(it, fontSize = 12.sp, color = DeskColors.Yellow)
                    }
                    if (hasSearched && !searching && results.isEmpty() &&
                        errorMessage == null && notices.isEmpty()
                    ) {
                        Text(
                            "검색 결과가 없습니다.",
                            fontSize = 12.sp,
                            color = DeskColors.TextSecondary
                        )
                    }
                    if (results.isNotEmpty()) {
                        Text(
                            "노선을 누르면 정류장 목록이 열립니다.",
                            fontSize = 11.sp,
                            color = DeskColors.TextSecondary
                        )
                    }
                    results.take(40).forEach { route ->
                        BusRouteCard(route = route, onClick = { openRoute(route) })
                    }
                    if (results.size > 40) {
                        Text(
                            "상위 40개만 표시합니다. 노선 번호를 더 정확히 입력해 주세요.",
                            fontSize = 11.sp,
                            color = DeskColors.TextSecondary
                        )
                    }
                } else {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        TextButton(
                            onClick = {
                                if (!loadingStops) {
                                    selectedRoute = null
                                    savedMessage = null
                                    errorMessage = null
                                }
                            },
                            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp)
                        ) {
                            Text("← 노선 목록", fontSize = 12.sp)
                        }
                        if (loadingStops) {
                            LinearProgressIndicator(modifier = Modifier.weight(1f))
                        }
                    }
                    BusRouteHeader(activeRoute)
                    if (loadingStops) {
                        Text("정류장을 불러오는 중…", fontSize = 12.sp)
                    }
                    errorMessage?.let {
                        Text(it, fontSize = 12.sp, color = DeskColors.Yellow)
                    }
                    if (stopsNotice.isNotBlank()) {
                        Text(
                            stopsNotice,
                            fontSize = 11.sp,
                            color = DeskColors.TextSecondary
                        )
                    }
                    if (stops.isNotEmpty()) {
                        OutlinedTextField(
                            value = stopFilter,
                            onValueChange = { stopFilter = it },
                            modifier = Modifier.fillMaxWidth(),
                            label = { Text("정류장명 검색 (선택)") },
                            singleLine = true
                        )
                        savedMessage?.let {
                            Text(it, fontSize = 12.sp, color = DeskColors.Green)
                        }
                        val filtered = if (stopFilter.isBlank()) {
                            stops
                        } else {
                            stops.filter {
                                it.name.contains(stopFilter.trim(), ignoreCase = true)
                            }
                        }
                        if (filtered.isEmpty()) {
                            Text(
                                "'${stopFilter.trim()}'에 해당하는 정류장이 없습니다.",
                                fontSize = 12.sp,
                                color = DeskColors.TextSecondary
                            )
                        }
                        filtered.forEach { stop ->
                            BusStopRow(
                                stop = stop,
                                saved = isSaved(activeRoute, stop),
                                onClick = { saveStop(activeRoute, stop) }
                            )
                        }
                    } else if (!loadingStops && errorMessage == null) {
                        Text(
                            "정류장 정보가 없습니다.",
                            fontSize = 12.sp,
                            color = DeskColors.TextSecondary
                        )
                    }
                }

                Divider(color = DeskColors.Border)

                if (activeRoute == null) {
                    TextButton(onClick = onManualInput) {
                        Text("직접 입력(arsId·nodeId)으로 추가", fontSize = 12.sp)
                    }
                } else {
                    Text(
                        "정류장을 누르면 바로 '자주 타는 정류장·노선'에 저장됩니다.",
                        fontSize = 11.sp,
                        color = DeskColors.TextSecondary
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("닫기")
            }
        }
    )
}

private fun providerFor(region: BusRegion): TransitProvider = when (region) {
    BusRegion.SEOUL -> TransitProvider.SEOUL_BUS
    BusRegion.GYEONGGI -> TransitProvider.GYEONGGI_BUS
    BusRegion.ALL -> TransitProvider.SEOUL_BUS
}

private fun normalizeRouteName(value: String): String =
    value.lowercase().filterNot { it.isWhitespace() }

private fun regionColor(region: BusRegion): androidx.compose.ui.graphics.Color =
    if (region == BusRegion.SEOUL) DeskColors.Blue else DeskColors.Green

@Composable
private fun RegionBadge(region: BusRegion) {
    Text(
        text = region.label,
        fontSize = 10.sp,
        fontWeight = FontWeight.Bold,
        color = DeskColors.Background,
        modifier = Modifier
            .background(regionColor(region), RoundedCornerShape(4.dp))
            .padding(horizontal = 5.dp, vertical = 1.dp)
    )
}

@Composable
private fun BusRouteCard(route: BusRouteSummary, onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                RegionBadge(route.region)
                Text(
                    text = route.routeName,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    color = DeskColors.TextPrimary
                )
                if (route.routeType.isNotBlank()) {
                    Text(
                        text = route.routeType,
                        fontSize = 11.sp,
                        color = DeskColors.TextSecondary
                    )
                }
                if (route.areaName.isNotBlank()) {
                    Text(
                        text = route.areaName,
                        fontSize = 11.sp,
                        color = DeskColors.TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Text(
                text = "${route.startStation.ifBlank { "기점" }} ↔ ${route.endStation.ifBlank { "종점" }}",
                fontSize = 12.sp,
                color = DeskColors.TextSecondary
            )
        }
    }
}

@Composable
private fun BusRouteHeader(route: BusRouteSummary) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            RegionBadge(route.region)
            Text(
                text = route.routeName,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                color = DeskColors.TextPrimary
            )
            if (route.routeType.isNotBlank()) {
                Text(
                    text = route.routeType,
                    fontSize = 11.sp,
                    color = DeskColors.TextSecondary
                )
            }
        }
        Text(
            text = "${route.startStation.ifBlank { "기점" }} ↔ ${route.endStation.ifBlank { "종점" }}",
            fontSize = 12.sp,
            color = DeskColors.TextSecondary
        )
    }
}

@Composable
private fun BusStopRow(stop: BusRouteStop, saved: Boolean, onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = "${stop.seq}",
                    fontSize = 11.sp,
                    color = DeskColors.TextSecondary,
                    modifier = Modifier.width(22.dp)
                )
                Text(
                    text = stop.name,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (saved) DeskColors.Green else DeskColors.TextPrimary,
                    modifier = Modifier.weight(1f)
                )
                if (stop.isTurnPoint) {
                    Text(
                        text = "회차지",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        color = DeskColors.Background,
                        modifier = Modifier
                            .background(DeskColors.Yellow, RoundedCornerShape(4.dp))
                            .padding(horizontal = 5.dp, vertical = 1.dp)
                    )
                }
                if (saved) {
                    Text(
                        text = "✓ 저장됨",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = DeskColors.Green
                    )
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (stop.stopNumber.isNotBlank()) {
                    Text(
                        text = "정류소번호 ${stop.stopNumber}",
                        fontSize = 11.sp,
                        color = DeskColors.TextSecondary
                    )
                }
                if (stop.direction.isNotBlank()) {
                    Text(
                        text = "→ ${stop.direction}",
                        fontSize = 11.sp,
                        color = DeskColors.Blue
                    )
                }
            }
        }
    }
}
