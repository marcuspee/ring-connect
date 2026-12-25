package com.ringconnect.app.data

import com.ringconnect.app.protocol.*
import java.time.LocalDate
import java.time.ZoneId

data class DaySummary(
    val date: LocalDate,
    val steps: Int?,
    val meters: Int,
    val kcal: Int,
    val heart: List<HeartRecord>,
    val vitals: List<VitalsRecord>,
    val sleep: List<SleepRecord>,
) {
    /** Average of the lowest tenth of the day's readings, once there are enough of them. */
    val restingBpm: Int? = heart.map { it.bpm }.sorted().takeIf { it.size >= 10 }?.let { it.take(it.size / 10).average().toInt() }
    val spo2Average: Int? = vitals.mapNotNull { it.spo2 }.average().takeIf { !it.isNaN() }?.let { Math.round(it).toInt() }
    val hrvAverage: Int? = vitals.mapNotNull { it.hrvMs }.average().takeIf { !it.isNaN() }?.let { Math.round(it).toInt() }
    val asleepMinutes: Int? = sleep.flatMap { it.stages }.filter { it.stage != Stage.AWAKE }
        .takeIf { it.isNotEmpty() }?.sumOf { it.end - it.start }?.let { (it / 60).toInt() }

    val isEmpty get() = steps == null && heart.isEmpty() && vitals.isEmpty() && sleep.isEmpty()
}

fun Store.day(date: LocalDate, zone: ZoneId = ZoneId.systemDefault()): DaySummary {
    val from = date.atStartOfDay(zone).toEpochSecond()
    val to = date.plusDays(1).atStartOfDay(zone).toEpochSecond()
    val steps = steps(from, to)
    return DaySummary(
        date, steps.takeIf { it.isNotEmpty() }?.sumOf { it.steps }, steps.sumOf { it.meters }, steps.sumOf { it.kcal },
        heart(from, to), vitals(from, to), sleep(from, to),
    )
}

/** Everything as one long table: type, start, end, value. Times are ISO 8601 in UTC. */
fun Store.toCsv(): String = buildString {
    fun iso(t: Long) = java.time.Instant.ofEpochSecond(t)
    val all = Long.MAX_VALUE
    appendLine("type,start,end,value")
    steps(0, all).forEach { appendLine("steps,${iso(it.start)},${iso(it.end)},${it.steps}") }
    heart(0, all).forEach { appendLine("heart_rate,${iso(it.time)},,${it.bpm}") }
    vitals(0, all).forEach { v ->
        v.spo2?.let { appendLine("spo2,${iso(v.time)},,$it") }
        v.hrvMs?.let { appendLine("hrv,${iso(v.time)},,$it") }
        v.breathsPerMinute?.let { appendLine("respiratory_rate,${iso(v.time)},,$it") }
    }
    sleep(0, all).flatMap { it.stages }.forEach { appendLine("sleep_${it.stage.name.lowercase()},${iso(it.start)},${iso(it.end)},") }
}
