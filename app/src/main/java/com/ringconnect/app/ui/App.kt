package com.ringconnect.app.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.ringconnect.app.UiState
import com.ringconnect.app.ble.FoundRing
import com.ringconnect.app.data.*
import com.ringconnect.app.protocol.*
import java.time.*

class Actions(
    val scan: () -> Unit = {}, val pair: (FoundRing) -> Unit = {}, val sync: () -> Unit = {},
    val measure: (Int) -> Unit = {}, val stop: () -> Unit = {}, val showDate: (LocalDate) -> Unit = {},
    val showTrend: (Int) -> Unit = {}, val forget: () -> Unit = {}, val deleteData: () -> Unit = {},
    val setHealth: (Boolean) -> Unit = {}, val shareCsv: () -> Unit = {}, val shareLog: () -> Unit = {},
    val dismissMessage: () -> Unit = {}, val setAutoSync: (Boolean) -> Unit = {},
    val testClock: (ClockFormat) -> Unit = {}, val checkClock: (Boolean) -> Unit = {},
)

enum class Tab(val title: String, val symbol: String) { DAY("Day", "●"), TRENDS("Trends", "▮"), RING("Ring", "○") }

private val light = lightColorScheme(
    primary = Color(0xFF1B64BE), background = Color(0xFFF9F9F9), surface = Color(0xFFF9F9F9), surfaceContainer = Color.White,
    onSurface = Color(0xFF191919), onSurfaceVariant = Color(0xFF666666), secondaryContainer = Color(0xFFCCE3FD),
)
private val dark = darkColorScheme(
    primary = Color(0xFF84B9F3), onPrimary = Color(0xFF0B0B0B), background = Color(0xFF0B0B0B), surface = Color(0xFF0B0B0B), surfaceContainer = Color(0xFF191919),
    onSurface = Color(0xFFEFEFEF), onSurfaceVariant = Color(0xFF9C9C9C), secondaryContainer = Color(0xFF0E3D7E),
)

@Composable
fun App(state: UiState, actions: Actions, initial: Tab = if (state.ring == null) Tab.RING else Tab.DAY) {
    MaterialTheme(if (isSystemInDarkTheme()) dark else light) {
        var tab by rememberSaveable { mutableStateOf(initial) }
        val snackbar = remember { SnackbarHostState() }
        LaunchedEffect(state.message) {
            state.message?.let { snackbar.showSnackbar(it, duration = SnackbarDuration.Long); actions.dismissMessage() }
        }
        Scaffold(
            snackbarHost = { SnackbarHost(snackbar) },
            bottomBar = {
                NavigationBar {
                    Tab.entries.forEach { t ->
                        NavigationBarItem(tab == t, { tab = t }, icon = { Text(t.symbol) }, label = { Text(t.title) })
                    }
                }
            },
        ) { padding ->
            LazyColumn(
                Modifier.fillMaxSize().padding(padding),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (state.busy != null) item("busy") { Busy(state, actions) }
                when (tab) {
                    Tab.DAY -> day(state, actions) { tab = Tab.RING }
                    Tab.TRENDS -> trends(state, actions)
                    Tab.RING -> ring(state, actions)
                }
            }
        }
    }
}

@Composable
private fun Panel(title: String? = null, content: @Composable ColumnScope.() -> Unit) {
    Card(colors = CardDefaults.cardColors(MaterialTheme.colorScheme.surfaceContainer), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            if (title != null) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(4.dp))
            }
            content()
        }
    }
}

@Composable
private fun Busy(state: UiState, actions: Actions) = Panel {
    Row(verticalAlignment = Alignment.CenterVertically) {
        CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 3.dp)
        Text(state.busy.orEmpty(), Modifier.weight(1f).padding(horizontal = 16.dp))
        TextButton(actions.stop) { Text("Stop") }
    }
}

@Composable
private fun Note(text: String) =
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)

private fun whenText(t: Long) = "${dayLabel(Instant.ofEpochSecond(t).atZone(ZoneId.systemDefault()).toLocalDate())} ${clock(t)}"

