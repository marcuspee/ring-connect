package com.ringconnect.app.health

import android.content.Context
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.*
import androidx.health.connect.client.records.metadata.Device
import androidx.health.connect.client.records.metadata.Metadata
import androidx.health.connect.client.time.TimeRangeFilter
import androidx.health.connect.client.units.Percentage
import androidx.health.connect.client.units.Pressure
import com.ringconnect.app.data.Store
import com.ringconnect.app.protocol.*
import java.time.Instant
import java.time.ZoneId

object HealthConnect {
    private val required = setOf(
        StepsRecord::class, HeartRateRecord::class, OxygenSaturationRecord::class, SleepSessionRecord::class,
    ).map { HealthPermission.getWritePermission(it) }.toSet()

    /** Added after the first version. Export carries on without them if they're not allowed. */
    private val optional = setOf(RespiratoryRateRecord::class, BloodPressureRecord::class)
        .map { HealthPermission.getWritePermission(it) }.toSet()

    val permissions = required + optional

    fun isAvailable(context: Context) =
        HealthConnectClient.getSdkStatus(context) == HealthConnectClient.SDK_AVAILABLE

    private suspend fun granted(context: Context) = if (!isAvailable(context)) emptySet() else
        HealthConnectClient.getOrCreate(context).permissionController.getGrantedPermissions()

    suspend fun hasPermissions(context: Context) = granted(context).containsAll(required)
    suspend fun hasAllPermissions(context: Context) = granted(context).containsAll(permissions)

    internal fun allowed(records: List<Record>, granted: Set<String>) =
        records.filter { HealthPermission.getWritePermission(it::class) in granted }

    /** Writes everything from [since] onwards. Fixed record ids mean a repeat replaces, never duplicates. */
    suspend fun export(context: Context, store: Store, since: Long): Int {
        val client = HealthConnectClient.getOrCreate(context)
        val records = allowed(build(store, since, System.currentTimeMillis(), ZoneId.systemDefault()), granted(context))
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

        val steps = store.steps(since, until).filter { it.steps > 0 }.map {
            StepsRecord(at(it.start), offset(it.start), at(it.end), offset(it.end), it.steps.toLong(), id("steps-${it.start}"))
        }
        // Export whole hours, so a repeat never replaces an hour with only part of its readings.
        val heart = store.heart(since / 3600 * 3600, until).groupBy { it.time / 3600 }.map { (hour, readings) ->
            val first = readings.first().time
            val last = readings.last().time + 1
            HeartRateRecord(at(first), offset(first), at(last), offset(last),
                readings.map { HeartRateRecord.Sample(at(it.time), it.bpm.toLong()) }, id("heart-$hour"))
        }
        val spo2 = store.vitals(since, until).mapNotNull { v ->
            v.spo2?.let { OxygenSaturationRecord(at(v.time), offset(v.time), Percentage(it.toDouble()), id("spo2-${v.time}")) }
        }
        val breaths = store.vitals(since, until).mapNotNull { v ->
            v.breathsPerMinute?.let { RespiratoryRateRecord(at(v.time), offset(v.time), it.toDouble(), id("breaths-${v.time}")) }
        }
        val pressure = store.vitals(since, until).filter { it.systolic != null && it.diastolic != null }.map { v ->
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
        return listOf(steps, heart, spo2, breaths, pressure, sleep).flatten()
    }

    private fun Stage.toHealthConnect() = when (this) {
        Stage.DEEP -> SleepSessionRecord.STAGE_TYPE_DEEP
        Stage.LIGHT -> SleepSessionRecord.STAGE_TYPE_LIGHT
        Stage.REM -> SleepSessionRecord.STAGE_TYPE_REM
        Stage.AWAKE -> SleepSessionRecord.STAGE_TYPE_AWAKE
    }
}
