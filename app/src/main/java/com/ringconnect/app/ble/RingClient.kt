package com.ringconnect.app.ble

import android.annotation.SuppressLint
import android.bluetooth.*
import android.bluetooth.le.*
import android.content.Context
import android.os.Build
import com.ringconnect.app.data.DiagnosticLog
import com.ringconnect.app.protocol.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.first
import java.time.LocalDateTime
import java.util.UUID

/** [logged] is what goes in the diagnostic log, for messages that name a device. */
class RingException(message: String, val logged: String = message) : Exception(message)

data class FoundRing(val address: String, val name: String, val rssi: Int)

private val RING_SERVICE = UUID.fromString("be940000-7333-be46-b7ae-689e71722bd5")
private val RING_COMMAND = UUID.fromString("be940001-7333-be46-b7ae-689e71722bd5")
private val NOTIFY_CONFIG = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

@SuppressLint("MissingPermission") // The UI asks for permission before any of this is reachable.
fun scanForDevices(context: Context, address: String? = null): Flow<FoundRing> = callbackFlow {
    val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
    val scanner = adapter?.takeIf { it.isEnabled }?.bluetoothLeScanner
        ?: throw RingException("Bluetooth is off. Turn it on and try again.")
    val callback = object : ScanCallback() {
        override fun onScanResult(type: Int, result: ScanResult) {
            val name = result.scanRecord?.deviceName ?: result.device.name ?: address ?: return
            trySend(FoundRing(result.device.address, name, result.rssi))
        }

        override fun onScanFailed(errorCode: Int) {
            close(RingException("Bluetooth scan failed (code $errorCode)."))
        }
    }
    val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
    val filters = address?.let { listOf(ScanFilter.Builder().setDeviceAddress(it).build()) }
    scanner.startScan(filters, settings, callback)
    awaitClose { runCatching { scanner.stopScan(callback) } }
}

/** One connection to a ring. Call [connect], use it, then always [close]. */
@SuppressLint("MissingPermission")
class RingClient(private val context: Context, private val log: DiagnosticLog) {
    private var gatt: BluetoothGatt? = null
    private var command: BluetoothGattCharacteristic? = null
    private val events = Channel<Event>(Channel.UNLIMITED)
    private val frames = Channel<Frame>(Channel.UNLIMITED)
    private val assemblers = mutableMapOf<UUID, FrameAssembler>()

    @Volatile private var connected = false

