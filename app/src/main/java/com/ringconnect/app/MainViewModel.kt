package com.ringconnect.app

import android.app.Application
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.ringconnect.app.ble.*
import com.ringconnect.app.data.*
import com.ringconnect.app.health.HealthConnect
import com.ringconnect.app.health.HealthPoint
import com.ringconnect.app.protocol.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.time.*

enum class RingColor(val label: String) { SILVER("Silver"), BLACK("Black") }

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
    /** Data switched off in this app, and data allowed in Health Connect. */
    val healthOff: Set<HealthPoint> = emptySet(),
    val healthAllowed: Set<HealthPoint> = emptySet(),
    val autoSync: Boolean = true,
    /** When the last background sync was tried, and why it failed if it did. */
    val autoTime: Long? = null,
    val autoError: String? = null,
    /** Time the ring gave its newest heart reading at the last sync. */
    val newestReading: Long? = null,
    /** When the app last set the ring's clock. */
    val clockSet: Long? = null,
    val color: RingColor = RingColor.SILVER,
)

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val context: Context get() = getApplication()
    private val repository = (app as RingApp).repository
    private val prefs = repository.prefs
    private val store = repository.store
    private val log = repository.log
    private var scan: Job? = null
    private var work: Job? = null

    private val _state = MutableStateFlow(UiState(healthAvailable = HealthConnect.isAvailable(app)).withPrefs())
    val state = _state.asStateFlow()

    init {
        repository.updateSchedule()
        viewModelScope.launch(Dispatchers.IO) { repository.removeOldShares() }
        viewModelScope.launch { repository.changes.collect { refresh() } }
    }

    private fun UiState.withPrefs() = copy(
        ring = repository.ring,
        battery = prefs.getInt("battery", -1).takeIf { it >= 0 },
        firmware = prefs.getString("firmware", null),
        lastSync = repository.lastSync,
        newestReading = prefs.getLong("newestReading", 0).takeIf { it > 0 },
        autoSync = repository.autoSync,
        healthOff = repository.healthOff,
        autoTime = prefs.getLong("autoTime", 0).takeIf { it > 0 },
        clockSet = prefs.getLong("clockSet", 0).takeIf { it > 0 },
        color = RingColor.entries.find { it.name == prefs.getString("color", null) } ?: RingColor.SILVER,
        autoError = prefs.getString("autoError", null),
    )

    fun refresh() = viewModelScope.launch {
        val s = _state.value
        val today = LocalDate.now()
        val date = if (s.date == s.today) today else s.date
        val (day, trend) = withContext(Dispatchers.IO) {
            store.day(date) to (s.trendDays - 1 downTo 0).map { store.day(today.minusDays(it.toLong())) }
        }
        val health = repository.healthOn()
        val allowed = repository.healthAllowed()
        _state.update { it.withPrefs().copy(date = date, today = today, day = day, trend = trend, healthEnabled = health, healthAllowed = allowed) }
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
        withRing("Checking ${found.name}") { repository.withRing(found.address) { client ->
            if (!client.isSupported()) {
                throw RingException("${found.name} doesn't use the YCBT protocol, so this app can't sync it. Share the diagnostic log to see what it uses.",
                    logged = "this device doesn't use the YCBT protocol")
            }
            prefs.edit().putString("address", found.address).putString("name", found.name).apply()
            _state.update { it.copy(ring = PairedRing(found.address, found.name), found = emptyList(), message = "Ring added. You can sync now.") }
        } }
    }

    fun forget() {
        val ignored = prefs.getStringSet("ignored", emptySet())
        val off = repository.healthOff
        prefs.edit().clear().putStringSet("ignored", ignored).putString("color", _state.value.color.name)
            .putBoolean("autoSyncReset", true).apply()
        repository.healthOff = off
        repository.updateSchedule()
        _state.update { it.withPrefs().copy(healthEnabled = false) }
    }

    fun deleteData() = viewModelScope.launch {
        repository.deleteData()
        refresh()
    }

    fun sync() {
        val ring = _state.value.ring ?: return
        withRing("Connecting") {
            say(repository.sync(ring.address, ::busy))
            repository.updateSchedule()
        }
    }

    fun setClock() {
        val ring = _state.value.ring ?: return
        withRing("Setting the clock") { say(repository.setClock(ring.address)) }
    }

    fun setColor(color: RingColor) {
        prefs.edit().putString("color", color.name).apply()
        refresh()
    }

    fun setAutoSync(on: Boolean) {
        repository.autoSync = on
        refresh()
    }

    fun measure(type: Int) {
        val ring = _state.value.ring ?: return
        val label = if (type == Commands.MEASURE_HEART) "Heart rate" else "Blood oxygen"
        withRing("Connecting") { repository.withRing(ring.address) { client ->
            client.openSession()
            _state.update { it.copy(liveLabel = label, liveValue = null) }
            busy("Measuring. Keep your hand still")
            client.measure(type) { v -> _state.update { it.copy(liveValue = v) } }
            if (_state.value.liveValue == null) say("No reading. Make sure the ring fits snugly and try again.")
        } }
    }

    fun stop() { work?.cancel() }

    private fun busy(text: String) = _state.update { it.copy(busy = text) }

    private fun withRing(label: String, block: suspend () -> Unit) {
        if (work?.isActive == true) return
        work = viewModelScope.launch {
            busy(label)
            try {
                block()
            } catch (e: RingException) {
                say(e.message!!)
            } catch (e: SecurityException) {
                say("Allow Nearby devices for Ring Connect in Android settings.")
            } finally {
                refresh()
                _state.update { it.copy(busy = null) }
            }
        }
    }

    fun healthPermissionResult() {
        viewModelScope.launch {
            val allowed = repository.healthAllowed()
            val missing = HealthPoint.entries - repository.healthOff - allowed
            val ok = allowed.isNotEmpty()
            // Starting from the beginning also adds past readings for anything newly allowed.
            prefs.edit().putBoolean("health", ok).remove("exported").apply()
            refresh().join()
            say(when {
                !ok -> "Nothing is allowed yet. Tap Open Health Connect to allow it there."
                !repository.export() -> "Health Connect couldn't be updated."
                missing.isEmpty() -> "Health Connect is on. New data is added after each sync."
                else -> "Not allowed yet: ${missing.joinToString { it.label.lowercase() }}. You can allow it in Health Connect."
            })
        }
    }

    fun disableHealth() {
        prefs.edit().putBoolean("health", false).apply()
        _state.update { it.copy(healthEnabled = false) }
    }

    fun chosenHealth() = HealthPoint.entries.toSet() - repository.healthOff

    /** Data the user wants to send but hasn't allowed in Health Connect. */
    fun healthMissing() = chosenHealth() - _state.value.healthAllowed

    /** Returns true if Health Connect still has to be asked. Turning a point on also sends its past readings. */
    fun setHealthPoint(point: HealthPoint, on: Boolean): Boolean {
        repository.healthOff = if (on) repository.healthOff - point else repository.healthOff + point
        val s = _state.updateAndGet { it.copy(healthOff = repository.healthOff) }
        if (!on || !s.healthEnabled) return false
        if (point !in s.healthAllowed) return true
        viewModelScope.launch {
            prefs.edit().remove("exported").apply()
            if (!repository.export()) say("Health Connect couldn't be updated.")
        }
        return false
    }

    fun shareCsv(from: Context) = share(from, "ring-data.csv", "text/csv") { store.toCsv() }

    fun shareLog(from: Context, readings: Boolean) =
        share(from, if (readings) "ring-diagnostics-full.txt" else "ring-diagnostics.txt", "text/plain") {
            val version = context.packageManager.getPackageInfo(context.packageName, 0).versionName
            "Ring Connect $version, Android ${Build.VERSION.RELEASE}, ${Build.MANUFACTURER} ${Build.MODEL}\n" +
                (if (readings) log.text() else log.textWithoutReadings())
                    .ifEmpty { "Nothing recorded yet. Sync or add a ring first, then share this again." }
        }

    private fun share(from: Context, name: String, type: String, content: () -> String) = viewModelScope.launch {
        val file = withContext(Dispatchers.IO) { repository.fileToShare(name, content()) }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
        val send = Intent(Intent.ACTION_SEND).setType(type).putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        send.clipData = android.content.ClipData.newRawUri(name, uri)
        from.startActivity(Intent.createChooser(send, null))
    }
}
