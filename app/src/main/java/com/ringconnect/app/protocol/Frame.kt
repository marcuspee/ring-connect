package com.ringconnect.app.protocol

/**
 * One YCBT message: group, command, little-endian total length, payload, little-endian CRC.
 * The length counts the whole message, including header and CRC.
 */
class Frame(val group: Int, val command: Int, val payload: ByteArray) {

    fun encode(): ByteArray {
        val length = payload.size + OVERHEAD
        val out = ByteArray(length)
        out[0] = group.toByte()
        out[1] = command.toByte()
        out[2] = length.toByte()
        out[3] = (length shr 8).toByte()
        payload.copyInto(out, 4)
        val crc = crc16(out, length - 2)
        out[length - 2] = crc.toByte()
        out[length - 1] = (crc shr 8).toByte()
        return out
    }

    companion object {
        const val OVERHEAD = 6
        const val MAX_LENGTH = 4096
    }
}

/** CRC-16/CCITT-FALSE: polynomial 0x1021, initial value 0xFFFF. */
fun crc16(data: ByteArray, length: Int = data.size): Int {
    var crc = 0xFFFF
    for (i in 0 until length) {
        crc = crc xor ((data[i].toInt() and 0xFF) shl 8)
        repeat(8) {
            crc = if (crc and 0x8000 != 0) (crc shl 1) xor 0x1021 else crc shl 1
        }
        crc = crc and 0xFFFF
    }
    return crc
}

/** Joins Bluetooth notifications back into frames. Use one per characteristic. */
class FrameAssembler(private val onRejected: (String) -> Unit = {}) {
    private var buffer = ByteArray(0)

    fun reset() {
        buffer = ByteArray(0)
    }

    fun append(chunk: ByteArray): List<Frame> {
        buffer += chunk
        val frames = mutableListOf<Frame>()
        while (buffer.size >= 4) {
            val length = buffer.u16(2)
            if (length !in Frame.OVERHEAD..Frame.MAX_LENGTH) {
                // No way to find the next message start, so wait for the next notification.
                onRejected("bad length $length")
                reset()
                break
            }
            if (buffer.size < length) break
            if (crc16(buffer, length - 2) == buffer.u16(length - 2)) {
                frames += Frame(buffer.u8(0), buffer.u8(1), buffer.copyOfRange(4, length - 2))
                buffer = buffer.copyOfRange(length, buffer.size)
            } else {
                onRejected("bad checksum")
                reset()
            }
        }
        return frames
    }
}

fun ByteArray.u8(i: Int): Int = this[i].toInt() and 0xFF
fun ByteArray.u16(i: Int): Int = u8(i) or (u8(i + 1) shl 8)
fun ByteArray.u24(i: Int): Int = u16(i) or (u8(i + 2) shl 16)
fun ByteArray.u32(i: Int): Long = u16(i).toLong() or (u16(i + 2).toLong() shl 16)
fun ByteArray.hex(): String = joinToString("") { "%02x".format(it) }
