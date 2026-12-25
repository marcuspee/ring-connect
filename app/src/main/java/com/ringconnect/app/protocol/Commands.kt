package com.ringconnect.app.protocol

import java.time.LocalDateTime
import java.time.ZoneOffset

/**
 * Every command this app can send. Command codes come from the manufacturer's published
 * constants (gitee.com/yucheng_3/android-sdk). Delete, reset and firmware commands are
 * deliberately not defined here. The only setting is the clock, for the clock test.
 */
object Commands {
    const val GROUP_SETTING = 0x01
    const val GROUP_GET = 0x02
    const val GROUP_APP = 0x03
    const val GROUP_HEALTH = 0x05
    const val GROUP_REALTIME = 0x06

    const val HISTORY_BLOCK_END = 0x80
    const val REALTIME_HEART = 0x01
    const val REALTIME_SPO2 = 0x02

    const val MEASURE_HEART = 0
    const val MEASURE_SPO2 = 2

    fun deviceInfo() = Frame(GROUP_GET, 0x00, byteArrayOf(0x47, 0x43))
    fun history(kind: HistoryKind) = Frame(GROUP_HEALTH, kind.command, ByteArray(0))
    fun historyReceived() = Frame(GROUP_HEALTH, HISTORY_BLOCK_END, byteArrayOf(0))
    /** Used only by the clock test. Which format the ring accepts, if either, is unconfirmed. */
    fun setClock(format: ClockFormat, time: LocalDateTime) = Frame(GROUP_SETTING, 0x00, when (format) {
        ClockFormat.SECONDS -> {
            val s = time.toEpochSecond(ZoneOffset.UTC) - RingClock.EPOCH_2000
            ByteArray(4) { (s shr (8 * it)).toByte() }
        }
        ClockFormat.FIELDS -> byteArrayOf(
            time.year.toByte(), (time.year shr 8).toByte(), time.monthValue.toByte(), time.dayOfMonth.toByte(),
            time.hour.toByte(), time.minute.toByte(), time.second.toByte(), (time.dayOfWeek.value - 1).toByte(),
        )
    })

    fun measure(on: Boolean, type: Int) = Frame(GROUP_APP, 0x2F, byteArrayOf(if (on) 1 else 0, type.toByte()))
}

/** SECONDS: seconds since 2000 in local time. FIELDS: year, month, day, hour, minute, second, weekday (Monday is 0). */
enum class ClockFormat(val option: String) { SECONDS("A"), FIELDS("B") }

enum class HistoryKind(val command: Int) { STEPS(0x02), SLEEP(0x04), HEART(0x06), VITALS(0x09) }

data class DeviceInfo(val firmware: String, val batteryPercent: Int?) {
    companion object {
        fun parse(p: ByteArray): DeviceInfo? =
            if (p.size < 6) null
            else DeviceInfo("%d.%02d".format(p.u8(3), p.u8(2)), p.u8(5).takeIf { it in 0..100 })
    }
}

/** Collects one history download. Feed it every frame received after the request was sent. */
class HistoryDownload(private val kind: HistoryKind) {
    sealed interface State {
        data object Waiting : State
        class Done(val data: ByteArray) : State
        data object Empty : State
        data object Unsupported : State
        class Incomplete(val expected: Int, val received: Int) : State
    }

    private var data = ByteArray(0)
    private var started = false

    /** True once the ring has sent its end-of-data message, which has to be answered. */
    var needsReply = false
        private set

    fun accept(frame: Frame): State {
        if (frame.group != Commands.GROUP_HEALTH) return State.Waiting
        val p = frame.payload
        when (frame.command) {
            kind.command -> {
                if (started) return State.Waiting
                started = true
                if (p.size == 1 && p.u8(0) >= 0xFB) return State.Unsupported
                if (p.size < 2 || p.u16(0) == 0) return State.Empty
            }
            Commands.HISTORY_BLOCK_END -> {
                if (!started) return State.Waiting
                needsReply = true
                // Packet count, byte count, checksum. The byte count tells us if anything was lost.
                val expected = if (p.size >= 4) p.u16(2) else data.size
                return if (expected == (data.size and 0xFFFF)) State.Done(data)
                else State.Incomplete(expected, data.size)
            }
            else -> if (started) data += p
        }
        return State.Waiting
    }
}