    private sealed interface Event {
        data class Connection(val up: Boolean, val status: Int) : Event
        data class Services(val status: Int) : Event
        data class Mtu(val status: Int) : Event
        data class Descriptor(val status: Int) : Event
        data class Written(val status: Int) : Event
    }

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            val wasConnected = connected
            connected = newState == BluetoothProfile.STATE_CONNECTED
            log.add("connection state=$newState status=$status")
            events.trySend(Event.Connection(connected, status))
            if (wasConnected && !connected) frames.close(RingException("The ring disconnected."))
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) { events.trySend(Event.Services(status)) }
        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) { events.trySend(Event.Mtu(status)) }
        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            events.trySend(Event.Descriptor(status))
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            events.trySend(Event.Written(status))
        }

        @Deprecated("Used by Android 12 and earlier")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            @Suppress("DEPRECATION")
            if (Build.VERSION.SDK_INT < 33) received(c.uuid, c.value ?: return)
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) =
            received(c.uuid, value)
    }

    private fun received(uuid: UUID, value: ByteArray) {
        log.add("< ${uuid.toString().take(8)} ${value.hex()}")
        val assembler = assemblers.getOrPut(uuid) { FrameAssembler { log.add("rejected: $it") } }
        assembler.append(value).forEach { frames.trySend(it) }
    }

    /** Connects and reads the service list. Nothing is written to the ring here. */
    suspend fun connect(address: String) {
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
        if (adapter?.isEnabled != true) throw RingException("Bluetooth is off. Turn it on and try again.")
        val device = adapter.getRemoteDevice(address)
        for (attempt in 1..2) {
            log.add("connecting, attempt $attempt")
            gatt = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
            val up = withTimeoutOrNull(15_000) { next<Event.Connection>().up } ?: false
            if (up) break
            gatt?.close()
            gatt = null
            if (attempt == 2) {
                throw RingException("Couldn't reach the ring. Keep it close, and close any other app connected to it.")
            }
            // Android can forget how to reach a ring it hasn't seen lately. Hearing from it again fixes that.
            withTimeoutOrNull(10_000) {
                runCatching { scanForDevices(context, address).first() }.onFailure { delay(1_000) }
            }
        }
        val g = gatt!!
        delay(300)
        g.discoverServices()
        if (step<Event.Services>("reading services").status != BluetoothGatt.GATT_SUCCESS) {
            throw RingException("The ring didn't list its services.")
        }
        g.services.forEach { s ->
            log.add("service ${s.uuid}")
            s.characteristics.forEach { log.add("  characteristic ${it.uuid} properties=0x%02x".format(it.properties)) }
        }
    }

    /** Checks the service list for the protocol this app speaks. Still read-only. */
    fun isSupported(): Boolean = gatt?.getService(RING_SERVICE)?.getCharacteristic(RING_COMMAND) != null

    /** Turns on notifications. This is the first step that writes to the ring. */
    suspend fun openSession() {
        val g = gatt ?: throw RingException("Not connected.")
        val service = g.getService(RING_SERVICE)
        command = service?.getCharacteristic(RING_COMMAND)
            ?: throw RingException("This ring doesn't use a protocol this app supports.")
        g.requestMtu(247)
        withTimeoutOrNull(4_000) { next<Event.Mtu>() }

        val notifying = BluetoothGattCharacteristic.PROPERTY_NOTIFY or BluetoothGattCharacteristic.PROPERTY_INDICATE
        for (c in service.characteristics.filter { it.properties and notifying != 0 }) {
            val config = c.getDescriptor(NOTIFY_CONFIG) ?: continue
            g.setCharacteristicNotification(c, true)
            val value = if (c.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0)
                BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE else BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
            writeDescriptor(g, config, value)
            if (step<Event.Descriptor>("subscribing").status != BluetoothGatt.GATT_SUCCESS) {
                throw RingException("The ring refused a connection step. It may need pairing in Android's Bluetooth settings.")
            }
        }
    }

    suspend fun deviceInfo(): DeviceInfo? {
        send(Commands.deviceInfo())
        return withTimeoutOrNull(5_000) {
            for (f in frames) if (f.group == Commands.GROUP_GET && f.command == 0) return@withTimeoutOrNull DeviceInfo.parse(f.payload)
            null
        }
    }

    /** Returns the ring's answer, where 0 means accepted, or null if it didn't answer. */
    suspend fun setClock(time: LocalDateTime): Int? {
        send(Commands.setClock(time))
        return withTimeoutOrNull(5_000) {
            for (f in frames) {
                if (f.group == Commands.GROUP_SETTING && f.command == 0) return@withTimeoutOrNull if (f.payload.isEmpty()) 0 else f.payload.u8(0)
            }
            null
        }
    }

    suspend fun history(kind: HistoryKind): HistoryDownload.State {
        while (frames.tryReceive().isSuccess) { } // Drop leftovers from the previous request.
        val download = HistoryDownload(kind)
        send(Commands.history(kind))
        while (true) {
            val frame = withTimeoutOrNull(10_000) { frames.receive() }
                ?: throw RingException("The ring stopped answering while reading ${kind.name.lowercase()}.")
            val state = download.accept(frame)
            if (state === HistoryDownload.State.TooLong) throw RingException("The ring sent more ${kind.name.lowercase()} data than expected.")
            if (state === HistoryDownload.State.Waiting) continue
            if (download.needsReply) send(Commands.historyReceived())
            return state
        }
    }

    /** Takes a live reading, calling [onValue] as values arrive. Always tells the ring to stop. */
    suspend fun measure(type: Int, millis: Long = 45_000, onValue: (Int) -> Unit) {
        val realtime = if (type == Commands.MEASURE_HEART) Commands.REALTIME_HEART else Commands.REALTIME_SPO2
        val valid = if (type == Commands.MEASURE_HEART) 25..240 else 60..100
        try {
            send(Commands.measure(true, type))
            withTimeoutOrNull(millis) {
                for (f in frames) {
                    if (f.group == Commands.GROUP_REALTIME && f.command == realtime && f.payload.isNotEmpty()) {
                        f.payload.u8(0).takeIf { it in valid }?.let(onValue)
                    }
                }
            }
        } finally {
            if (connected) withContext(NonCancellable) { runCatching { send(Commands.measure(false, type)) } }
        }
    }

    private suspend fun send(frame: Frame) {
        val g = gatt?.takeIf { connected } ?: throw RingException("The ring disconnected.")
        val c = command ?: throw RingException("Not ready.")
        val bytes = frame.encode()
        log.add("> ${bytes.hex()}")
        val type = if (c.properties and BluetoothGattCharacteristic.PROPERTY_WRITE != 0)
            BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT else BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        val started = writeCharacteristic(g, c, bytes, type)
        if (!started || step<Event.Written>("sending").status != BluetoothGatt.GATT_SUCCESS) {
            throw RingException("The ring didn't accept a request.")
        }
    }

    @Suppress("DEPRECATION") // The replacements only exist on Android 13 and later.
    private fun writeDescriptor(g: BluetoothGatt, d: BluetoothGattDescriptor, value: ByteArray) {
        if (Build.VERSION.SDK_INT >= 33) {
            g.writeDescriptor(d, value)
        } else {
            d.value = value
            g.writeDescriptor(d)
        }
    }

    @Suppress("DEPRECATION")
    private fun writeCharacteristic(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray, type: Int): Boolean {
        if (Build.VERSION.SDK_INT >= 33) return g.writeCharacteristic(c, value, type) == BluetoothStatusCodes.SUCCESS
        c.writeType = type
        c.value = value
        return g.writeCharacteristic(c)
    }

    private suspend inline fun <reified T : Event> step(what: String): T =
        withTimeoutOrNull(10_000) { next<T>() } ?: throw RingException("The ring stopped responding ($what).")

    private suspend inline fun <reified T : Event> next(): T {
        for (e in events) {
            if (e is T) return e
            if (e is Event.Connection && !e.up) throw RingException("The ring disconnected.")
        }
        throw RingException("Closed.")
    }

    fun close() {
        gatt?.disconnect()
        gatt?.close()
        gatt = null
        connected = false
    }
}
