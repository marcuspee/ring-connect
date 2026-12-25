package com.ringconnect.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.*
import androidx.compose.ui.unit.*
import com.ringconnect.app.data.DaySummary
import com.ringconnect.app.protocol.*
import java.time.*
import kotlin.math.*

class ChartColors(val mark: Color, val grid: Color, val axis: Color, val ink: Color, val surface: Color)

@Composable
fun chartColors() = if (isSystemInDarkTheme())
    ChartColors(Color(0xFF1F9CB4), Color(0xFF2F2942), Color(0xFF4A4363), Color(0xFFA29DB3), Color(0xFF191526))
else ChartColors(Color(0xFF257DE0), Color(0xFFE7E7E7), Color(0xFFC2C2C2), Color(0xFF666666), Color.White)

private val AXIS_WIDTH = 40.dp
private val LABEL_HEIGHT = 20.dp

/** Reports the touched x position while a finger is down, and leaves the last one selected. */
private fun Modifier.touchX(onX: (Float) -> Unit) = pointerInput(Unit) {
    awaitEachGesture {
        val down = awaitFirstDown()
        onX(down.position.x)
        while (true) {
            val change = awaitPointerEvent().changes.firstOrNull() ?: break
            if (!change.pressed) break
            onX(change.position.x)
        }
    }
}

private fun DrawScope.label(measurer: TextMeasurer, text: String, color: Color, x: Float, y: Float, align: Float) {
    val t = measurer.measure(text, TextStyle(fontSize = 11.sp, color = color))
    drawText(t, topLeft = Offset((x - t.size.width * align).coerceIn(0f, max(0f, size.width - t.size.width)), y))
}

fun duration(minutes: Int) = if (minutes >= 60) "${minutes / 60}h ${minutes % 60}m" else "${minutes}m"

@Composable
fun HeartChart(readings: List<HeartRecord>, date: LocalDate, modifier: Modifier = Modifier) {
    val colors = chartColors()
    val measurer = rememberTextMeasurer()
    val zone = ZoneId.systemDefault()
    val from = date.atStartOfDay(zone).toEpochSecond()
    val length = date.plusDays(1).atStartOfDay(zone).toEpochSecond() - from
    val low = readings.minOf { it.bpm } / 20 * 20
    val high = (readings.maxOf { it.bpm } / 20 + 1) * 20
    var touch by remember(readings) { mutableStateOf<Float?>(null) }
    var width by remember { mutableFloatStateOf(1f) }
    val axis = with(LocalDensity()) { AXIS_WIDTH.toPx() }
    val picked = touch?.let { x ->
        val t = from + ((x - axis) / (width - axis) * length).toLong()
        readings.minBy { abs(it.time - t) }
    }
    Column(modifier) {
        ChartReadout(picked?.let { "${clock(it.time)}  ${it.bpm} bpm" } ?: "Touch the chart to see a reading")
        Canvas(
            Modifier.fillMaxWidth().height(160.dp).touchX { touch = it }
                .semantics { contentDescription = "Heart rate from ${readings.minOf { it.bpm }} to ${readings.maxOf { it.bpm }} bpm" }
        ) {
            width = size.width
            val bottom = size.height - LABEL_HEIGHT.toPx()
            fun x(t: Long) = axis + (size.width - axis) * (t - from) / length
            fun y(v: Int) = 8.dp.toPx() + (bottom - 8.dp.toPx()) * (high - v) / (high - low)
            for (v in low..high step max(20, (high - low) / 80 * 20)) {
                drawLine(if (v == low) colors.axis else colors.grid, Offset(axis, y(v)), Offset(size.width, y(v)), 1.dp.toPx())
                label(measurer, "$v", colors.ink, axis - 8.dp.toPx(), y(v) - 8.dp.toPx(), 1f)
            }
            for (h in listOf(0, 6, 12, 18)) label(measurer, "%02d:00".format(h), colors.ink, x(from + h * 3600L), bottom + 4.dp.toPx(), 0f)
            // Break the line where the ring wasn't measuring, so gaps look like gaps.
            var previous: HeartRecord? = null
            for ((i, r) in readings.withIndex()) {
                val p = previous
                val joined = p != null && r.time - p.time <= 5400
                if (joined) drawLine(colors.mark, Offset(x(p.time), y(p.bpm)), Offset(x(r.time), y(r.bpm)), 2.dp.toPx(), StrokeCap.Round)
                val next = readings.getOrNull(i + 1)
                if (!joined && (next == null || next.time - r.time > 5400)) drawCircle(colors.mark, 4.dp.toPx(), Offset(x(r.time), y(r.bpm)))
                previous = r
            }
            picked?.let {
                drawLine(colors.axis, Offset(x(it.time), 0f), Offset(x(it.time), bottom), 1.dp.toPx())
                drawCircle(colors.surface, 6.dp.toPx(), Offset(x(it.time), y(it.bpm)))
                drawCircle(colors.mark, 4.dp.toPx(), Offset(x(it.time), y(it.bpm)))
            }
        }
    }
}

