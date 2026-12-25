package com.ringconnect.app

import androidx.health.connect.client.records.*
import androidx.test.core.app.ApplicationProvider
import com.ringconnect.app.data.*
import com.ringconnect.app.health.HealthConnect
import com.ringconnect.app.protocol.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.*

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DataTest {
    private val store = Store(ApplicationProvider.getApplicationContext(), null)
    private val zone = ZoneId.of("America/New_York")
    private val day = LocalDate.of(2026, 7, 2)
    private fun t(h: Int, m: Int = 0) = day.atTime(h, m).atZone(zone).toEpochSecond()
    private val night = SleepRecord(t(0) - 3600, t(7), listOf(
        SleepStage(t(0) - 3600, t(3), Stage.LIGHT), SleepStage(t(3), t(3, 30), Stage.AWAKE), SleepStage(t(3, 30), t(7), Stage.DEEP)))

    private fun fill() {
        store.saveSteps(listOf(StepRecord(t(8), t(8, 30), 500, 400, 20), StepRecord(t(23, 30), t(24 - 1, 59), 10, 8, 1), StepRecord(t(9), t(9, 30), 0, 0, 0)))
        store.saveHeart((0 until 24).map { HeartRecord(t(it), 60 + it) })
        store.saveVitals(listOf(VitalsRecord(t(2), 97, 40, null), VitalsRecord(t(3), null, 50, 14, 118, 77)))
        store.saveSleep(listOf(night))
    }

    @Test fun repeatSyncChangesNothing() {
        fill(); val once = store.day(day, zone); fill()
        assertEquals(once, store.day(day, zone))
        assertEquals(510, once.steps); assertEquals(97, once.spo2Average); assertEquals(45, once.hrvAverage)
        assertEquals(60, once.restingBpm); assertEquals(450, once.asleepMinutes)
    }

    @Test fun dayBoundaries() {
        store.saveHeart(listOf(HeartRecord(t(0) - 1, 50), HeartRecord(t(0), 60), HeartRecord(t(23, 59), 70)))
        assertEquals(listOf(60, 70), store.day(day, zone).heart.map { it.bpm })
        assertTrue(store.day(day.plusDays(1), zone).isEmpty)
    }

    @Test fun longerVersionOfNightReplacesIt() {
        store.saveSleep(listOf(night))
        val longer = night.copy(start = night.start - 600, end = t(8), stages = listOf(SleepStage(night.start - 600, t(8), Stage.REM)))
        store.saveSleep(listOf(longer))
        assertEquals(listOf(longer), store.sleep(0, Long.MAX_VALUE))
    }

    @Test fun healthConnectRecords() {
        fill()
        val r = HealthConnect.build(store, 0, 1, zone)
        assertEquals(510L, r.filterIsInstance<StepsRecord>().sumOf { it.count })
        assertEquals(24, r.filterIsInstance<HeartRateRecord>().sumOf { it.samples.size })
        assertEquals(1, r.filterIsInstance<OxygenSaturationRecord>().size)
        assertEquals(14.0, r.filterIsInstance<RespiratoryRateRecord>().single().rate, 0.0)
        val bp = r.filterIsInstance<BloodPressureRecord>().single()
        assertEquals(118.0, bp.systolic.inMillimetersOfMercury, 0.0); assertEquals(77.0, bp.diastolic.inMillimetersOfMercury, 0.0)
        val withoutNew = HealthConnect.allowed(r, HealthConnect.permissions.filterNot { "RESPIRATORY" in it || "PRESSURE" in it }.toSet())
        assertEquals(r.size - 2, withoutNew.size)
        val s = r.filterIsInstance<SleepSessionRecord>().single()
        assertEquals(3, s.stages.size); assertEquals(ZoneOffset.ofHours(-4), s.startZoneOffset)
        assertEquals(r.size, r.map { it.metadata.clientRecordId }.toSet().size)
    }

    @Test fun csv() {
        fill()
        val lines = store.toCsv().trim().lines()
        assertEquals("type,start,end,value", lines[0])
        assertTrue(lines.all { it.count { c -> c == ',' } == 3 })
        assertTrue("steps,2026-07-02T12:00:00Z,2026-07-02T12:30:00Z,500" in lines)
    }

    @Test fun upgradeKeepsOldReadings() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        context.openOrCreateDatabase("old.db", 0, null).use {
            it.execSQL("CREATE TABLE vitals(time INTEGER PRIMARY KEY, spo2 INTEGER, hrv INTEGER, breaths INTEGER)")
            it.execSQL("INSERT INTO vitals VALUES(100, 97, 40, 15)")
            it.version = 1
        }
        Store(context, "old.db").use { s ->
            assertEquals(listOf(VitalsRecord(100, 97, 40, 15)), s.vitals(0, 1000))
            s.saveVitals(listOf(VitalsRecord(100, 97, 40, 15, 118, 77)))
            assertEquals(118 to 77, s.vitals(0, 1000).single().let { it.systolic to it.diastolic })
        }
    }

    @Test fun clockCheckNoticesAWrongClock() {
        val now = 1_800_000_000L
        fun check(minutesOld: Long) = clockCheck(now - minutesOld * 60, now) { "T" }
        assertTrue("looks right" in check(19))
        assertTrue("looks right" in check(-1))
        assertTrue("at least 3 h 0 min ahead" in check(-180))
        assertTrue("was 2 h 5 min old" in check(125))
    }
}
