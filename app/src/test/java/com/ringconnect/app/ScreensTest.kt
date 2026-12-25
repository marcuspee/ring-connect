package com.ringconnect.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import com.ringconnect.app.data.*
import com.ringconnect.app.protocol.*
import com.ringconnect.app.ui.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.*
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.*
import java.io.File
import java.time.*
import kotlin.random.Random

/** Draws each screen with made-up data into app/build/screens. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w400dp-h1500dp-xhdpi")
class ScreensTest {
    private val zone = ZoneId.systemDefault()
    private val today = LocalDate.of(2026, 7, 2)

    private fun sample(d: LocalDate): DaySummary {
        val r = Random(d.toEpochDay()); val at = d.atStartOfDay(zone).toEpochSecond()
        var t = at - 2400
        val stages = List(18) { i ->
            val s = listOf(Stage.LIGHT, Stage.DEEP, Stage.LIGHT, Stage.REM, Stage.LIGHT, Stage.AWAKE)[i % 6]
            val len = if (s == Stage.AWAKE) 360L else r.nextLong(900, 2400); SleepStage(t, t + len, s).also { t += len }
        }
        val heart = (0 until 200).filter { it !in 90..115 }.map { HeartRecord(at + it * 360L, if (it < 65) r.nextInt(52, 60) else r.nextInt(66, 110)) }
        return DaySummary(d, r.nextInt(3000, 11000), 5400, 210, heart, List(8) { VitalsRecord(at + it * 3600L, r.nextInt(95, 99), r.nextInt(35, 60), 14, r.nextInt(110, 122), r.nextInt(70, 80)) },
            listOf(SleepRecord(stages.first().start, stages.last().end, stages)))
    }

    private val state = UiState(ring = PairedRing("", "BROOKSTONE ####"), battery = 82, firmware = "2.32", lastSync = today.atTime(8, 5).atZone(zone).toEpochSecond(),
        date = today, today = today, day = sample(today), trend = (6 downTo 0).map { sample(today.minusDays(it.toLong())) }, healthAvailable = true, healthEnabled = true,
        autoTime = today.atTime(8, 5).atZone(zone).toEpochSecond(), newestReading = today.atTime(7, 58).atZone(zone).toEpochSecond())

    private fun draw(name: String, s: UiState, tab: Tab) {
        val c = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        c.get().setContent { App(s, Actions(), tab) }
        repeat(5) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100)) }
        val v = c.get().window.decorView
        val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888); v.draw(Canvas(b))
        File("build/screens").apply { mkdirs() }.resolve("$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        c.pause().stop().destroy()
    }

    @Test fun day() = draw("day", state, Tab.DAY)
    @Test @Config(qualifiers = "w400dp-h1500dp-night-xhdpi") fun dayDark() = draw("day-dark", state.copy(color = RingColor.BLACK), Tab.DAY)
    @Test fun trends() = draw("trends", state, Tab.TRENDS)
    @Test fun trends30() = draw("trends30", state.copy(trendDays = 30, trend = (29 downTo 0).map { if (it in 10..12) DaySummary(today.minusDays(it.toLong()), null, 0, 0, emptyList(), emptyList(), emptyList()) else sample(today.minusDays(it.toLong())) }), Tab.TRENDS)
    @Test fun ring() = draw("ring", state.copy(liveLabel = "Heart rate", liveValue = 71), Tab.RING)
    @Test @Config(qualifiers = "w400dp-h1500dp-night-xhdpi") fun ringDarkBlack() = draw("ring-dark", state.copy(color = RingColor.BLACK, clockSet = state.lastSync), Tab.RING)
    @Test fun firstRun() = draw("first-run", UiState(day = DaySummary(today, null, 0, 0, emptyList(), emptyList(), emptyList())), Tab.RING)
    @Test fun emptyDay() = draw("empty", state.copy(busy = "Reading sleep", day = DaySummary(today, null, 0, 0, emptyList(), emptyList(), emptyList())), Tab.DAY)
}