@Composable
fun SleepChart(sleep: SleepRecord, modifier: Modifier = Modifier) {
    val colors = chartColors()
    val measurer = rememberTextMeasurer()
    val lanes = listOf(Stage.AWAKE, Stage.REM, Stage.LIGHT, Stage.DEEP)
    var touch by remember(sleep) { mutableStateOf<Float?>(null) }
    var width by remember { mutableFloatStateOf(1f) }
    val axis = with(LocalDensity()) { 48.dp.toPx() }
    val picked = touch?.let { x ->
        val t = sleep.start + ((x - axis) / (width - axis) * (sleep.end - sleep.start)).toLong()
        sleep.stages.minBy { if (t in it.start..it.end) 0L else min(abs(t - it.start), abs(t - it.end)) }
    }
    Column(modifier) {
        ChartReadout(picked?.let { "${clock(it.start)} to ${clock(it.end)}  ${it.stage.title}, ${duration(((it.end - it.start) / 60).toInt())}" }
            ?: "Touch the chart to see a stage")
        Canvas(
            Modifier.fillMaxWidth().height(148.dp).touchX { touch = it }.semantics {
                contentDescription = lanes.joinToString { l -> "${l.title} ${duration(sleep.minutes(l))}" }
            }
        ) {
            width = size.width
            val bottom = size.height - LABEL_HEIGHT.toPx()
            val lane = bottom / lanes.size
            fun x(t: Long) = axis + (size.width - axis) * (t - sleep.start) / (sleep.end - sleep.start)
            lanes.forEachIndexed { i, stage ->
                val middle = lane * (i + 0.5f)
                drawLine(colors.grid, Offset(axis, middle), Offset(size.width, middle), 1.dp.toPx())
                label(measurer, stage.title, colors.ink, 0f, middle - 8.dp.toPx(), 0f)
                val bar = 16.dp.toPx()
                sleep.stages.filter { it.stage == stage }.forEach {
                    val w = max(2.dp.toPx(), x(it.end) - x(it.start))
                    drawRoundRect(
                        if (picked == null || picked == it) colors.mark else colors.mark.copy(alpha = 0.45f),
                        Offset(x(it.start), middle - bar / 2), Size(w, bar), CornerRadius(min(4.dp.toPx(), w / 2)),
                    )
                }
            }
            label(measurer, clock(sleep.start), colors.ink, axis, bottom + 4.dp.toPx(), 0f)
            label(measurer, clock(sleep.end), colors.ink, size.width, bottom + 4.dp.toPx(), 1f)
        }
    }
}

