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
    val restingBpm: Int? = restingBpm(heart)
    val spo2Average: Int? = vitals.mapNotNull { it.spo2 }.average().takeIf { !it.isNaN() }?.let { Math.round(it).toInt() }
    val hrvAverage: Int? = vitals.mapNotNull { it.hrvMs }.average().takeIf { !it.isNaN() }?.let { Math.round(it).toInt() }
    val breathsAverage: Int? = vitals.mapNotNull { it.breathsPerMinute }.average().takeIf { !it.isNaN() }?.let { Math.round(it).toInt() }

    /** Average systolic and diastolic. */
    val pressureAverage: Pair<Int, Int>? = vitals.filter { it.systolic != null && it.diastolic != null }.takeIf { it.isNotEmpty() }
        ?.let { v -> Math.round(v.map { it.systolic!! }.average()).toInt() to Math.round(v.map { it.diastolic!! }.average()).toInt() }
    val asleepMinutes: Int? = sleep.flatMap { it.stages }.filter { it.stage != Stage.AWAKE }
        .takeIf { it.isNotEmpty() }?.sumOf { it.end - it.start }?.let { (it / 60).toInt() }

    val isEmpty get() = steps == null && heart.isEmpty() && vitals.isEmpty() && sleep.isEmpty()
}

/** Average of the lowest tenth of a day's readings, once there are enough of them. */
fun restingBpm(heart: List<HeartRecord>): Int? =
    heart.map { it.bpm }.sorted().takeIf { it.size >= 10 }?.let { it.take(it.size / 10).average().toInt() }

fun Store.day(date: LocalDate, zone: ZoneId = ZoneId.systemDefault()): DaySummary {
    val from = date.atStartOfDay(zone).toEpochSecond()
    val to = date.plusDays(1).atStartOfDay(zone).toEpochSecond()
    val steps = steps(from, to)
    return DaySummary(
        date, steps.takeIf { it.isNotEmpty() }?.sumOf { it.steps }, steps.sumOf { it.meters }, steps.sumOf { it.kcal },
        heart(from, to), vitals(from, to), sleep(from, to),
    )
}

/**
 * What the ring's newest reading says about its clock. The ring has no known command to read the
 * time, and takes a reading about every 30 minutes, so a clock that's slightly slow goes unnoticed.
 */
fun clockCheck(newest: Long, synced: Long, time: (Long) -> String): String {
    val age = (synced - newest) / 60
    fun span(minutes: Long) = if (minutes < 60) "$minutes min" else if (minutes < 2880) "${minutes / 60} h ${minutes % 60} min" else "${minutes / 1440} days"
    return when {
        age <= -2 -> "The ring's clock is at least ${span(-age)} ahead of this phone. Set it below."
        age <= 45 -> "The ring's clock looks right, to within about 30 minutes. Its newest reading was at ${time(newest)}."
        else -> "The ring's newest reading was ${span(age)} old at the last sync. That's normal if you weren't wearing it. " +
            "If you were, its clock may be slow: set it below."
    }
}

/** Everything as one long table: type, start, end, value. Times are ISO 8601 in UTC. */
fun Store.toCsv(): String = buildString {
    fun iso(t: Long) = java.time.Instant.ofEpochSecond(t)
    val all = Long.MAX_VALUE
    appendLine("type,start,end,value")
    steps(0, all).forEach {
        appendLine("steps,${iso(it.start)},${iso(it.end)},${it.steps}")
        appendLine("distance_meters,${iso(it.start)},${iso(it.end)},${it.meters}")
        appendLine("active_calories_kcal,${iso(it.start)},${iso(it.end)},${it.kcal}")
    }
    heart(0, all).forEach { appendLine("heart_rate,${iso(it.time)},,${it.bpm}") }
    vitals(0, all).forEach { v ->
        v.spo2?.let { appendLine("spo2,${iso(v.time)},,$it") }
        v.hrvMs?.let { appendLine("hrv,${iso(v.time)},,$it") }
        v.breathsPerMinute?.let { appendLine("respiratory_rate,${iso(v.time)},,$it") }
        v.systolic?.let { appendLine("blood_pressure_systolic_estimate,${iso(v.time)},,$it") }
        v.diastolic?.let { appendLine("blood_pressure_diastolic_estimate,${iso(v.time)},,$it") }
    }
    sleep(0, all).flatMap { it.stages }.forEach { appendLine("sleep_${it.stage.name.lowercase()},${iso(it.start)},${iso(it.end)},") }
}
