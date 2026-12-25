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

    private fun <T> playRing(serviceId: String, reply: (Frame) -> List<Frame>, log: DiagnosticLog, block: suspend () -> T): T {
        val service = service(serviceId)
        val result = CoroutineScope(Dispatchers.Default).async { block() }
        var gatt: BluetoothGatt? = null
        val handled = mutableSetOf<Int>()
        val deadline = System.currentTimeMillis() + 20_000
        while (!result.isCompleted) {
            check(System.currentTimeMillis() < deadline) { "stuck:\n${log.text()}" }
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(20))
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

    private fun repoWithRing() = (context as RingApp).repository.also {
        it.prefs.edit().putString("address", address).putLong("lastSync", 1).apply()
    }

    @Test fun setsClockToPhoneTimeAndNothingElse() {
        val repo = repoWithRing()
        val before = java.time.LocalDateTime.now().withNano(0)
        var sent = ByteArray(0)
        val message = playRing("be940000", { f -> sent = f.payload; listOf(Frame(1, 0, byteArrayOf(0))) }, repo.log) { repo.setClock(address) }
        assertEquals("The ring's clock is set to this phone's time.", message)
        val set = java.time.LocalDateTime.of(sent.u16(0), sent.u8(2), sent.u8(3), sent.u8(4), sent.u8(5), sent.u8(6))
        assertFalse(set.isBefore(before) || set.isAfter(java.time.LocalDateTime.now()))
        assertTrue(repo.prefs.getLong("clockSet", 0) > 0)
        assertEquals(1, writes.size)
        assertTrue(writes.single().startsWith("0100"))
    }

    @Test fun refusedClockIsReported() {
        val repo = repoWithRing()
        val message = playRing("be940000", { listOf(Frame(1, 0, byteArrayOf(-4))) }, repo.log) { repo.setClock(address) }
        assertEquals("The ring refused the new time (code FC).", message)
        assertEquals(0L, repo.prefs.getLong("clockSet", 0))
    }

    @Test fun oldClockTestReadingsStayOut() {
        val repo = repoWithRing()
        val at = java.time.LocalDateTime.now().minusHours(1).toEpochSecond(java.time.ZoneOffset.UTC) - RingClock.EPOCH_2000
        val good = u32(at) + byteArrayOf(0, 70)
        val misdated = u32(at + 600) + byteArrayOf(0, 75)
        repo.prefs.edit().putStringSet("ignored", setOf(HistoryKind.HEART.key(misdated))).apply()
        playRing("be940000", { f ->
            when (f.group to f.command) {
                5 to 6 -> listOf(Frame(5, 6, byteArrayOf(2, 0)), Frame(5, 0x15, good + misdated), Frame(5, 0x80, byteArrayOf(1, 0, 12, 0)))
                5 to 0x80 -> emptyList()
                else -> listOf(Frame(f.group, f.command, byteArrayOf(0, 0)))
            }
        }, repo.log) { repo.sync(address) }
        assertEquals(listOf(70), repo.store.heart(0, Long.MAX_VALUE).map { it.bpm })
    }

    @Test fun unsupportedDeviceIsNotNamedInTheLog() {
        val app = context as RingApp
        val model = MainViewModel(app)
        playRing("ab340000", { emptyList() }, app.repository.log) {
            withContext(Dispatchers.Main) { model.pair(FoundRing(address, "Sam's watch", -50)) }
            while (model.state.value.message == null) delay(20)
        }
        assertTrue(model.state.value.message!!.startsWith("Sam's watch doesn't use"))
        assertTrue("YCBT" in app.repository.log.text())
        assertFalse("Sam" in app.repository.log.text())
    }

    @Test fun syncByHandHasATimeLimit() {
        val repo = repoWithRing()
        repo.syncLimit = 1_500
        val error = playRing("be940000", { emptyList() }, repo.log) { runCatching { repo.sync(address) }.exceptionOrNull() }
        assertEquals("The ring took too long to answer. Try again.", error!!.message)
        assertEquals(1L, repo.lastSync)
    }

    @Test fun ringThatSendsTooMuchIsStopped() {
        val error = withFakeRing("be940000", { f ->
            if (f.group == 5 && f.command == 6) listOf(Frame(5, 6, byteArrayOf(1, 0))) + List(270) { Frame(5, 0x15, ByteArray(4000)) } else emptyList()
        }) { c -> c.connect(address); c.openSession(); runCatching { c.history(HistoryKind.HEART) }.exceptionOrNull() }
        assertEquals("The ring sent more heart data than expected.", error!!.message)
    }
}
