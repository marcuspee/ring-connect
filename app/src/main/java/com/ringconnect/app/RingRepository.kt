package com.ringconnect.app

import android.app.Application
import android.content.Context
import com.ringconnect.app.ble.*
import com.ringconnect.app.data.*
import com.ringconnect.app.health.HealthConnect
import com.ringconnect.app.health.HealthPoint
import com.ringconnect.app.protocol.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.UUID

class RingApp : Application() {
    val repository by lazy { RingRepository(this) }
}

/** Shared by the screens and the background job, so only one of them talks to the ring at a time. */
class RingRepository(private val context: Context) {
    val prefs = context.getSharedPreferences("ring", Context.MODE_PRIVATE)
    val store = Store(context)
    val log = DiagnosticLog()
    private val lock = Mutex()
    private val _changes = MutableStateFlow(0)

    /** Changes whenever a background sync finishes. */
    val changes = _changes.asStateFlow()

    init {
        // The clock test in 0.4.0 could switch background sync off and leave it off. Put it back to its default once.
        if (!prefs.contains("autoSyncReset")) prefs.edit().remove("autoSync").putBoolean("autoSyncReset", true).apply()
    }

    /** Longest a download may take, in case a faulty ring never stops sending. */
    internal var syncLimit = 5 * 60_000L

    private val shared = File(context.cacheDir, "shared")

    val ring get() = prefs.getString("address", null)?.let { PairedRing(it, prefs.getString("name", null) ?: "Ring") }
    val lastSync get() = prefs.getLong("lastSync", 0).takeIf { it > 0 }

    var autoSync: Boolean
        get() = prefs.getBoolean("autoSync", true)
        set(on) { prefs.edit().putBoolean("autoSync", on).apply(); updateSchedule() }

    /** Background sync only starts once the user has synced this ring by hand. */
    fun updateSchedule() = SyncJob.schedule(context, autoSync && ring != null && lastSync != null)

    /** Data the user has switched off for Health Connect. Everything is on by default. */
    var healthOff: Set<HealthPoint>
        get() = prefs.getStringSet("healthOff", emptySet())!!.let { off -> HealthPoint.entries.filter { it.name in off }.toSet() }
        set(off) = prefs.edit().putStringSet("healthOff", off.map { it.name }.toSet()).apply()

    suspend fun healthAllowed() = runCatching { HealthConnect.allowed(context) }.getOrDefault(emptySet())

    suspend fun healthOn() = prefs.getBoolean("health", false) && healthAllowed().isNotEmpty()

    suspend fun <T> withRing(address: String, block: suspend (RingClient) -> T): T = lock.withLock {
        val client = RingClient(context, log)
        try {
            client.connect(address)
            block(client)
        } catch (e: RingException) {
            log.add("failed: ${e.logged}")
            throw e
        } finally {
            client.close()
        }
    }

    /** Downloads everything on the ring, saves it, and updates Health Connect if that's on. Returns a summary to show. */
    suspend fun sync(address: String, progress: (String) -> Unit = {}): String = withRing(address) { client ->
        val (saved, problems) = withTimeoutOrNull(syncLimit) { download(client, address, progress) }
            ?: throw RingException("The ring took too long to answer. Try again.")
        val exported = if (healthOn()) { progress("Updating Health Connect"); export() } else null
        when {
            problems.isNotEmpty() -> "Synced, but ${problems.joinToString(", ")}. Nothing was removed from the ring."
            saved == 0 -> "Synced. The ring had no records."
            exported == false -> "Synced, but Health Connect couldn't be updated."
            else -> "Synced $saved records."
        }
    }