private fun LazyListScope.day(state: UiState, actions: Actions, openRing: () -> Unit) {
    item("date") {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            TextButton({ actions.showDate(state.date.minusDays(1)) }) { Text("‹ Earlier") }
            Text(
                if (state.date == state.today) "Today" else dayLabel(state.date),
                Modifier.weight(1f), style = MaterialTheme.typography.titleLarge,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
            TextButton({ actions.showDate(state.date.plusDays(1)) }, enabled = state.date < state.today) { Text("Later ›") }
        }
    }
    if (state.ring == null) {
        item("add") {
            Panel("Add your ring") {
                Note("Ring Connect reads the data stored on your ring and keeps it on this phone.")
                Button(openRing, Modifier.padding(top = 12.dp)) { Text("Find my ring") }
            }
        }
    } else item("sync") {
        Panel {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(state.ring.name, style = MaterialTheme.typography.titleMedium)
                    Note(listOfNotNull(
                        state.battery?.let { "Battery $it%" },
                        state.lastSync?.let { "Synced ${whenText(it)}" } ?: "Not synced yet",
                    ).joinToString("  ·  "))
                }
                Button(actions.sync, enabled = state.busy == null) { Text("Sync") }
            }
        }
    }
    val day = state.day ?: return
    if (day.isEmpty) {
        item("none") { Panel("No data for this day") { Note("Wear the ring, then sync to see your steps, heart rate and sleep.") } }
        return
    }
    item("tiles") { Tiles(day) }
    items(day.sleep) { s ->
        Panel("Sleep") {
            Note("${clock(s.start)} to ${clock(s.end)}")
            Spacer(Modifier.height(8.dp))
            SleepChart(s)
            Row(Modifier.fillMaxWidth().padding(top = 12.dp), Arrangement.SpaceBetween) {
                listOf(Stage.DEEP, Stage.LIGHT, Stage.REM, Stage.AWAKE).forEach {
                    Column { Note(it.title); Text(duration(s.minutes(it)), fontWeight = FontWeight.Medium) }
                }
            }
        }
    }
    if (day.heart.isNotEmpty()) item("heart") {
        Panel("Heart rate") {
            Note("${day.heart.minOf { it.bpm }} to ${day.heart.maxOf { it.bpm }} bpm, ${day.heart.size} readings")
            Spacer(Modifier.height(8.dp))
            HeartChart(day.heart, day.date)
        }
    }
    item("disclaimer") { Note("For general wellness only. Not a medical device." +
        if (day.pressureAverage != null) " Blood pressure is the ring's estimate. Don't use it for health decisions." else "") }
}

@Composable
private fun Tiles(day: DaySummary) {
    val tiles = listOf(
        "Steps" to (day.steps?.let { "%,d".format(it) } ?: "–"),
        "Asleep" to (day.asleepMinutes?.let(::duration) ?: "–"),
        "Resting heart rate" to (day.restingBpm?.let { "$it bpm" } ?: "–"),
        "Blood oxygen" to (day.spo2Average?.let { "$it%" } ?: "–"),
        "HRV" to (day.hrvAverage?.let { "$it ms" } ?: "–"),
        "Breathing rate" to (day.breathsAverage?.let { "$it /min" } ?: "–"),
        "Blood pressure" to (day.pressureAverage?.let { (s, d) -> "$s/$d" } ?: "–"),
        "Distance" to (if (day.steps == null) "–" else "%.1f km".format(day.meters / 1000.0)),
    )
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        tiles.chunked(2).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                row.forEach { (name, value) ->
                    Card(colors = CardDefaults.cardColors(MaterialTheme.colorScheme.surfaceContainer), modifier = Modifier.weight(1f)) {
                        Column(Modifier.padding(16.dp)) {
                            Note(name)
                            Text(value, style = MaterialTheme.typography.headlineSmall)
                        }
                    }
                }
            }
        }
    }
}