/** One bar for each day, or a dot when [fromZero] is false and only the level matters. */
@Composable
fun DayChart(
    days: List<DaySummary>, name: String, value: (DaySummary) -> Int?, format: (Int) -> String,
    fromZero: Boolean, modifier: Modifier = Modifier, axisFormat: (Int) -> String = { "$it" }, axisStep: Int = 10,
) {
    val colors = chartColors()
    val measurer = rememberTextMeasurer()
    val values = days.map(value)
    val known = values.filterNotNull()
    var picked by remember(days) { mutableStateOf<Int?>(null) }
    var width by remember { mutableFloatStateOf(1f) }
    val axis = with(LocalDensity()) { AXIS_WIDTH.toPx() }
    Column(modifier) {
        if (known.isEmpty()) {
            ChartReadout("No data for these days")
            return@Column
        }
        ChartReadout(picked?.let { i -> "${dayLabel(days[i].date)}  ${values[i]?.let(format) ?: "No data"}" }
            ?: "Average ${format(known.average().roundToInt())}")
        val low = if (fromZero) 0 else known.min() / axisStep * axisStep
        val step = generateSequence(axisStep) { it * 2 }.first { (known.max() - low) / it < 4 }
        val high = low + ((known.max() - low) / step + 1) * step
        Canvas(
            Modifier.fillMaxWidth().height(140.dp)
                .touchX { x -> picked = ((x - axis) / (width - axis) * days.size).toInt().coerceIn(days.indices) }
                .semantics { contentDescription = "$name by day, average ${format(known.average().roundToInt())}" }
        ) {
            width = size.width
            val bottom = size.height - LABEL_HEIGHT.toPx()
            val slot = (size.width - axis) / days.size
            fun x(i: Int) = axis + slot * (i + 0.5f)
            fun y(v: Int) = 8.dp.toPx() + (bottom - 8.dp.toPx()) * (high - v) / (high - low)
            for (v in low..high step step) {
                drawLine(if (v == low) colors.axis else colors.grid, Offset(axis, y(v)), Offset(size.width, y(v)), 1.dp.toPx())
                label(measurer, axisFormat(v), colors.ink, axis - 8.dp.toPx(), y(v) - 8.dp.toPx(), 1f)
            }
            values.forEachIndexed { i, v ->
                if (v == null) return@forEachIndexed
                val color = if (picked == null || picked == i) colors.mark else colors.mark.copy(alpha = 0.45f)
                if (fromZero) {
                    val w = min(24.dp.toPx(), slot - 2.dp.toPx())
                    val r = min(4.dp.toPx(), min(w / 2, y(low) - y(v)))
                    drawPath(Path().apply {
                        addRoundRect(RoundRect(Rect(x(i) - w / 2, y(v), x(i) + w / 2, y(low)), CornerRadius(r), CornerRadius(r)))
                    }, color)
                } else {
                    val before = values.getOrNull(i - 1)
                    if (before != null) drawLine(colors.mark, Offset(x(i - 1), y(before)), Offset(x(i), y(v)), 2.dp.toPx())
                }
            }
            if (!fromZero) values.forEachIndexed { i, v ->
                if (v != null && (days.size <= 7 || picked == i || (values.getOrNull(i - 1) == null && values.getOrNull(i + 1) == null))) {
                    drawCircle(colors.surface, 6.dp.toPx(), Offset(x(i), y(v)))
                    drawCircle(colors.mark, 4.dp.toPx(), Offset(x(i), y(v)))
                }
            }
            days.forEachIndexed { i, d ->
                if (days.size <= 7) label(measurer, d.date.dayOfWeek.getDisplayName(java.time.format.TextStyle.SHORT, locale()), colors.ink, x(i), bottom + 4.dp.toPx(), 0.5f)
                else if (i % 7 == 1) label(measurer, shortDate(d.date), colors.ink, x(i), bottom + 4.dp.toPx(), 0.5f)
            }
        }
    }
}

@Composable
private fun ChartReadout(text: String) =
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(bottom = 8.dp))

@Composable
private fun LocalDensity() = androidx.compose.ui.platform.LocalDensity.current

private fun locale() = java.util.Locale.getDefault()
fun clock(t: Long): String = java.time.format.DateTimeFormatter.ofLocalizedTime(java.time.format.FormatStyle.SHORT)
    .format(Instant.ofEpochSecond(t).atZone(ZoneId.systemDefault()))
fun shortDate(d: LocalDate): String = java.time.format.DateTimeFormatter.ofPattern("d MMM", locale()).format(d)
fun dayLabel(d: LocalDate): String = java.time.format.DateTimeFormatter.ofPattern("EEE d MMM", locale()).format(d)
fun SleepRecord.minutes(s: Stage) = (stages.filter { it.stage == s }.sumOf { it.end - it.start } / 60).toInt()
val Stage.title get() = when (this) { Stage.DEEP -> "Deep"; Stage.LIGHT -> "Light"; Stage.REM -> "REM"; Stage.AWAKE -> "Awake" }
