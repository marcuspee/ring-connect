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
}
