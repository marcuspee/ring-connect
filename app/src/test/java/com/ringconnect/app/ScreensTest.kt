package com.ringconnect.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Handler
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.*
import com.ringconnect.app.data.*
import com.ringconnect.app.health.HealthPoint
import com.ringconnect.app.protocol.*
import com.ringconnect.app.ui.*
import kotlinx.coroutines.*
import kotlinx.coroutines.android.asCoroutineDispatcher
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.*
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.*
import org.robolectric.shadows.ShadowDialog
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
        date = today, today = today, day = sample(today), trend = (6 downTo 0).map { sample(today.minusDays(it.toLong())) }, healthAvailable = true, healthEnabled = true, healthAllowed = HealthPoint.entries.toSet(),
        autoTime = today.atTime(8, 5).atZone(zone).toEpochSecond(), newestReading = today.atTime(7, 58).atZone(zone).toEpochSecond())

    private fun roots(v: android.view.View): List<RootForTest> =
        listOfNotNull(v as? RootForTest) + ((v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).flatMap { roots(g.getChildAt(it)) } } ?: emptyList())

    // Compose keeps its usual frame clock between tests, where it stops working, so each test brings its own.
    private val frames = BroadcastFrameClock()
    private val ui = Handler(Looper.getMainLooper()).asCoroutineDispatcher() + frames
    private var time = 0L

    private fun settle() = repeat(10) {
        Snapshot.sendApplyNotifications()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
        time += 100_000_000
        frames.sendFrame(time)
        shadowOf(Looper.getMainLooper()).idle()
    }

    /** Taps whatever can be tapped and contains [text]. */
    private fun tap(v: android.view.View, text: String) {
        val node = roots(v).flatMap { it.semanticsOwner.getAllSemanticsNodes(true) }.last { n ->
            SemanticsActions.OnClick in n.config && n.config.getOrNull(SemanticsProperties.Text).orEmpty().any { text in it.text }
        }
        node.config[SemanticsActions.OnClick].action!!()
        settle()
    }

    private fun draw(name: String, s: UiState, tab: Tab, vararg taps: String, actions: Actions = Actions()) {
        val c = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val recomposer = Recomposer(ui)
        val running = CoroutineScope(ui).launch { recomposer.runRecomposeAndApplyChanges() }
        c.get().setContent(recomposer) { App(s, actions, tab) }
        settle()
        val v = c.get().window.decorView
        fun popup() = ShadowDialog.getLatestDialog()?.takeIf { it.isShowing }?.window?.decorView
        taps.forEach { tap(popup() ?: v, it) }
        val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888); val canvas = Canvas(b); v.draw(canvas)
        popup()?.let { p ->
            canvas.drawColor(0x99000000.toInt()) // The system dims the screen behind a pop-up.
            canvas.translate((v.width - p.width) / 2f, (v.height - p.height) / 2f); p.draw(canvas)
        }
        File("build/screens").apply { mkdirs() }.resolve("$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        recomposer.cancel()
        running.cancel()
        c.pause().stop().destroy()
    }

    @Test fun appIcon() {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val icon = context.getDrawable(R.mipmap.ic_launcher) as android.graphics.drawable.AdaptiveIconDrawable
        org.junit.Assert.assertNotNull(icon.monochrome)
        val b = Bitmap.createBitmap(384, 384, Bitmap.Config.ARGB_8888)
        icon.setBounds(0, 0, 384, 384); icon.draw(Canvas(b))
        File("build/screens").apply { mkdirs() }.resolve("icon.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun day() = draw("day", state, Tab.DAY)
    @Test @Config(qualifiers = "w400dp-h1500dp-night-xhdpi") fun dayDark() = draw("day-dark", state.copy(color = RingColor.BLACK), Tab.DAY)
    @Test fun trends() = draw("trends", state, Tab.TRENDS)
    @Test fun trends30() = draw("trends30", state.copy(trendDays = 30, trend = (29 downTo 0).map { if (it in 10..12) DaySummary(today.minusDays(it.toLong()), null, 0, 0, emptyList(), emptyList(), emptyList()) else sample(today.minusDays(it.toLong())) }), Tab.TRENDS)
    @Test fun ring() = draw("ring", state.copy(liveLabel = "Heart rate", liveValue = 71), Tab.RING)
    @Test @Config(qualifiers = "w400dp-h1500dp-night-xhdpi") fun ringDarkBlack() = draw("ring-dark", state.copy(color = RingColor.BLACK, clockSet = state.lastSync), Tab.RING)
    @Test @Config(qualifiers = "w400dp-h880dp-xhdpi") fun ringOpen() {
        var auto: Boolean? = null
        draw("ring-open", state, Tab.RING, "Ring settings", "Background sync", actions = Actions(setAutoSync = { auto = it }))
        org.junit.Assert.assertEquals(false, auto)
    }
    @Test @Config(qualifiers = "w400dp-h880dp-night-xhdpi") fun ringOpenDark() = draw("ring-open-dark", state, Tab.RING, "Ring settings")
    @Test @Config(qualifiers = "w400dp-h880dp-night-xhdpi") fun healthDark() = draw("health-dark", state, Tab.RING, "Review data sent")
    @Test @Config(qualifiers = "w400dp-h880dp-xhdpi") fun health() {
        val set = mutableListOf<Pair<HealthPoint, Boolean>>()
        draw("health", state.copy(healthOff = setOf(HealthPoint.PRESSURE), healthAllowed = HealthPoint.entries.toSet() - HealthPoint.DISTANCE - HealthPoint.HRV),
            Tab.RING, "Review data sent", "Heart rate variability", "Sleep", actions = Actions(setHealthPoint = { p, on -> set += p to on }))
        org.junit.Assert.assertEquals(listOf(HealthPoint.HRV to true, HealthPoint.SLEEP to false), set)
    }
    @Test @Config(qualifiers = "w400dp-h880dp-xhdpi") fun deleteAll() {
        var deleted = false
        draw("delete", state, Tab.RING, "Delete data from this phone", actions = Actions(deleteData = { deleted = true }))
        org.junit.Assert.assertFalse(deleted) // Only after confirming.
    }
    @Test @Config(qualifiers = "w400dp-h880dp-night-xhdpi") fun deleteAllDark() = draw("delete-dark", state, Tab.RING, "Delete data from this phone")
    @Test fun firstRun() = draw("first-run", UiState(day = DaySummary(today, null, 0, 0, emptyList(), emptyList(), emptyList())), Tab.RING)
    @Test fun emptyDay() = draw("empty", state.copy(busy = "Reading sleep", day = DaySummary(today, null, 0, 0, emptyList(), emptyList(), emptyList())), Tab.DAY)
}
