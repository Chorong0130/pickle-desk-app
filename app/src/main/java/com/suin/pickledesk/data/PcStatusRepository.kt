package com.suin.pickledesk.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

data class PcStatusState(
    val loading: Boolean = false,
    val online: Boolean = false,
    val hostname: String = "",
    val cpuPercent: Double? = null,
    val ramUsedPercent: Double? = null,
    val ramTotalMb: Double? = null,
    val ramFreeMb: Double? = null,
    val diskFreeGb: Double? = null,
    val diskUsedPercent: Double? = null,
    val uptimeSeconds: Long? = null,
    val updatedAt: String = "",
    val lastError: String? = null,
    val busy: Boolean = false,
    val message: String? = null
)

class PcStatusRepository(prefs: Prefs) {
    private val api = HomeControlApi(prefs)
    private val mutex = Mutex()
    private val _state = MutableStateFlow(PcStatusState())
    val state = _state.asStateFlow()

    private fun JSONObject.number(key: String): Double? = optDouble(key).takeIf { it.isFinite() }

    suspend fun refresh() = mutex.withLock {
        _state.value = _state.value.copy(loading = true, lastError = null)
        try {
            val j = api.session().pcStatus()
            _state.value = _state.value.copy(
                online = j.optBoolean("online"), hostname = j.optString("hostname"),
                cpuPercent = j.number("cpuPercent"), ramUsedPercent = j.number("ramUsedPercent"),
                ramTotalMb = j.number("ramTotalMb"), ramFreeMb = j.number("ramFreeMb"),
                diskFreeGb = j.number("diskFreeGb"), diskUsedPercent = j.number("diskUsedPercent"),
                uptimeSeconds = j.number("uptimeSeconds")?.toLong(), updatedAt = j.optString("updatedAt")
            )
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { _state.value = _state.value.copy(online = false, lastError = "PC 상태 조회 실패") }
        finally { _state.value = _state.value.copy(loading = false) }
    }

    suspend fun monitorOff() = command { api.session().monitorOff(); "화면 끄기 요청 완료" }
    suspend fun restart(dryRun: Boolean) = command {
        val j = api.session().restart(dryRun)
        if (j.optBoolean("dryRun")) "모의실행: ${j.optString("command")}" else "재부팅 요청 완료"
    }

    private suspend fun command(action: suspend () -> String) = mutex.withLock {
        _state.value = _state.value.copy(busy = true, lastError = null, message = null)
        try { _state.value = _state.value.copy(message = action()) }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { _state.value = _state.value.copy(lastError = "명령 결과 확인 실패 (자동 재시도하지 않음)") }
        finally { _state.value = _state.value.copy(busy = false) }
    }
}
