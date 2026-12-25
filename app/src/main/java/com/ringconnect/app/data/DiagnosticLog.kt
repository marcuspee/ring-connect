package com.ringconnect.app.data

import java.time.LocalTime
import java.time.temporal.ChronoUnit

/** Bluetooth traffic from recent connections, kept in memory only. Contains health readings. */
class DiagnosticLog {
    private val lines = ArrayDeque<String>()

    @Synchronized fun add(line: String) {
        if (lines.size >= 5_000) lines.removeFirst()
        lines += "${LocalTime.now().truncatedTo(ChronoUnit.MILLIS)} $line"
    }

    @Synchronized fun clear() = lines.clear()

    @Synchronized fun text(): String = lines.joinToString("\n")

    /** Safe to post in public: hides everything the ring sent except its replies about itself and how much data follows. */
    @Synchronized fun textWithoutReadings(): String = lines.joinToString("\n", transform = ::hideReadings)

    private fun hideReadings(line: String): String {
        val time = line.substringBefore(' ')
        val text = line.substringAfter(' ')
        if (text.startsWith(FAILED)) return "$time $FAILED${text.removePrefix(FAILED).substringBefore(':')}"
        if (!text.startsWith("< ")) return line
        val (_, from, hex) = text.split(' ', limit = 3)
        val whole = hex.length >= 12 && hex.length / 2 == (hex.substring(6, 8) + hex.substring(4, 6)).toInt(16)
        return when {
            from != "be940001" || !whole || hex.length > MAX_SAFE -> "$time < $from (${hex.length / 2} bytes hidden)"
            // Firmware and battery only. What the other bytes mean isn't known, so they could identify a ring.
            hex.startsWith("0200") -> "$time < $from " + hex.mapIndexed { i, c -> if (i < 8 || i in 12..15 || i in 18..19) c else '.' }.joinToString("")
            SAFE.any(hex::startsWith) -> line
            else -> "$time < $from (${hex.length / 2} bytes hidden)"
        }
    }

    private companion object {
        const val FAILED = "health connect failed: "
        /** The longest reply shown, in hex digits. */
        const val MAX_SAFE = 40
        /** Clock and measure replies, then the size of each kind of history. */
        val SAFE = listOf("0100", "032f", "0502", "0504", "0506", "0509", "0580")
    }
}
