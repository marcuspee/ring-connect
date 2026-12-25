package com.ringconnect.app.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.ringconnect.app.protocol.*

/** Local storage. Every table is keyed by time, so syncing the same data twice adds nothing. */
class Store(context: Context, name: String? = "ring.db") : SQLiteOpenHelper(context, name, null, 2) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE steps(start INTEGER PRIMARY KEY, finish INTEGER, steps INTEGER, meters INTEGER, kcal INTEGER)")
        db.execSQL("CREATE TABLE heart(time INTEGER PRIMARY KEY, bpm INTEGER)")
        db.execSQL("CREATE TABLE vitals(time INTEGER PRIMARY KEY, spo2 INTEGER, hrv INTEGER, breaths INTEGER, systolic INTEGER, diastolic INTEGER)")
        db.execSQL("CREATE TABLE sleep(start INTEGER PRIMARY KEY, finish INTEGER)")
        db.execSQL("CREATE TABLE stage(start INTEGER PRIMARY KEY, finish INTEGER, kind TEXT)")
    }

    override fun onUpgrade(db: SQLiteDatabase, old: Int, new: Int) {
        if (old < 2) {
            db.execSQL("ALTER TABLE vitals ADD COLUMN systolic INTEGER")
            db.execSQL("ALTER TABLE vitals ADD COLUMN diastolic INTEGER")
        }
    }

    fun saveSteps(r: List<StepRecord>) = tx { db ->
        r.forEach { db.put("steps", "start" to it.start, "finish" to it.end, "steps" to it.steps, "meters" to it.meters, "kcal" to it.kcal) }
    }

    fun saveHeart(r: List<HeartRecord>) = tx { db -> r.forEach { db.put("heart", "time" to it.time, "bpm" to it.bpm) } }

    fun saveVitals(r: List<VitalsRecord>) = tx { db ->
        r.forEach { db.put("vitals", "time" to it.time, "spo2" to it.spo2, "hrv" to it.hrvMs, "breaths" to it.breathsPerMinute,
            "systolic" to it.systolic, "diastolic" to it.diastolic) }
    }

    /** A night can be sent again with more stages, so it replaces whatever it overlaps. */
    fun saveSleep(r: List<SleepRecord>) = tx { db ->
        r.forEach { s ->
            val span = arrayOf(s.end.toString(), s.start.toString())
            db.delete("sleep", "start < ? AND finish > ?", span)
            db.delete("stage", "start < ? AND finish > ?", span)
            db.put("sleep", "start" to s.start, "finish" to s.end)
            s.stages.forEach { db.put("stage", "start" to it.start, "finish" to it.end, "kind" to it.stage.name) }
        }
    }

    fun steps(from: Long, to: Long) = rows("SELECT * FROM steps WHERE start>=? AND start<? ORDER BY start", from, to) {
        StepRecord(it.getLong(0), it.getLong(1), it.getInt(2), it.getInt(3), it.getInt(4))
    }

    fun heart(from: Long, to: Long) = rows("SELECT * FROM heart WHERE time>=? AND time<? ORDER BY time", from, to) {
        HeartRecord(it.getLong(0), it.getInt(1))
    }

    fun vitals(from: Long, to: Long) = rows("SELECT * FROM vitals WHERE time>=? AND time<? ORDER BY time", from, to) {
        VitalsRecord(it.getLong(0), it.intOrNull(1), it.intOrNull(2), it.intOrNull(3), it.intOrNull(4), it.intOrNull(5))
    }

    /** Sleep is found by when it ended, so a night belongs to the morning you woke up. */
    fun sleep(from: Long, to: Long): List<SleepRecord> =
        rows("SELECT * FROM sleep WHERE finish>=? AND finish<? ORDER BY start", from, to) { it.getLong(0) to it.getLong(1) }
            .map { (start, end) ->
                SleepRecord(start, end, rows("SELECT * FROM stage WHERE start>=? AND start<? ORDER BY start", start, end) {
                    SleepStage(it.getLong(0), it.getLong(1), Stage.valueOf(it.getString(2)))
                })
            }

    fun clear() = tx { db -> listOf("steps", "heart", "vitals", "sleep", "stage").forEach { db.delete(it, null, null) } }

    private fun tx(block: (SQLiteDatabase) -> Unit) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            block(db)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    private fun SQLiteDatabase.put(table: String, vararg values: Pair<String, Any?>) {
        val cv = ContentValues()
        values.forEach { (k, v) ->
            when (v) {
                is Long -> cv.put(k, v)
                is Int -> cv.put(k, v)
                is String -> cv.put(k, v)
                null -> cv.putNull(k)
            }
        }
        insertWithOnConflict(table, null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    private fun <T> rows(sql: String, from: Long, to: Long, map: (Cursor) -> T): List<T> =
        readableDatabase.rawQuery(sql, arrayOf(from.toString(), to.toString())).use { c ->
            buildList { while (c.moveToNext()) add(map(c)) }
        }

    private fun Cursor.intOrNull(i: Int) = if (isNull(i)) null else getInt(i)
}
