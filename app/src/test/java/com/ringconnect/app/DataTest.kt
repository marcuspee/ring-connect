package com.ringconnect.app

import androidx.health.connect.client.records.*
import androidx.test.core.app.ApplicationProvider
import com.ringconnect.app.data.*
import com.ringconnect.app.health.*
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
        assertEquals(408.0, r.filterIsInstance<DistanceRecord>().sumOf { it.distance.inMeters }, 0.0)
        assertEquals(21.0, r.filterIsInstance<ActiveCaloriesBurnedRecord>().sumOf { it.energy.inKilocalories }, 1e-6)
        assertEquals(listOf(40.0, 50.0), r.filterIsInstance<HeartRateVariabilityRmssdRecord>().map { it.heartRateVariabilityMillis })
        val resting = r.filterIsInstance<RestingHeartRateRecord>().single()
        assertEquals(store.day(day, zone).restingBpm!!.toLong(), resting.beatsPerMinute); assertEquals(t(0), resting.time.epochSecond)
        assertEquals("every kind is sent", HealthPoint.entries.map { it.type }.toSet(), r.map { it::class }.toSet())
        val fewer = HealthConnect.only(HealthPoint.entries.toSet() - HealthPoint.BREATHS - HealthPoint.PRESSURE, r)
        assertEquals(r.size - 2, fewer.size)
        val s = r.filterIsInstance<SleepSessionRecord>().single()
        assertEquals(3, s.stages.size); assertEquals(ZoneOffset.ofHours(-4), s.startZoneOffset)
        assertEquals(r.size, r.map { it.metadata.clientRecordId }.toSet().size)
    }

    @Test fun valuesHealthConnectRefusesAreLeftOut() {
        store.saveVitals(listOf(VitalsRecord(t(2), 97, 230, null, 210, 90)))
        assertEquals(listOf(OxygenSaturationRecord::class), HealthConnect.build(store, 0, 1, zone).map { it::class })
    }

    /** An export that starts mid-day must not work out resting heart rate from part of that day. */
    @Test fun restingHeartRateUsesWholeDays() {
        fill()
        val r = HealthConnect.build(store, t(20), 1, zone).filterIsInstance<RestingHeartRateRecord>().single()
        assertEquals(60L, r.beatsPerMinute)
    }

    @Test fun everyHealthPointIsInTheManifest() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val asked = context.packageManager.getPackageInfo(context.packageName, android.content.pm.PackageManager.GET_PERMISSIONS).requestedPermissions!!.toSet()
        assertEquals(emptySet<String>(), HealthPoint.entries.map { it.permission }.toSet() - asked)
    }

    @Test fun logForGitHubHidesReadings() {
        val log = DiagnosticLog()
        fun got(uuid: String, f: Frame) = log.add("< $uuid ${f.encode().hex()}")
        got("be940001", Frame(2, 0, byteArrayOf(1, 0, 32, 2, 0, 87)))
        got("be940001", Frame(5, 6, byteArrayOf(1, 0, 6, 0)))
        got("be940001", Frame(6, 1, byteArrayOf(0x48)))
        got("be940003", Frame(5, 0x15, byteArrayOf(1, 2, 3, 4, 0, 0x48)))
        log.add("< be940003 0502")
        log.add("> 050606000000")
        log.add("health connect failed: java.lang.IllegalArgumentException: value 0x48 too high")
        val lines = log.textWithoutReadings().lines().map { it.substringAfter(' ') }
        assertTrue(lines[0].startsWith("< be940001 02000c00....2002..57")); assertTrue(lines[1].startsWith("< be940001 0506"))
        assertEquals(listOf("< be940001 (7 bytes hidden)", "< be940003 (12 bytes hidden)", "< be940003 (2 bytes hidden)", "> 050606000000",
            "health connect failed: java.lang.IllegalArgumentException"), lines.drop(2))
        assertTrue("0x48" in log.text())
    }

    @Test fun logForGitHubHidesLongReplies() {
        val log = DiagnosticLog()
        log.add("< be940001 " + Frame(2, 0, ByteArray(40) { 0x41 }).encode().hex())
        assertTrue(log.textWithoutReadings().endsWith("< be940001 (46 bytes hidden)"))
    }

    @Test fun deletingLeavesNothingBehind() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val repo = RingRepository(context)
        val now = System.currentTimeMillis() / 1000
        repo.store.saveHeart(listOf(HeartRecord(now, 61)))
        repo.prefs.edit().putLong("newestReading", now).commit()
        repo.log.add("reading")
        val first = repo.fileToShare("ring-data.csv", repo.store.toCsv())
        val second = repo.fileToShare("ring-data.csv", "x")
        assertNotEquals(first, second) // Access given to one export never covers the next.
        assertTrue(first.exists())
        kotlinx.coroutines.runBlocking { repo.deleteData() }
        assertEquals(0, repo.store.heart(0, Long.MAX_VALUE).size)
        assertEquals("", repo.log.text())
        assertFalse(repo.prefs.contains("newestReading"))
        assertFalse(java.io.File(context.cacheDir, "shared").exists())
    }

    @Test fun oldExportsAreRemoved() {
        val repo = RingRepository(ApplicationProvider.getApplicationContext())
        val old = repo.fileToShare("ring-data.csv", "old")
        old.parentFile!!.setLastModified(System.currentTimeMillis() - 2 * 86_400_000L)
        val new = repo.fileToShare("ring-data.csv", "new")
        assertFalse(old.exists())
        assertEquals("new", new.readText())
    }

    @Test fun nothingIsBackedUpOrMovedToAnotherPhone() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val excluded = mutableMapOf<String, MutableSet<String>>()
        val xml = context.resources.getXml(R.xml.data_extraction_rules)
        var section = ""
        while (xml.next() != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) if (xml.eventType == org.xmlpull.v1.XmlPullParser.START_TAG) when (xml.name) {
            "cloud-backup", "device-transfer" -> { section = xml.name; excluded[section] = mutableSetOf() }
            "exclude" -> { assertEquals(".", xml.getAttributeValue(null, "path")); excluded[section]!! += xml.getAttributeValue(null, "domain") }
            "include" -> fail("nothing may be included")
        }
        val all = setOf("root", "file", "database", "sharedpref", "external", "device_root", "device_file", "device_database", "device_sharedpref")
        assertEquals(mapOf("cloud-backup" to all, "device-transfer" to all), excluded)
    }

    @Test fun backgroundSyncIsPutBackOnOnce() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        context.getSharedPreferences("ring", 0).edit().clear().putBoolean("autoSync", false).commit()
        val repo = RingRepository(context)
        assertTrue(repo.autoSync)
        repo.autoSync = false
        assertFalse(RingRepository(context).autoSync)
    }

    @Test fun csv() {
        fill()
        val lines = store.toCsv().trim().lines()
        assertEquals("type,start,end,value", lines[0])
        assertTrue(lines.all { it.count { c -> c == ',' } == 3 })
        assertTrue("steps,2026-07-02T12:00:00Z,2026-07-02T12:30:00Z,500" in lines)
        assertTrue("active_calories_kcal,2026-07-02T12:00:00Z,2026-07-02T12:30:00Z,20" in lines)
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
