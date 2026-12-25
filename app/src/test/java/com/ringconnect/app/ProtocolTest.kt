package com.ringconnect.app

import com.ringconnect.app.protocol.*
import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.*

/** Uses made-up records. The byte layouts still need confirming against a real ring. */
class ProtocolTest {
    private val ny = ZoneId.of("America/New_York")
    private val now = LocalDateTime.of(2026, 7, 2, 12, 0).atZone(ny).toInstant()
    private val clock = RingClock(ny, now)
    private fun buf(n: Int, f: ByteBuffer.() -> Unit) = ByteBuffer.allocate(n).order(ByteOrder.LITTLE_ENDIAN).apply(f).array()
    private fun ring(t: LocalDateTime) = (t.toEpochSecond(ZoneOffset.UTC) - RingClock.EPOCH_2000).toInt()
    private val eight = LocalDateTime.of(2026, 7, 2, 8, 0)
    private fun epoch(t: LocalDateTime) = t.atZone(ny).toEpochSecond()

    @Test fun crcMatchesPublishedCheckValue() = assertEquals(0x29B1, crc16("123456789".toByteArray()))

    @Test fun frameSurvivesAnySplit() {
        val a = Frame(5, 0x15, ByteArray(30) { it.toByte() }).encode()
        val all = a + Commands.deviceInfo().encode()
        for (size in 1..all.size) {
            val asm = FrameAssembler()
            val got = all.toList().chunked(size).flatMap { asm.append(it.toByteArray()) }
            assertEquals("split $size", listOf(0x15, 0x00), got.map { it.command })
            assertEquals(30, got[0].payload.size)
        }
    }

    @Test fun corruptFrameIsDroppedAndNextOneWorks() {
        val rejected = mutableListOf<String>()
        val asm = FrameAssembler { rejected += it }
        val bad = Frame(5, 6, byteArrayOf(1, 2, 3)).encode().also { it[5] = 99 }
        assertTrue(asm.append(bad).isEmpty())
        assertEquals(1, asm.append(Frame(5, 6, byteArrayOf(1)).encode()).size)
        assertEquals(listOf("bad checksum"), rejected)
        assertTrue(asm.append(byteArrayOf(1, 2, -1, -1)).isEmpty())
    }

    @Test fun ringWallClockIsReadInLocalTime() {
        val r = Records.heart(buf(6) { putInt(ring(eight)); put(0); put(72) }, clock)
        assertEquals(listOf(HeartRecord(epoch(eight), 72)), r.records)
    }

    @Test fun clockHandlesBothDaylightSavingOffsets() {
        val c = RingClock(ny)
        for (d in listOf(LocalDateTime.of(2026, 1, 15, 8, 0), LocalDateTime.of(2026, 3, 8, 12, 0), LocalDateTime.of(2026, 11, 1, 12, 0)))
            assertEquals(epoch(d), c.toEpoch(ring(d).toLong()))
    }

    @Test fun badHeartReadingsAreRejected() {
        val r = Records.heart(buf(19) {
            putInt(ring(eight)); put(0); put(0)
            putInt(ring(eight.plusYears(1))); put(0); put(70)
            putInt(0); put(0); put(70)
        }, clock)
        assertTrue(r.records.isEmpty())
        assertEquals(4, r.rejected)
    }

    @Test fun stepsAndVitals() {
        val s = Records.steps(buf(14) {
            putInt(ring(eight)); putInt(ring(eight.plusMinutes(30))); putShort(512); putShort(380); putShort(21)
        }, clock).records.single()
        assertEquals(StepRecord(epoch(eight), epoch(eight) + 1800, 512, 380, 21), s)
        val v = Records.vitals(buf(20) {
            putInt(ring(eight)); putShort(1234); put(70); put(120); put(80); put(98); put(16); put(45)
        }, clock).records.single()
        assertEquals(VitalsRecord(epoch(eight), 98, 45, 16, 120, 80), v)
    }

    @Test fun implausibleBloodPressureIsLeftOut() {
        for ((s, d) in listOf(0 to 0, 80 to 120, 120 to 0, 255 to 80)) {
            val v = Records.vitals(buf(20) {
                putInt(ring(eight)); putShort(0); put(70); put(s.toByte()); put(d.toByte()); put(98)
            }, clock).records.single()
            assertEquals(VitalsRecord(epoch(eight), 98, null, null), v)
        }
    }

