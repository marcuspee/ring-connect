package com.ringconnect.app

import android.bluetooth.*
import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.ringconnect.app.ble.*
import com.ringconnect.app.data.DiagnosticLog
import com.ringconnect.app.protocol.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowBluetoothGatt
import java.util.UUID

/** Runs the real Bluetooth client against a simulated ring, on Android versions with the old and new Bluetooth calls. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30, 34])
class FakeRingTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val adapter = context.getSystemService(BluetoothManager::class.java).adapter.also { shadowOf(it).setEnabled(true) }
    private val address = "AA:BB:CC:00:11:22"
    private val log = DiagnosticLog()
    private fun uuid(s: String) = UUID.fromString("$s-7333-be46-b7ae-689e71722bd5")
    private val writes = mutableListOf<String>()

    private fun service(first: String): BluetoothGattService {
        val s = BluetoothGattService(uuid(first), BluetoothGattService.SERVICE_TYPE_PRIMARY)
        for ((n, p) in listOf("1" to 0x28, "3" to 0x10)) {
            val c = BluetoothGattCharacteristic(uuid(first.dropLast(1) + n), p, 0x11)
            c.addDescriptor(BluetoothGattDescriptor(UUID.fromString("00002902-0000-1000-8000-00805f9b34fb"), 0x11))
            s.addCharacteristic(c)
        }
        return s
    }

    /** Runs [block] while playing the ring's side of the conversation. */
    private fun <T> withFakeRing(serviceId: String, reply: (Frame) -> List<Frame>, block: suspend (RingClient) -> T): T {
        val client = RingClient(context, log)
        return playRing(serviceId, reply, log) { try { block(client) } finally { client.close() } }
    }

    private fun <T> playRing(serviceId: String, reply: (Frame) -> List<Frame>, log: DiagnosticLog, skip: Int = 0, block: suspend () -> T): T {
        val service = service(serviceId)
        val result = CoroutineScope(Dispatchers.Default).async { block() }
        var gatt: BluetoothGatt? = shadowOf(adapter.getRemoteDevice(address)).bluetoothGatts.lastOrNull()
        val handled = (0 until skip).toMutableSet()
        val deadline = System.currentTimeMillis() + 20_000
        while (!result.isCompleted) {
            check(System.currentTimeMillis() < deadline) { "stuck:\n${log.text()}" }
            shadowOf(Looper.getMainLooper()).idle()
            val g = shadowOf(adapter.getRemoteDevice(address)).bluetoothGatts.lastOrNull()
            if (g != null && g !== gatt) {
                gatt = g
                val shadow = shadowOf(g) as ShadowBluetoothGatt
                shadow.addDiscoverableService(service)
                shadow.gattCallback.onConnectionStateChange(g, 0, BluetoothProfile.STATE_CONNECTED)
            }
            val sent = log.text().lines().filter { " > " in it }.map { it.substringAfter(" > ") }
            sent.forEachIndexed { i, hex ->
                if (handled.add(i)) {
                    writes += hex
                    Thread.sleep(30) // Let the client see its write confirmed first.
                    val frame = FrameAssembler().append(hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()).single()
                    val c = service.characteristics.last()
                    for (chunk in reply(frame).flatMap { it.encode().toList() }.chunked(20)) {
                        val v = chunk.toByteArray()
                        val callback = (shadowOf(gatt) as ShadowBluetoothGatt).gattCallback
                        @Suppress("DEPRECATION")
                        if (android.os.Build.VERSION.SDK_INT >= 33) callback.onCharacteristicChanged(gatt!!, c, v)
                        else { c.value = v; callback.onCharacteristicChanged(gatt!!, c) }
                    }
                }
            }
            Thread.sleep(5)
        }
        return runBlocking { result.await() }
    }

    @Test fun fullHeartRateSync() {
        val body = ByteArray(6 * 40) { (it % 250).toByte() }
        val (info, history) = withFakeRing("be940000", { f ->
            when (f.group to f.command) {
                2 to 0 -> listOf(Frame(2, 0, byteArrayOf(1, 0, 32, 2, 0, 87)))
                5 to 6 -> listOf(Frame(5, 6, byteArrayOf(40, 0, 2, 0, 0, 0, -16, 0, 0, 0)),
                    Frame(5, 0x15, body.copyOf(120)), Frame(5, 0x15, body.copyOfRange(120, 240)),
                    Frame(5, 0x80, byteArrayOf(2, 0, -16, 0, 0, 0)))
                else -> emptyList()
            }
        }) { c -> c.connect(address); assertTrue(c.isSupported()); c.openSession(); c.deviceInfo() to c.history(HistoryKind.HEART) }
        assertEquals(DeviceInfo("2.32", 87), info)
        assertArrayEquals(body, (history as HistoryDownload.State.Done).data)
        assertTrue("> 0580070000" in log.text().lines().last { " > " in it }) // The download was acknowledged.
    }

    private fun u32(v: Long) = ByteArray(4) { (v shr (8 * it)).toByte() }

    @Test fun backgroundSyncSavesDataAndSendsOnlyAllowedCommands() {
        val repo = (context as RingApp).repository
        val jobs = context.getSystemService(android.app.job.JobScheduler::class.java)
        repo.prefs.edit().putString("address", address).apply()
        repo.updateSchedule()
        assertNull(jobs.getPendingJob(SyncJob.ID)) // Not before a first sync by hand.
        runBlocking { repo.backgroundSync() }
        assertEquals("", repo.log.text())

        repo.prefs.edit().putLong("lastSync", 1).apply()
        repo.updateSchedule()
        assertEquals(3_600_000L, jobs.getPendingJob(SyncJob.ID)!!.intervalMillis)

        val at = java.time.LocalDateTime.now().minusMinutes(10).withNano(0)
        val reading = u32(at.toEpochSecond(java.time.ZoneOffset.UTC) - RingClock.EPOCH_2000) + byteArrayOf(0, 72)
        playRing("be940000", { f ->
            when (f.group to f.command) {
                2 to 0 -> listOf(Frame(2, 0, byteArrayOf(1, 0, 32, 2, 0, 87)))
                5 to 6 -> listOf(Frame(5, 6, byteArrayOf(1, 0, 1, 0, 0, 0, 6, 0, 0, 0)), Frame(5, 0x15, reading),
                    Frame(5, 0x80, byteArrayOf(1, 0, 6, 0, 0, 0)))
                5 to 0x80 -> emptyList()
                else -> listOf(Frame(f.group, f.command, byteArrayOf(0, 0)))
            }
        }, repo.log) { repo.backgroundSync() }

        val epoch = at.atZone(java.time.ZoneId.systemDefault()).toEpochSecond()
        assertEquals(listOf(HeartRecord(epoch, 72)), repo.store.heart(0, Long.MAX_VALUE))
        assertEquals(epoch, repo.prefs.getLong("newestReading", 0))
        assertNull(repo.prefs.getString("autoError", null))
        assertTrue(repo.prefs.getLong("autoTime", 0) > 0)
        assertEquals(1, repo.changes.value)
        val sent = repo.log.text().lines().filter { " > " in it }.map { it.substringAfter(" > ").take(4) }
        assertEquals(listOf("0200", "0502", "0504", "0506", "0580", "0509"), sent)

        repo.autoSync = false
        assertNull(jobs.getPendingJob(SyncJob.ID))
    }

    @Test fun unreachableRingIsNotedNotThrown() {
        val repo = (context as RingApp).repository
        shadowOf(adapter).setEnabled(false)
        repo.prefs.edit().putString("address", address).putLong("lastSync", 1).apply()
        runBlocking { repo.backgroundSync() }
        assertEquals("Bluetooth is off. Turn it on and try again.", repo.prefs.getString("autoError", null))
        assertEquals(1L, repo.lastSync)
    }

    @Test fun unknownRingIsNeverWrittenTo() {
        val supported = withFakeRing("ab340000", { emptyList() }) { c -> c.connect(address); c.isSupported() }
        assertFalse(supported)
        assertTrue(writes.isEmpty())
        assertTrue("service ab340000" in log.text())
    }

    /** A ring with a clock that understands one format, and stores a reading when measured. */
    private inner class ClockRing(val understands: ClockFormat?, val refuses: Boolean = false, val stores: Boolean = true) {
        val noon: java.time.LocalDateTime = java.time.LocalDate.now().minusDays(1).atTime(12, 0)
        var shift = 0L // How far its clock is from the phone's.
        var data = record(-600)
        fun record(offset: Long) = u32(noon.toEpochSecond(java.time.ZoneOffset.UTC) - RingClock.EPOCH_2000 + offset) + byteArrayOf(0, 70)
        fun reply(f: Frame): List<Frame> = when (f.group to f.command) {
            1 to 0 -> {
                for (s in listOf(0L, 3600L)) if (understands != null && f.payload.contentEquals(Commands.setClock(understands, noon.plusSeconds(s)).payload)) shift = s
                listOf(Frame(1, 0, byteArrayOf(if (refuses) -4 else 0)))
            }
            3 to 0x2F -> { if (stores && f.payload[0] == 1.toByte()) data += record(shift); emptyList() }
            5 to 6 -> listOf(Frame(5, 6, byteArrayOf(1, 0)), Frame(5, 0x15, data), Frame(5, 0x80, byteArrayOf(1, 0) + u32(data.size.toLong())))
            5 to 0x80 -> emptyList()
            else -> listOf(Frame(f.group, f.command, byteArrayOf(0, 0)))
        }
    }

    private fun repoWithRing() = (context as RingApp).repository.also {
        it.prefs.edit().putString("address", address).putLong("lastSync", 1).apply()
    }

    private fun clockTest(ring: ClockRing, format: ClockFormat): RingRepository {
        val repo = repoWithRing()
        val tester = ClockTester(repo, measureMillis = 200) { ring.noon }
        playRing("be940000", ring::reply, repo.log, skip = repo.log.text().lines().count { " > " in it }) { tester.start(address, format) }
        return repo
    }

    @Test fun clockTestFindsWorkingFormatAndSetsClockBack() {
        for (format in ClockFormat.entries) {
            val ring = ClockRing(understands = format)
            val repo = clockTest(ring, format)
            assertTrue(repo.prefs.getString("clockResult", "")!!, "It works" in repo.prefs.getString("clockResult", "")!!)
            assertNull(repo.clockTest)
            assertEquals(0L, ring.shift)
            assertEquals(1, repo.prefs.getStringSet("ignored", null)!!.count { it.endsWith(HistoryKind.HEART.key(ring.record(3600)).substringAfter(":")) })
        }
    }

    @Test fun clockTestReportsRefusalAndNoEffect() {
        var repo = clockTest(ClockRing(null, refuses = true), ClockFormat.SECONDS)
        assertTrue("refused it (code FC)" in repo.prefs.getString("clockResult", "")!!)
        repo = clockTest(ClockRing(understands = ClockFormat.FIELDS), ClockFormat.SECONDS)
        assertTrue("no effect" in repo.prefs.getString("clockResult", "")!!)
        assertNull(repo.clockTest)
        assertNull(repo.prefs.getStringSet("ignored", null))
    }

    @Test fun wrongTimeTurnsBackgroundSyncOff() {
        val ring = ClockRing(null)
        val repo = repoWithRing()
        playRing("be940000", { f ->
            if (f.group == 1) ring.shift = -11 * 3600L
            ring.reply(f)
        }, repo.log) { ClockTester(repo, measureMillis = 200) { ring.noon }.start(address, ClockFormat.SECONDS) }
        val result = repo.prefs.getString("clockResult", "")!!
        assertTrue(result, "about 11 h 0 min behind this phone" in result)
        assertFalse(repo.autoSync)
        assertEquals(1, repo.prefs.getStringSet("ignored", null)!!.size)
    }

    @Test fun unfinishedClockTestPausesSyncUntilEnded() {
        val ring = ClockRing(ClockFormat.SECONDS, stores = false)
        val repo = clockTest(ring, ClockFormat.SECONDS)
        assertEquals(ClockFormat.SECONDS, repo.clockTest)
        assertEquals(3600L, ring.shift)
        val before = repo.log.text()
        runBlocking { repo.prefs.edit().putLong("lastSync", 1).apply(); repo.backgroundSync() }
        assertEquals(before, repo.log.text())
        ring.data += ring.record(3600) // The ring takes its own reading later.
        val sentBefore = repo.log.text().lines().count { " > " in it }
        playRing("be940000", ring::reply, repo.log, skip = sentBefore) { ClockTester(repo, measureMillis = 200) { ring.noon }.resume(address, false) }
        assertTrue("It works" in repo.prefs.getString("clockResult", "")!!)
        assertEquals(0L, ring.shift)
        // The misdated reading is still on the ring, but a normal sync leaves it out.
        playRing("be940000", ring::reply, repo.log, skip = repo.log.text().lines().count { " > " in it }) { repo.sync(address) }
        assertEquals(1, repo.store.heart(0, Long.MAX_VALUE).size)
    }

    @Test fun clockOutcomes() {
        val sent = 1_000_000L; val now = sent + 60
        fun o(vararg t: Long, at: Long = now) = ClockTester.evaluate(t.toList(), sent, at)
        assertEquals(ClockTester.Outcome.WAITING, o())
        assertEquals(ClockTester.Outcome.WORKED, o(now + 3590))
        assertEquals(ClockTester.Outcome.NO_EFFECT, o(now - 10))
        assertEquals(ClockTester.Outcome.WRONG_TIME, o(now - 11 * 3600))
        assertEquals(ClockTester.Outcome.WRONG_TIME, o(now + 11 * 3600))
        assertEquals(ClockTester.Outcome.UNCLEAR, o(sent + 3700, at = sent + 4000))
    }
}
