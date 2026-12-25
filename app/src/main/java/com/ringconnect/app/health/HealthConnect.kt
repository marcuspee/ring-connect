package com.ringconnect.app.health

import android.content.Context
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.*
import androidx.health.connect.client.records.metadata.Device
import androidx.health.connect.client.records.metadata.Metadata
import androidx.health.connect.client.time.TimeRangeFilter
import androidx.health.connect.client.units.Energy
import androidx.health.connect.client.units.Length
import androidx.health.connect.client.units.Percentage
import androidx.health.connect.client.units.Pressure
import com.ringconnect.app.data.Store
import com.ringconnect.app.data.restingBpm
import com.ringconnect.app.protocol.*
import java.time.Instant
import java.time.ZoneId
import kotlin.reflect.KClass

/** Everything the app can send. Each one has its own Health Connect permission and its own switch in the app. */
enum class HealthPoint(val label: String, val type: KClass<out Record>, val note: String? = null) {
    STEPS("Steps", StepsRecord::class),
    DISTANCE("Distance", DistanceRecord::class, "Estimated by the ring from your steps."),
    CALORIES("Active calories", ActiveCaloriesBurnedRecord::class, "Estimated by the ring from your steps."),
    HEART("Heart rate", HeartRateRecord::class),
    RESTING("Resting heart rate", RestingHeartRateRecord::class, "Worked out by this app from each day's lowest readings."),
    SPO2("Blood oxygen", OxygenSaturationRecord::class),
    HRV("Heart rate variability", HeartRateVariabilityRmssdRecord::class, "Less accurate. The ring's values can jump around."),
    BREATHS("Breathing rate", RespiratoryRateRecord::class),
    PRESSURE("Blood pressure", BloodPressureRecord::class, "Less accurate. This is the ring's estimate."),
    SLEEP("Sleep", SleepSessionRecord::class);

    val permission = HealthPermission.getWritePermission(type)
}

object HealthConnect {

    fun isAvailable(context: Context) =
        HealthConnectClient.getSdkStatus(context) == HealthConnectClient.SDK_AVAILABLE

    private suspend fun granted(context: Context) = if (!isAvailable(context)) emptySet() else
        HealthConnectClient.getOrCreate(context).permissionController.getGrantedPermissions()

    /** What the user has allowed in Health Connect. */
    suspend fun allowed(context: Context): Set<HealthPoint> =
        granted(context).let { g -> HealthPoint.entries.filter { it.permission in g }.toSet() }

    internal fun only(points: Set<HealthPoint>, records: List<Record>) = records.filter { r -> points.any { it.type == r::class } }

    /** Writes everything from [since] onwards. Fixed record ids mean a repeat replaces, never duplicates. */
    suspend fun export(context: Context, store: Store, since: Long, chosen: Set<HealthPoint>): Int {
        val client = HealthConnectClient.getOrCreate(context)
        val records = only(chosen intersect allowed(context), build(store, since, System.currentTimeMillis(), ZoneId.systemDefault()))
        // A night's start can move when the ring adds to it, which would change its id. This only
        // removes sleep that this app wrote.
        records.filterIsInstance<SleepSessionRecord>().minOfOrNull { it.startTime }?.let {
            client.deleteRecords(SleepSessionRecord::class, TimeRangeFilter.after(it.minusSeconds(12 * 3600)))
        }
        records.chunked(500).forEach { client.insertRecords(it) }
        return records.size
    }

