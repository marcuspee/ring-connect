package com.ringconnect.app.protocol

import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset

/** All times are epoch seconds. */
data class StepRecord(val start: Long, val end: Long, val steps: Int, val meters: Int, val kcal: Int)
data class HeartRecord(val time: Long, val bpm: Int)

/** Spot readings from the ring's combined record. Null means not measured. */
data class VitalsRecord(
    val time: Long, val spo2: Int?, val hrvMs: Int?, val breathsPerMinute: Int?,
    /** The ring's own estimate, in mmHg. Either both are set or neither is. */
    val systolic: Int? = null, val diastolic: Int? = null,
)

enum class Stage { DEEP, LIGHT, REM, AWAKE }
data class SleepStage(val start: Long, val end: Long, val stage: Stage)
data class SleepRecord(val start: Long, val end: Long, val stages: List<SleepStage>)

class ParseResult<T>(val records: List<T>, val rejected: Int)

/** The ring counts seconds from 2000-01-01 on its own wall clock, without a time zone. */
class RingClock(private val zone: ZoneId, private val now: Instant = Instant.now()) {
    fun toEpoch(ringSeconds: Long): Long =
        LocalDateTime.ofEpochSecond(ringSeconds + EPOCH_2000, 0, ZoneOffset.UTC).atZone(zone).toEpochSecond()

    /** Rejects unset clocks and future times. History on these rings covers days, not years. */
    fun isPlausible(epoch: Long): Boolean =
        epoch in (now.epochSecond - 60 * DAY)..(now.epochSecond + 2 * 3600)

    companion object {
        const val EPOCH_2000 = 946_684_800L
        const val DAY = 86_400L
    }
}

object Records {
    const val STEP_SIZE = 14
    const val HEART_SIZE = 6
    const val VITALS_SIZE = 20
    private const val SLEEP_HEADER = 20
    private const val SLEEP_STAGE = 8

    fun steps(data: ByteArray, clock: RingClock) = fixed(data, STEP_SIZE) { o ->
        val start = clock.toEpoch(data.u32(o))
        val end = clock.toEpoch(data.u32(o + 4))
        val steps = data.u16(o + 8)
        if (!clock.isPlausible(start) || end <= start || end - start > RingClock.DAY) null
        else StepRecord(start, end, steps, data.u16(o + 10), data.u16(o + 12))
    }

    fun heart(data: ByteArray, clock: RingClock) = fixed(data, HEART_SIZE) { o ->
        val time = clock.toEpoch(data.u32(o))
        val bpm = data.u8(o + 5)
        if (!clock.isPlausible(time) || bpm !in 25..240) null else HeartRecord(time, bpm)
    }

    /**
     * When the ring says it stored its newest heart reading. Unlike [heart] this keeps times in the
     * future, because they show that the ring's clock is ahead.
     */
    fun lastHeartTime(data: ByteArray, clock: RingClock): Long? =
        if (data.size < HEART_SIZE) null else clock.toEpoch(data.u32((data.size / HEART_SIZE - 1) * HEART_SIZE))

    /**
     * Steps and heart rate in this record are ignored: the manufacturer's documentation says to
     * take them from their own record types. It says the same of blood pressure, but reading that
     * record type isn't on this project's list of allowed commands.
     */
    fun vitals(data: ByteArray, clock: RingClock) = fixed(data, VITALS_SIZE) { o ->
        val time = clock.toEpoch(data.u32(o))
        val spo2 = data.u8(o + 9).takeIf { it in 60..100 }
        val breaths = data.u8(o + 10).takeIf { it in 4..60 }
        val hrv = data.u8(o + 11).takeIf { it in 1..250 }
        val systolic = data.u8(o + 7)
        val diastolic = data.u8(o + 8)
        val pressure = systolic in 60..250 && diastolic in 30..150 && systolic > diastolic
        if (!clock.isPlausible(time) || (spo2 == null && breaths == null && hrv == null && !pressure)) null
        else VitalsRecord(time, spo2, hrv, breaths, systolic.takeIf { pressure }, diastolic.takeIf { pressure })
    }

    /** Sleep records vary in length: a 20-byte header, then 8 bytes for each stage. */
    fun sleep(data: ByteArray, clock: RingClock): ParseResult<SleepRecord> {
        val out = mutableListOf<SleepRecord>()
        var rejected = 0
        var o = 0
        while (o + SLEEP_HEADER <= data.size) {
            val length = data.u16(o + 2)
            if (data.u8(o) != 0xAF || data.u8(o + 1) != 0xFA || length < SLEEP_HEADER || o + length > data.size) break
            val start = clock.toEpoch(data.u32(o + 4))
            val end = clock.toEpoch(data.u32(o + 8))
            val stages = mutableListOf<SleepStage>()
            for (s in (o + SLEEP_HEADER)..(o + length - SLEEP_STAGE) step SLEEP_STAGE) {
                val stage = stageOf(data.u8(s)) ?: continue
                val from = clock.toEpoch(data.u32(s + 1)).coerceAtLeast(stages.lastOrNull()?.end ?: start)
                val to = (clock.toEpoch(data.u32(s + 1)) + data.u24(s + 5)).coerceAtMost(end)
                if (to > from) stages += SleepStage(from, to, stage)
            }
            if (clock.isPlausible(start) && end > start && end - start <= RingClock.DAY && stages.isNotEmpty()) {
                out += SleepRecord(start, end, stages)
            } else {
                rejected++
            }
            o += length
        }
        if (o < data.size) rejected++
        return ParseResult(out, rejected)
    }

    private fun stageOf(code: Int) = when (code) {
        0xF1 -> Stage.DEEP
        0xF2 -> Stage.LIGHT
        0xF3 -> Stage.REM
        0xF4 -> Stage.AWAKE
        else -> null
    }

    private fun <T : Any> fixed(data: ByteArray, size: Int, parse: (Int) -> T?): ParseResult<T> {
        val slots = data.size / size
        val good = (0 until slots).mapNotNull { parse(it * size) }
        return ParseResult(good, slots - good.size + if (data.size % size != 0) 1 else 0)
    }
}
