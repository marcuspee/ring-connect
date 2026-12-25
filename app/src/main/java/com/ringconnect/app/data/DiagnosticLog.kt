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
        return if (from == "be940001" && whole && SAFE.any(hex::startsWith)) line
        else "$time < $from (${hex.length / 2} bytes hidden)"
    }

    private companion object {
        const val FAILED = "health connect failed: "
        /** Clock, device info and measure replies, then the size of each kind of history. */
        val SAFE = listOf("0100", "0200", "032f", "0502", "0504", "0506", "0509", "0580")
    }
}