    internal fun build(store: Store, since: Long, version: Long, zone: ZoneId): List<Record> {
        val until = Long.MAX_VALUE
        fun at(t: Long) = Instant.ofEpochSecond(t)
        fun offset(t: Long) = zone.rules.getOffset(at(t))
        fun id(key: String) = Metadata.autoRecorded(
            clientRecordId = key, clientRecordVersion = version, device = Device(type = Device.TYPE_RING),
        )

        val walks = store.steps(since, until)
        val steps = walks.filter { it.steps > 0 }.map {
            StepsRecord(at(it.start), offset(it.start), at(it.end), offset(it.end), it.steps.toLong(), id("steps-${it.start}"))
        }
        val distance = walks.filter { it.meters > 0 }.map {
            DistanceRecord(at(it.start), offset(it.start), at(it.end), offset(it.end), Length.meters(it.meters.toDouble()), id("distance-${it.start}"))
        }
        val calories = walks.filter { it.kcal > 0 }.map {
            ActiveCaloriesBurnedRecord(at(it.start), offset(it.start), at(it.end), offset(it.end), Energy.kilocalories(it.kcal.toDouble()), id("calories-${it.start}"))
        }
        // Export whole hours, so a repeat never replaces an hour with only part of its readings.
        val heart = store.heart(since / 3600 * 3600, until).groupBy { it.time / 3600 }.map { (hour, readings) ->
            val first = readings.first().time
            val last = readings.last().time + 1
            HeartRateRecord(at(first), offset(first), at(last), offset(last),
                readings.map { HeartRateRecord.Sample(at(it.time), it.bpm.toLong()) }, id("heart-$hour"))
        }
        // One a day, worked out from whole days so it matches the Day tab.
        val firstDay = at(since).atZone(zone).toLocalDate().atStartOfDay(zone).toEpochSecond()
        val resting = store.heart(firstDay, until).groupBy { at(it.time).atZone(zone).toLocalDate() }.mapNotNull { (date, readings) ->
            restingBpm(readings)?.let { bpm ->
                val lowest = readings.minBy { it.bpm }.time
                RestingHeartRateRecord(at(lowest), offset(lowest), bpm.toLong(), id("resting-$date"))
            }
        }
        // Health Connect refuses HRV above 200 ms and systolic pressure above 200 mmHg, and one refusal would stop the whole export.
        val hrv = store.vitals(since, until).filter { it.hrvMs != null && it.hrvMs in 1..200 }.map { v ->
            HeartRateVariabilityRmssdRecord(at(v.time), offset(v.time), v.hrvMs!!.toDouble(), id("hrv-${v.time}"))
        }
        val spo2 = store.vitals(since, until).mapNotNull { v ->
            v.spo2?.let { OxygenSaturationRecord(at(v.time), offset(v.time), Percentage(it.toDouble()), id("spo2-${v.time}")) }
        }
        val breaths = store.vitals(since, until).mapNotNull { v ->
            v.breathsPerMinute?.let { RespiratoryRateRecord(at(v.time), offset(v.time), it.toDouble(), id("breaths-${v.time}")) }
        }
        val pressure = store.vitals(since, until).filter { it.systolic != null && it.systolic <= 200 && it.diastolic != null }.map { v ->
            BloodPressureRecord(
                time = at(v.time), zoneOffset = offset(v.time), metadata = id("pressure-${v.time}"),
                systolic = Pressure.millimetersOfMercury(v.systolic!!.toDouble()),
                diastolic = Pressure.millimetersOfMercury(v.diastolic!!.toDouble()),
            )
        }
        val sleep = store.sleep(since, until).map { s ->
            SleepSessionRecord(at(s.start), offset(s.start), at(s.end), offset(s.end), id("sleep-${s.start}"),
                stages = s.stages.map { SleepSessionRecord.Stage(at(it.start), at(it.end), it.stage.toHealthConnect()) })
        }
        return listOf(steps, distance, calories, heart, resting, spo2, hrv, breaths, pressure, sleep).flatten()
    }

    private fun Stage.toHealthConnect() = when (this) {
        Stage.DEEP -> SleepSessionRecord.STAGE_TYPE_DEEP
        Stage.LIGHT -> SleepSessionRecord.STAGE_TYPE_LIGHT
        Stage.REM -> SleepSessionRecord.STAGE_TYPE_REM
        Stage.AWAKE -> SleepSessionRecord.STAGE_TYPE_AWAKE
    }
}