private fun LazyListScope.trends(state: UiState, actions: Actions) {
    item("range") {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(7, 30).forEach { n -> FilterChip(state.trendDays == n, { actions.showTrend(n) }, label = { Text("$n days") }) }
        }
    }
    val days = state.trend
    if (days.isEmpty()) return
    item("steps") { Panel("Steps") {
        DayChart(days, "Steps", { it.steps }, { "%,d".format(it) }, fromZero = true, axisStep = 1000,
            axisFormat = { if (it == 0) "0" else "${it / 1000}k" })
    } }
    item("sleep") { Panel("Time asleep") {
        DayChart(days, "Time asleep", { it.asleepMinutes }, ::duration, fromZero = true, axisStep = 120, axisFormat = { "${it / 60}h" })
    } }
    item("resting") { Panel("Resting heart rate") {
        DayChart(days, "Resting heart rate", { it.restingBpm }, { "$it bpm" }, fromZero = false, axisStep = 5)
    } }
    item("oxygen") { Panel("Blood oxygen") {
        DayChart(days, "Blood oxygen", { it.spo2Average }, { "$it%" }, fromZero = false, axisStep = 2)
    } }
    item("table") { Panel("Daily values") {
        TableRow("Day", "Steps", "Asleep", "Resting", "SpO2", header = true)
        days.reversed().filter { !it.isEmpty }.forEach { d ->
            TableRow(shortDate(d.date), d.steps?.let { "%,d".format(it) } ?: "–", d.asleepMinutes?.let(::duration) ?: "–",
                d.restingBpm?.toString() ?: "–", d.spo2Average?.let { "$it%" } ?: "–")
        }
    } }
}

@Composable
private fun TableRow(vararg cells: String, header: Boolean = false) =
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        cells.forEach {
            Text(it, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
                color = if (header) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface)
        }
    }