    private fun night(start: LocalDateTime, vararg stages: Pair<Int, Int>) = buf(20 + 8 * stages.size) {
        put(0xAF.toByte()); put(0xFA.toByte()); putShort((20 + 8 * stages.size).toShort())
        putInt(ring(start)); putInt(ring(start) + stages.sumOf { it.second }); putLong(0)
        var t = ring(start)
        for ((code, secs) in stages) {
            put(code.toByte()); putInt(t); put(secs.toByte()); put((secs shr 8).toByte()); put((secs shr 16).toByte())
            t += secs
        }
    }

    @Test fun sleepStages() {
        val start = LocalDateTime.of(2026, 7, 1, 23, 30)
        val data = night(start, 0xF2 to 3600, 0xF1 to 5400, 0xF3 to 1200, 0xF4 to 300, 0x77 to 60, 0xF2 to 70000) +
            night(start.minusDays(1), 0xF1 to 600)
        val r = Records.sleep(data, clock)
        assertEquals(2, r.records.size)
        assertEquals(listOf(Stage.LIGHT, Stage.DEEP, Stage.REM, Stage.AWAKE, Stage.LIGHT), r.records[0].stages.map { it.stage })
        assertEquals(70000, r.records[0].stages.last().let { it.end - it.start })
        assertEquals(epoch(start), r.records[0].start)
    }

    @Test fun truncatedSleepIsReported() {
        val data = night(eight.minusHours(8), 0xF2 to 3600)
        val r = Records.sleep(data.copyOf(data.size - 3), clock)
        assertEquals(0, r.records.size); assertEquals(1, r.rejected)
    }

    @Test fun historyDownload() {
        val d = HistoryDownload(HistoryKind.HEART)
        val body = buf(12) { putInt(1); putInt(2); putInt(3) }
        assertSame(HistoryDownload.State.Waiting, d.accept(Frame(5, 0x15, body))) // stray, before start
        d.accept(Frame(5, 0x06, buf(10) { putShort(2); putInt(2); putInt(12) }))
        d.accept(Frame(5, 0x15, body.copyOf(6)))
        d.accept(Frame(6, 0x01, byteArrayOf(70))) // unrelated live reading
        d.accept(Frame(5, 0x15, body.copyOfRange(6, 12)))
        val done = d.accept(Frame(5, 0x80, buf(6) { putShort(2); putShort(12); putShort(0) }))
        assertArrayEquals(body, (done as HistoryDownload.State.Done).data)
        assertTrue(d.needsReply)
    }

    @Test fun historyEdgeCases() {
        val header = Frame(5, 0x06, buf(10) { putShort(2) })
        assertSame(HistoryDownload.State.Empty, HistoryDownload(HistoryKind.HEART).accept(Frame(5, 6, byteArrayOf(0))))
        assertSame(HistoryDownload.State.Unsupported, HistoryDownload(HistoryKind.HEART).accept(Frame(5, 6, byteArrayOf(-4))))
        val lost = HistoryDownload(HistoryKind.HEART); lost.accept(header); lost.accept(Frame(5, 0x15, ByteArray(6)))
        assertTrue(lost.accept(Frame(5, 0x80, buf(6) { putShort(2); putShort(12) })) is HistoryDownload.State.Incomplete)
    }

    @Test fun clockUsesDateAndTimeFields() {
        val t = LocalDateTime.of(2026, 12, 25, 18, 41, 51) // A Friday
        assertArrayEquals(byteArrayOf(0xEA.toByte(), 7, 12, 25, 18, 41, 51, 4), Commands.setClock(t).payload)
    }

    /** Guards the promise that the app never sends anything destructive. */
    @Test fun onlyKnownSafeCommandsExist() {
        val sent = HistoryKind.entries.map { Commands.history(it) } + Commands.deviceInfo() + Commands.historyReceived() +
            Commands.measure(true, 0) + Commands.setClock(eight)
        val codes = sent.map { (it.group shl 8) or it.command }.toSet()
        assertEquals(setOf(0x0502, 0x0504, 0x0506, 0x0509, 0x0200, 0x0580, 0x032F, 0x0100), codes)
        assertTrue(codes.none { it in 0x0540..0x0552 }) // delete range
    }

    @Test fun endlessDownloadIsStopped() {
        val d = HistoryDownload(HistoryKind.HEART)
        d.accept(Frame(5, 6, byteArrayOf(1, 0)))
        var state: HistoryDownload.State = HistoryDownload.State.Waiting
        var frames = 0
        while (state === HistoryDownload.State.Waiting && frames++ < 1000) state = d.accept(Frame(5, 0x15, ByteArray(4000)))
        assertSame(HistoryDownload.State.TooLong, state)
        assertTrue(frames * 4000 > HistoryDownload.MAX_BYTES && (frames - 1) * 4000 <= HistoryDownload.MAX_BYTES)
    }
}
