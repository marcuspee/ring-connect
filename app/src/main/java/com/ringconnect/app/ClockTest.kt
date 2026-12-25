package com.ringconnect.app

import com.ringconnect.app.ble.*
import com.ringconnect.app.protocol.*
import kotlinx.coroutines.delay
import java.time.*

/**
 * Finds out which set-clock format the ring understands. Setting the right time would prove nothing,
 * so this moves the ring's clock an hour ahead, looks at the time on a new reading, then sets it back.
 */
class ClockTester(
    private val repository: RingRepository,
    private val zone: ZoneId = ZoneId.systemDefault(),
    private val measureMillis: Long = 45_000,
    private val now: () -> LocalDateTime = { LocalDateTime.now() },
) {
    enum class Outcome { WAITING, WORKED, NO_EFFECT, WRONG_TIME, UNCLEAR }

    private class Entry(val kind: HistoryKind, val key: String, val time: Long)

    private val prefs = repository.prefs
    private fun epoch() = now().atZone(zone).toEpochSecond()

    suspend fun start(address: String, format: ClockFormat, progress: (String) -> Unit = {}): String {
        if (repository.clockTest != null) throw RingException("A clock test is already running.")
        // An hour ahead must not cross midnight, because the ring may start a new day's step count.
        if (now().hour >= 22) throw RingException("Run the clock test before 10 pm, so the ring doesn't start a new day.")
        repository.sync(address, progress) // Save what's on the ring before touching its clock.
        return repository.withRing(address) { client ->
            client.openSession()
            progress("Testing the ring's clock")
            val before = read(client)
            // Saved first, so an interrupted test can always be finished later.
            prefs.edit().putString("clockTest", format.name).putLong("clockSent", epoch())
                .putStringSet("clockBefore", before.map { it.key }.toSet()).remove("clockResult").commit()
            val reply = client.setClock(format, now().plusSeconds(SHIFT))
            if (reply != null && reply != 0) {
                return@withRing finish(format, "The ring refused it (code %02X). Its clock wasn't changed.".format(reply))
            }
            progress("Taking a heart rate reading. Keep your hand still")
            client.measure(Commands.MEASURE_HEART, measureMillis) { }
            delay(measureMillis.coerceAtMost(2_000))
            check(client, format, end = false)
        }
    }

    /** Looks for a new reading again. With [end], sets the clock back whatever it finds. */
    suspend fun resume(address: String, end: Boolean): String {
        val format = repository.clockTest ?: throw RingException("No clock test is running.")
        return repository.withRing(address) { client ->
            client.openSession()
            check(client, format, end)
        }
    }

    private suspend fun check(client: RingClient, format: ClockFormat, end: Boolean): String {
        val sent = prefs.getLong("clockSent", 0)
        val before = prefs.getStringSet("clockBefore", emptySet())!!
        val fresh = read(client).filter { it.key !in before }
        val at = epoch()
        // A block of steps starts before it's stored, so only readings show what the clock says.
        val readings = fresh.filter { it.kind != HistoryKind.STEPS }
        val outcome = evaluate(readings.map { it.time }, sent, at)
        repository.log.add("clock test $format: $outcome")
        if (outcome == Outcome.WAITING && !end) return "No new reading yet. The clock test is still running."

        if (outcome != Outcome.NO_EFFECT) {
            val misdated = fresh.filter { it.kind != HistoryKind.STEPS || it.time !in (sent - SHIFT)..(at + 60) }
            prefs.edit().putStringSet("ignored", prefs.getStringSet("ignored", emptySet())!! + misdated.map { it.key }).commit()
        }
        return when (outcome) {
            Outcome.WORKED -> {
                val restored = client.setClock(format, now())
                finish(format, "It works. The new reading was an hour ahead, as intended. " +
                    if (restored == null || restored == 0) "The clock has been set back to this phone's time. Sync after the next reading to check it."
                    else "But the ring refused to set the clock back. $FIX")
            }
            Outcome.NO_EFFECT -> finish(format, "It had no effect. A new reading still had the original time.")
            Outcome.WRONG_TIME -> finish(format, "It changed the clock, but to the wrong time. The new reading was about " +
                "${describe(readings.last().time - at)} this phone. $FIX")
            Outcome.WAITING, Outcome.UNCLEAR -> {
                client.setClock(format, now())
                finish(format, "The result wasn't clear. The app asked the ring to go back to this phone's time. $FIX")
            }
        }
    }

    private fun finish(format: ClockFormat, result: String): String {
        // The clock may be wrong now, so don't let the hourly sync save readings with the wrong times.
        if (FIX in result) repository.autoSync = false
        prefs.edit().remove("clockTest").remove("clockSent").remove("clockBefore")
            .putString("clockResult", "Option ${format.option}: $result").commit()
        repository.log.add("clock test result: $result")
        return "Clock test finished. See the result on the Ring tab."
    }

    private suspend fun read(client: RingClient): List<Entry> {
        val clock = RingClock(zone)
        return listOf(HistoryKind.STEPS, HistoryKind.HEART, HistoryKind.VITALS).flatMap { kind ->
            when (val r = client.history(kind)) {
                is HistoryDownload.State.Done -> kind.split(r.data).map { Entry(kind, kind.key(it), clock.toEpoch(it.u32(0))) }
                is HistoryDownload.State.Incomplete -> throw RingException("The ring's data arrived incomplete. Try again.")
                else -> emptyList()
            }
        }
    }

    companion object {
        const val SHIFT = 3_600L
        private const val FIX = "Open the Health Ring app now to correct the clock. Background sync is off until you turn it back on."

        fun evaluate(readings: List<Long>, sent: Long, now: Long): Outcome = when {
            readings.isEmpty() -> Outcome.WAITING
            readings.any { it in (now + 61)..(now + SHIFT + 120) } -> Outcome.WORKED
            // After nearly an hour, a reading made an hour ahead looks the same as an unchanged one.
            readings.all { it in (sent - 60)..(now + 60) } -> if (now - sent < SHIFT - 300) Outcome.NO_EFFECT else Outcome.UNCLEAR
            else -> Outcome.WRONG_TIME
        }

        private fun describe(seconds: Long): String {
            val m = Math.abs(seconds) / 60
            val span = if (m < 2880) "${m / 60} h ${m % 60} min" else "${m / 1440} days"
            return if (seconds < 0) "$span behind" else "$span ahead of"
        }
    }
}

/** Splits a download into records. Sleep records vary in length and aren't used here. */
fun HistoryKind.split(data: ByteArray): List<ByteArray> {
    val size = when (this) {
        HistoryKind.STEPS -> Records.STEP_SIZE
        HistoryKind.HEART -> Records.HEART_SIZE
        HistoryKind.VITALS -> Records.VITALS_SIZE
        HistoryKind.SLEEP -> error("variable length")
    }
    return (0 until data.size / size).map { data.copyOfRange(it * size, (it + 1) * size) }
}

fun HistoryKind.key(record: ByteArray) = "$name:${record.hex()}"
