package com.ringconnect.app

import android.app.Application
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.ringconnect.app.ble.*
import com.ringconnect.app.data.*
import com.ringconnect.app.health.HealthConnect
import com.ringconnect.app.protocol.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.io.File
import java.time.*

data class PairedRing(val address: String, val name: String)

data class UiState(
    val ring: PairedRing? = null,
    val battery: Int? = null,
    val firmware: String? = null,
    val lastSync: Long? = null,
    /** What the app is doing with the ring right now, or null when idle. */
    val busy: String? = null,
    val message: String? = null,
    val date: LocalDate = LocalDate.now(),
    val today: LocalDate = LocalDate.now(),
    val day: DaySummary? = null,
    val trend: List<DaySummary> = emptyList(),
    val trendDays: Int = 7,
    val scanning: Boolean = false,
    val found: List<FoundRing> = emptyList(),
    val liveLabel: String? = null,
    val liveValue: Int? = null,
    val healthAvailable: Boolean = false,
    val healthEnabled: Boolean = false,
)

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val context: Context get() = getApplication()
    private val prefs = app.getSharedPreferences("ring", Context.MODE_PRIVATE)
    private val store = Store(app)
    private val log = DiagnosticLog()
    private var scan: Job? = null
    private var work: Job? = null

    private val _state = MutableStateFlow(UiState(
        ring = prefs.getString("address", null)?.let { PairedRing(it, prefs.getString("name", null) ?: "Ring") },
        battery = prefs.getInt("battery", -1).takeIf { it >= 0 },
        firmware = prefs.getString("firmware", null),
        lastSync = prefs.getLong("lastSync", 0).takeIf { it > 0 },
        healthAvailable = HealthConnect.isAvailable(app),
    ))
    val state = _state.asStateFlow()

    init { refresh() }

    fun refresh() = viewModelScope.launch {
        val s = _state.value
        val today = LocalDate.now()
        val date = if (s.date == s.today) today else s.date
        val (day, trend) = withContext(Dispatchers.IO) {
            store.day(date) to (s.trendDays - 1 downTo 0).map { store.day(today.minusDays(it.toLong())) }
        }
        val health = prefs.getBoolean("health", false) && runCatching { HealthConnect.hasPermissions(context) }.getOrDefault(false)
        _state.update { it.copy(date = date, today = today, day = day, trend = trend, healthEnabled = health) }
    }

    fun showDate(date: LocalDate) { _state.update { it.copy(date = date) }; refresh() }
    fun showTrend(days: Int) { _state.update { it.copy(trendDays = days) }; refresh() }
    fun dismissMessage() = _state.update { it.copy(message = null) }
    fun say(text: String) = _state.update { it.copy(message = text) }

    fun startScan() {
        scan?.cancel()
        _state.update { it.copy(scanning = true, found = emptyList()) }
        scan = viewModelScope.launch {
            try {
                withTimeoutOrNull(20_000) {
                    scanForDevices(context).collect { f ->
                        _state.update { s -> s.copy(found = (s.found.filter { it.address != f.address } + f).sortedBy { it.name }) }
                    }
                }
            } catch (e: RingException) {
                say(e.message!!)
            } finally {
                _state.update { it.copy(scanning = false) }
            }
        }
    }

    /** Connects and reads the service list only. The ring is saved if this app can talk to it. */
    fun pair(found: FoundRing) {
        scan?.cancel()
        withRing("Checking ${found.name}", found.address) { client ->
            if (!client.isSupported()) {
                throw RingException("${found.name} doesn't use the YCBT protocol, so this app can't sync it. Share the diagnostic log to see what it uses.")
            }
            prefs.edit().putString("address", found.address).putString("name", found.name).apply()
            _state.update { it.copy(ring = PairedRing(found.address, found.name), found = emptyList(), message = "Ring added. You can sync now.") }
        }
    }

    fun forget() {
        prefs.edit().clear().apply()
        _state.update { it.copy(ring = null, battery = null, firmware = null, lastSync = null, healthEnabled = false) }
    }

    fun deleteData() = viewModelScope.launch {
        withContext(Dispatchers.IO) { store.clear() }
        refresh()
    }

    fun sync() {
        val ring = _state.value.ring ?: return
        withRing("Connecting", ring.address) { client ->
            client.openSession()
            readInfo(client)
            val clock = RingClock(ZoneId.systemDefault())
            var saved = 0
            val problems = mutableListOf<String>()
            for (kind in HistoryKind.entries) {
                val label = kind.label
                busy("Reading $label")
                when (val result = client.history(kind)) {
                    is HistoryDownload.State.Done -> {
                        val parsed = withContext(Dispatchers.IO) { save(kind, result.data, clock) }
                        saved += parsed.records.size
                        log.add("$kind saved=${parsed.records.size} rejected=${parsed.rejected}")
                        // A few unset records are normal. Mostly bad ones mean the format is different.
                        if (parsed.rejected > parsed.records.size) problems += "$label couldn't be understood"
                    }
                    is HistoryDownload.State.Incomplete -> problems += "$label arrived incomplete"
                    HistoryDownload.State.Unsupported -> log.add("$kind not supported by this ring")
                    else -> Unit
                }
            }
            val now = Instant.now().epochSecond
            prefs.edit().putLong("lastSync", now).apply()
            _state.update { it.copy(lastSync = now) }
            refresh().join()
            val exported = if (_state.value.healthEnabled) { busy("Updating Health Connect"); export() } else null
            say(when {
                problems.isNotEmpty() -> "Synced, but ${problems.joinToString(", ")}. Nothing was removed from the ring."
                saved == 0 -> "Synced. The ring had no records."
                exported == false -> "Synced, but Health Connect couldn't be updated."
                else -> "Synced $saved records."
            })
        }
    }

    private fun save(kind: HistoryKind, data: ByteArray, clock: RingClock): ParseResult<*> = when (kind) {
        HistoryKind.STEPS -> Records.steps(data, clock).also { store.saveSteps(it.records) }
        HistoryKind.SLEEP -> Records.sleep(data, clock).also { store.saveSleep(it.records) }
        HistoryKind.HEART -> Records.heart(data, clock).also { store.saveHeart(it.records) }
        HistoryKind.VITALS -> Records.vitals(data, clock).also { store.saveVitals(it.records) }
    }

    fun measure(type: Int) {
        val ring = _state.value.ring ?: return
        val label = if (type == Commands.MEASURE_HEART) "Heart rate" else "Blood oxygen"
        withRing("Connecting", ring.address) { client ->
            client.openSession()
            _state.update { it.copy(liveLabel = label, liveValue = null) }
            busy("Measuring. Keep your hand still")
            client.measure(type) { v -> _state.update { it.copy(liveValue = v) } }
            if (_state.value.liveValue == null) say("No reading. Make sure the ring fits snugly and try again.")
        }
    }

    fun stop() { work?.cancel() }

    private suspend fun readInfo(client: RingClient) {
        val info = client.deviceInfo() ?: return
        prefs.edit().putInt("battery", info.batteryPercent ?: -1).putString("firmware", info.firmware).apply()
        _state.update { it.copy(battery = info.batteryPercent, firmware = info.firmware) }
    }

    private fun busy(text: String) = _state.update { it.copy(busy = text) }

    private fun withRing(label: String, address: String, block: suspend (RingClient) -> Unit) {
        if (work?.isActive == true) return
        work = viewModelScope.launch {
            busy(label)
            val client = RingClient(context, log)
            try {
                client.connect(address)
                block(client)
            } catch (e: RingException) {
                log.add("failed: ${e.message}")
                say(e.message!!)
            } catch (e: SecurityException) {
                say("Allow Nearby devices for Ring Connect in Android settings.")
            } finally {
                client.close()
                _state.update { it.copy(busy = null) }
            }
        }
    }

    fun healthPermissionResult(granted: Set<String>) {
        val ok = granted.containsAll(HealthConnect.permissions)
        prefs.edit().putBoolean("health", ok).apply()
        _state.update { it.copy(healthEnabled = ok) }
        viewModelScope.launch {
            if (!ok) say("Health Connect needs all four permissions to be turned on.")
            else say(if (export()) "Health Connect is on. New data is added after each sync." else "Health Connect couldn't be updated.")
        }
    }

    fun disableHealth() {
        prefs.edit().putBoolean("health", false).apply()
        _state.update { it.copy(healthEnabled = false) }
    }

    private suspend fun export(): Boolean = withContext(Dispatchers.IO) {
        try {
            // Go back three days each time, because the ring can add to recent records.
            val since = (prefs.getLong("exported", 0) - 3 * RingClock.DAY).coerceAtLeast(0)
            val started = Instant.now().epochSecond
            val count = HealthConnect.export(context, store, since)
            log.add("health connect records=$count")
            prefs.edit().putLong("exported", started).apply()
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.add("health connect failed: $e")
            false
        }
    }

    fun shareCsv(from: Context) = share(from, "ring-data.csv", "text/csv") { store.toCsv() }

    fun shareLog(from: Context) = share(from, "ring-diagnostics.txt", "text/plain") {
        log.text().ifEmpty { "Nothing recorded yet. Sync or add a ring first, then share this again." }
    }

    private fun share(from: Context, name: String, type: String, content: () -> String) = viewModelScope.launch {
        val file = withContext(Dispatchers.IO) {
            File(context.cacheDir, "shared").apply { mkdirs() }.resolve(name).apply { writeText(content()) }
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
        val send = Intent(Intent.ACTION_SEND).setType(type).putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        send.clipData = android.content.ClipData.newRawUri(name, uri)
        from.startActivity(Intent.createChooser(send, null))
    }

    override fun onCleared() = store.close()
}

val HistoryKind.label get() = when (this) {
    HistoryKind.STEPS -> "steps"
    HistoryKind.SLEEP -> "sleep"
    HistoryKind.HEART -> "heart rate"
    HistoryKind.VITALS -> "blood oxygen"
}