    /** Returns how many records were saved, and what went wrong. */
    private suspend fun download(client: RingClient, address: String, progress: (String) -> Unit): Pair<Int, List<String>> {
        client.openSession()
        client.deviceInfo()?.let {
            prefs.edit().putInt("battery", it.batteryPercent ?: -1).putString("firmware", it.firmware).apply()
        }
        val clock = RingClock(ZoneId.systemDefault())
        var saved = 0
        var newest: Long? = null
        val problems = mutableListOf<String>()
        for (kind in HistoryKind.entries) {
            val label = kind.label
            progress("Reading $label")
            when (val result = client.history(kind)) {
                is HistoryDownload.State.Done -> {
                    val data = withoutTestReadings(kind, result.data)
                    if (kind == HistoryKind.HEART) newest = Records.lastHeartTime(data, clock)
                    val parsed = withContext(Dispatchers.IO) { save(kind, data, clock) }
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
        // The ring may have been removed from the app while this was running.
        if (ring?.address == address) {
            prefs.edit().putLong("lastSync", Instant.now().epochSecond).putLong("newestReading", newest ?: 0).apply()
        }
        return saved to problems
    }

    /** Sets the ring's clock to this phone's local time. */
    suspend fun setClock(address: String): String = withRing(address) { client ->
        client.openSession()
        val reply = client.setClock(LocalDateTime.now())
        when (reply) {
            0 -> {
                prefs.edit().putLong("clockSet", Instant.now().epochSecond).apply()
                "The ring's clock is set to this phone's time."
            }
            null -> "The ring didn't confirm the new time. Try again."
            else -> "The ring refused the new time (code %02X).".format(reply)
        }
    }

    /** One hourly attempt. Failure is normal when the ring is out of range, so it is only noted. */
    suspend fun backgroundSync() {
        val address = ring?.address ?: return
        val last = lastSync ?: return
        if (!autoSync || lock.isLocked || Instant.now().epochSecond - last in 0 until 15 * 60) return
        log.add("background sync")
        val error = try {
            withTimeout(4 * 60_000L) { sync(address) }.takeIf { it.startsWith("Synced, but") }
        } catch (e: TimeoutCancellationException) {
            "The ring took too long to answer."
        } catch (e: RingException) {
            e.message
        } catch (e: SecurityException) {
            "Allow Nearby devices for Ring Connect in Android settings."
        }
        if (ring?.address == address) {
            prefs.edit().putLong("autoTime", Instant.now().epochSecond).putString("autoError", error).apply()
        }
        _changes.update { it + 1 }
    }

    /** Writes a file to share, in a folder of its own so that access given to an earlier one doesn't cover it. */
    fun fileToShare(name: String, text: String): File {
        removeOldShares()
        return shared.resolve(UUID.randomUUID().toString()).apply { mkdirs() }.resolve(name).apply { writeText(text) }
    }

    /** Yesterday's files have been read by now. Newer ones may still be open in another app. */
    fun removeOldShares() {
        val old = System.currentTimeMillis() - RingClock.DAY * 1000
        shared.listFiles()?.filter { it.lastModified() < old }?.forEach { it.deleteRecursively() }
    }

    /** Removes every reading this app holds, including exports and the log. The ring and Health Connect keep theirs. */
    suspend fun deleteData() = withContext(Dispatchers.IO) {
        store.clear()
        shared.deleteRecursively()
        log.clear()
        prefs.edit().remove("newestReading").apply()
    }

    /** Version 0.4.0 had a clock test. The ring still holds its readings, stamped with the wrong time, so they have to be skipped every time. */
    private fun withoutTestReadings(kind: HistoryKind, data: ByteArray): ByteArray {
        val ignored = prefs.getStringSet("ignored", emptySet())!!
        if (kind == HistoryKind.SLEEP || ignored.isEmpty()) return data
        val records = kind.split(data)
        val kept = records.filter { kind.key(it) !in ignored }
        return if (kept.size == records.size) data else kept.fold(ByteArray(0)) { all, r -> all + r }
    }

    private fun save(kind: HistoryKind, data: ByteArray, clock: RingClock): ParseResult<*> = when (kind) {
        HistoryKind.STEPS -> Records.steps(data, clock).also { store.saveSteps(it.records) }
        HistoryKind.SLEEP -> Records.sleep(data, clock).also { store.saveSleep(it.records) }
        HistoryKind.HEART -> Records.heart(data, clock).also { store.saveHeart(it.records) }
        HistoryKind.VITALS -> Records.vitals(data, clock).also { store.saveVitals(it.records) }
    }

    suspend fun export(): Boolean = withContext(Dispatchers.IO) {
        try {
            // Go back three days each time, because the ring can add to recent records.
            val since = (prefs.getLong("exported", 0) - 3 * RingClock.DAY).coerceAtLeast(0)
            val started = Instant.now().epochSecond
            val count = HealthConnect.export(context, store, since, HealthPoint.entries.toSet() - healthOff)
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
}

val HistoryKind.label get() = when (this) {
    HistoryKind.STEPS -> "steps"
    HistoryKind.SLEEP -> "sleep"
    HistoryKind.HEART -> "heart rate"
    HistoryKind.VITALS -> "blood oxygen"
}

/** Splits a download into records. Sleep records vary in length and can't be split this way. */
fun HistoryKind.split(data: ByteArray): List<ByteArray> {
    val size = when (this) {
        HistoryKind.STEPS -> Records.STEP_SIZE
        HistoryKind.HEART -> Records.HEART_SIZE
        HistoryKind.VITALS -> Records.VITALS_SIZE
        HistoryKind.SLEEP -> error("variable length")
    }
    return (0 until data.size / size).map { data.copyOfRange(it * size, (it + 1) * size) }
}

fun HistoryKind.key(record: ByteArray) = "$name:${record.hex()}"