private fun LazyListScope.ring(state: UiState, actions: Actions) {
    if (state.ring == null) {
        item("find") {
            Panel("Find your ring") {
                Note("Close Ringlo, Gadgetbridge and the Health Ring app first. A ring connects to one app at a time.")
                Button(actions.scan, Modifier.padding(top = 12.dp), enabled = !state.scanning && state.busy == null) {
                    Text(if (state.scanning) "Searching…" else "Search")
                }
            }
        }
        items(state.found, key = { it.address }) { f ->
            Card(
                onClick = { actions.pair(f) }, enabled = state.busy == null, modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(MaterialTheme.colorScheme.surfaceContainer),
            ) {
                Column(Modifier.padding(16.dp)) {
                    Text(f.name, style = MaterialTheme.typography.titleMedium)
                    Note(if (f.rssi > -65) "Very close" else if (f.rssi > -85) "Nearby" else "Far away")
                }
            }
        }
    } else {
        item("ring") {
            var confirm by remember { mutableStateOf(false) }
            Panel(state.ring.name) {
                Note(listOfNotNull(state.battery?.let { "Battery $it%" }, state.firmware?.let { "Firmware $it" }).joinToString("  ·  ").ifEmpty { "Sync to read the battery level" })
                Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(actions.sync, enabled = state.busy == null) { Text("Sync") }
                    TextButton({ confirm = true }, enabled = state.busy == null && state.clockTest == null) { Text("Remove ring") }
                }
            }
            if (confirm) Confirm("Remove this ring?", "Data already on this phone is kept.", "Remove", { confirm = false }, actions.forget)
        }
        item("auto") {
            Panel("Background sync") {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).padding(end = 12.dp)) {
                        Note("Syncs about once an hour while the ring is nearby. Android may delay it to save battery.")
                        if (state.autoSync) Note(when {
                            state.lastSync == null -> "Starts after your first sync."
                            state.autoTime == null -> "Hasn't run yet."
                            state.autoError == null -> "Last ran ${whenText(state.autoTime)}."
                            else -> "Last tried ${whenText(state.autoTime)}. ${state.autoError}"
                        })
                    }
                    Switch(state.autoSync, actions.setAutoSync)
                }
            }
        }
        if (state.newestReading != null && state.lastSync != null) item("clock") {
            Panel("Ring clock") { Note(clockCheck(state.newestReading, state.lastSync, ::clock)) }
        }
        if (state.lastSync != null) item("clocktest") { ClockTestPanel(state, actions) }
        item("measure") {
            Panel("Measure now") {
                if (state.liveLabel != null) {
                    val unit = if (state.liveLabel == "Heart rate") " bpm" else "%"
                    Note(state.liveLabel)
                    Text(state.liveValue?.let { "$it$unit" } ?: "–", style = MaterialTheme.typography.displaySmall)
                } else Note("Takes up to 45 seconds. These readings aren't saved.")
                Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton({ actions.measure(Commands.MEASURE_HEART) }, enabled = state.busy == null) { Text("Heart rate") }
                    OutlinedButton({ actions.measure(Commands.MEASURE_SPO2) }, enabled = state.busy == null) { Text("Blood oxygen") }
                }
            }
        }
    }
    item("health") {
        Panel("Health Connect") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).padding(end = 12.dp)) {
                    Note(if (state.healthAvailable) "Add steps, heart rate, blood oxygen, breathing rate, blood pressure and sleep after each sync."
                    else "Health Connect isn't available on this phone.")
                }
                Switch(state.healthEnabled, actions.setHealth, enabled = state.healthAvailable)
            }
            if (state.healthMore) {
                Spacer(Modifier.height(8.dp))
                Note("Breathing rate or blood pressure isn't allowed yet.")
                TextButton({ actions.setHealth(true) }) { Text("Choose what to allow") }
            }
        }
    }
    item("data") {
        var confirm by remember { mutableStateOf(false) }
        Panel("Your data") {
            Note("Everything stays on this phone. This app has no internet access.")
            TextButton(actions.shareCsv) { Text("Export as CSV") }
            TextButton({ confirm = true }) { Text("Delete data from this phone") }
        }
        if (confirm) Confirm("Delete all data?", "This removes everything synced to this phone. It doesn't erase the ring.", "Delete", { confirm = false }, actions.deleteData)
    }
    item("log") {
        Panel("Diagnostics") {
            Note("If something looks wrong, share the log of the last connection. It includes health readings.")
            TextButton(actions.shareLog) { Text("Share diagnostic log") }
        }
    }
}

@Composable
private fun ClockTestPanel(state: UiState, actions: Actions) = Panel("Clock test") {
    var ask by remember { mutableStateOf<ClockFormat?>(null) }
    if (state.clockTest != null) {
        Note("Testing option ${state.clockTest.option}. The ring's clock may be an hour ahead, and syncing is paused. " +
            "Keep the ring on, wait up to 30 minutes for a new reading, then check.")
        Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button({ actions.checkClock(false) }, enabled = state.busy == null) { Text("Check now") }
            TextButton({ actions.checkClock(true) }, enabled = state.busy == null) { Text("End test") }
        }
    } else {
        Note("Finds out how to set the ring's clock. Try option A first, and only try B if A doesn't work.")
        state.clockResult?.let { Text(it, Modifier.padding(top = 8.dp)) }
        Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ClockFormat.entries.forEach { f ->
                OutlinedButton({ ask = f }, enabled = state.busy == null) { Text("Test option ${f.option}") }
            }
        }
    }
    ask?.let { f ->
        Confirm("Test option ${f.option}?", "This syncs, moves the ring's clock an hour ahead, takes a heart rate reading, then sets the clock back. " +
            "Wear the ring and stay close for about 2 minutes. If it goes wrong, opening the Health Ring app should fix the clock.",
            "Start test", { ask = null }) { actions.testClock(f) }
    }
}

@Composable
private fun Confirm(title: String, text: String, action: String, close: () -> Unit, confirm: () -> Unit) = AlertDialog(
    onDismissRequest = close, title = { Text(title) }, text = { Text(text) },
    confirmButton = { TextButton({ close(); confirm() }) { Text(action) } },
    dismissButton = { TextButton(close) { Text("Cancel") } },
)
