package com.ringconnect.app.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.ringconnect.app.R
import com.ringconnect.app.RingColor
import com.ringconnect.app.UiState
import com.ringconnect.app.ble.FoundRing
import com.ringconnect.app.data.*
import com.ringconnect.app.health.HealthPoint
import com.ringconnect.app.protocol.*
import java.time.*

class Actions(
    val scan: () -> Unit = {}, val pair: (FoundRing) -> Unit = {}, val sync: () -> Unit = {},
    val measure: (Int) -> Unit = {}, val stop: () -> Unit = {}, val showDate: (LocalDate) -> Unit = {},
    val showTrend: (Int) -> Unit = {}, val forget: () -> Unit = {}, val deleteData: () -> Unit = {},
    val setHealth: (Boolean) -> Unit = {}, val shareCsv: () -> Unit = {}, val shareLog: (Boolean) -> Unit = {},
    val dismissMessage: () -> Unit = {}, val setAutoSync: (Boolean) -> Unit = {},
    val setClock: () -> Unit = {}, val setColor: (RingColor) -> Unit = {},
    val setHealthPoint: (HealthPoint, Boolean) -> Unit = { _, _ -> }, val askHealthMissing: () -> Unit = {},
    val openHealth: () -> Unit = {}, val openIssues: () -> Unit = {},
)

enum class Tab(val title: String, val icon: Int, val size: Int = 24) {
    DAY("Day", R.drawable.ic_day), TRENDS("Trends", R.drawable.ic_trends), RING("Ring", R.drawable.ic_ring_tab, 30)
}

const val ISSUES_URL = "https://github.com/marcuspee/ring-connect/issues"

private val light = lightColorScheme(
    primary = Color(0xFF1B64BE), background = Color(0xFFE8ECF2), surface = Color(0xFFE8ECF2), surfaceContainer = Color.White,
    onSurface = Color(0xFF191919), onSurfaceVariant = Color(0xFF5A5F66), secondaryContainer = Color(0xFFCCE3FD),
    outlineVariant = Color(0xFFD5DAE2),
)

/** Near black with a deep purple tint, and cyan for anything you can tap. */
private val dark = darkColorScheme(
    primary = Color(0xFF6CCFDD), onPrimary = Color(0xFF05191D), background = Color(0xFF0A0812), surface = Color(0xFF0A0812), surfaceContainer = Color(0xFF191526),
    surfaceContainerHigh = Color(0xFF221D33), surfaceContainerHighest = Color(0xFF2B2540),
    onSurface = Color(0xFFEEECF4), onSurfaceVariant = Color(0xFFA29DB3), secondaryContainer = Color(0xFF12454F), onSecondaryContainer = Color(0xFFC9F1F7),
    outline = Color(0xFF6F6985), outlineVariant = Color(0xFF332D47),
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
                // Its own tint and rounded top, so it doesn't look like another tile.
                val night = isSystemInDarkTheme()
                NavigationBar(
                    Modifier.clip(RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)),
                    containerColor = if (night) Color(0xFF0D272E) else Color(0xFFCBD9EC),
                ) {
                    Tab.entries.forEach { t ->
                        NavigationBarItem(tab == t, { tab = t }, icon = {
                            // One height for every tab, so the labels line up.
                            Box(Modifier.height(30.dp), Alignment.Center) { Icon(painterResource(t.icon), null, Modifier.size(t.size.dp)) }
                        }, label = { Text(t.title) }, colors = NavigationBarItemDefaults.colors(
                            indicatorColor = if (night) Color(0xFF1B5662) else Color.White,
                            selectedTextColor = MaterialTheme.colorScheme.onSurface,
                            unselectedIconColor = if (night) Color(0xFFA5BCC2) else Color(0xFF46505E),
                            unselectedTextColor = if (night) Color(0xFFA5BCC2) else Color(0xFF46505E),
                        ))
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
                RingImage(state.color)
                Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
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
        "Distance" to (if (day.steps == null) "–" else "%.1f km".format(day.meters / 1000.0)),
        "Active calories" to (if (day.steps == null) "–" else "%,d kcal".format(day.kcal)),
        "Asleep" to (day.asleepMinutes?.let(::duration) ?: "–"),
        "Resting heart rate" to (day.restingBpm?.let { "$it bpm" } ?: "–"),
        "Blood oxygen" to (day.spo2Average?.let { "$it%" } ?: "–"),
        "HRV" to (day.hrvAverage?.let { "$it ms" } ?: "–"),
        "Breathing rate" to (day.breathsAverage?.let { "$it /min" } ?: "–"),
        "Blood pressure" to (day.pressureAverage?.let { (s, d) -> "$s/$d" } ?: "–"),
    )
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // Steps gets the full width, and the rest go in pairs.
        (listOf(tiles.take(1)) + tiles.drop(1).chunked(2)).forEach { row ->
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
                Note("Close any other app that uses your ring first, including the one it came with. A ring connects to one app at a time.")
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
        item("ring") { RingPanel(state, actions) }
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
    item("health") { HealthPanel(state, actions) }
    item("data") {
        var confirm by remember { mutableStateOf(false) }
        Panel("Your data") {
            Note("Everything stays on this phone. This app has no internet access.")
            TextButton(actions.shareCsv) { Text("Export as CSV") }
            TextButton({ confirm = true }) { Text("Delete data from this phone") }
        }
        if (confirm) Confirm("Delete all data?", "This removes every reading, export and log saved in this app. The ring isn't erased, so the next sync brings back what it still holds. Data in Health Connect stays there.", "Delete", { confirm = false }, actions.deleteData)
    }
    item("log") {
        Panel("Diagnostics") {
            Note("Something not working? Report it on this app's GitHub page and attach a log.")
            Heading("What's collected")
            Note("The Bluetooth messages between this phone and your ring, including the readings the ring sends. Also its battery level and firmware, how many records were saved, any errors, and your phone model and Android version.")
            Note("The log is kept only while the app is running, and nothing is sent unless you share it.")
            Heading("Where to send it")
            Note("${ISSUES_URL.removePrefix("https://")}\nAnyone can read what's posted there, so use the log without readings.")
            TextButton({ actions.shareLog(false) }) { Text("Share log without readings") }
            TextButton(actions.openIssues) { Text("Open GitHub") }
            TextButton({ actions.shareLog(true) }) { Text("Share full log (private)") }
        }
    }
}

@Composable
private fun Heading(text: String) = Text(text, Modifier.padding(top = 12.dp, bottom = 2.dp), style = MaterialTheme.typography.titleSmall)

@Composable
private fun OpenIcon() = Icon(painterResource(R.drawable.ic_open), null, tint = MaterialTheme.colorScheme.primary)

/** A tile over the screen. It repeats progress and messages, because the ones on the screen are covered. */
@Composable
private fun Popup(title: String, state: UiState, close: () -> Unit, content: @Composable ColumnScope.() -> Unit) =
    Dialog(close, DialogProperties(usePlatformDefaultWidth = false)) {
        Card(
            Modifier.padding(horizontal = 16.dp, vertical = 32.dp).widthIn(max = 480.dp).fillMaxWidth(), shape = RoundedCornerShape(24.dp),
            colors = CardDefaults.cardColors(MaterialTheme.colorScheme.surfaceContainer),
        ) {
            Column(Modifier.padding(20.dp)) {
                Text(title, style = MaterialTheme.typography.titleLarge)
                Column(Modifier.weight(1f, fill = false).padding(top = 12.dp).verticalScroll(rememberScrollState()), content = content)
                (state.busy ?: state.message)?.let {
                    Divided()
                    Text(it, style = MaterialTheme.typography.bodyMedium)
                }
                TextButton(close, Modifier.align(Alignment.End).padding(top = 4.dp)) { Text("Done") }
            }
        }
    }

@Composable
private fun Divided() = HorizontalDivider(Modifier.padding(vertical = 12.dp), color = MaterialTheme.colorScheme.outlineVariant)

/** A row that switches as a whole, so it's easy to hit. */
@Composable
private fun SwitchRow(on: Boolean, set: (Boolean) -> Unit, enabled: Boolean = true, content: @Composable ColumnScope.() -> Unit) = Row(
    Modifier.fillMaxWidth().toggleable(on, enabled = enabled, role = Role.Switch, onValueChange = set).padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically,
) {
    Column(Modifier.weight(1f).padding(end = 12.dp), content = content)
    Switch(on, null, enabled = enabled)
}

@Composable
private fun RingPanel(state: UiState, actions: Actions) {
    var open by rememberSaveable { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    Panel {
        Column(Modifier.clickable(onClickLabel = "Open ring settings") { open = true }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                RingImage(state.color)
                Column(Modifier.padding(start = 12.dp)) {
                    Text(state.ring!!.name, style = MaterialTheme.typography.titleMedium)
                    Note(listOfNotNull(state.battery?.let { "Battery $it%" }, state.firmware?.let { "Firmware $it" }).joinToString("  ·  ").ifEmpty { "Sync to read the battery level" })
                }
            }
            Row(Modifier.padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(actions.sync, enabled = state.busy == null) { Text("Sync") }
                Spacer(Modifier.weight(1f))
                Text("Ring settings", Modifier.padding(end = 4.dp), color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
                OpenIcon()
            }
        }
    }
    if (open) Popup("Ring settings", state, { open = false }) {
        Text("Ring color", style = MaterialTheme.typography.titleSmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            RingColor.entries.forEach { c -> FilterChip(state.color == c, { actions.setColor(c) }, label = { Text(c.label) }) }
        }
        Divided()
        Text("Ring clock", style = MaterialTheme.typography.titleSmall)
        Note("Your readings are saved with the ring's own time. Set the clock if it drifts, after the battery runs flat, or after travel or a daylight saving change.")
        Spacer(Modifier.height(8.dp))
        Note(clockNote(state))
        OutlinedButton(actions.setClock, Modifier.padding(top = 8.dp), enabled = state.busy == null) { Text("Set ring clock") }
        Divided()
        SwitchRow(state.autoSync, actions.setAutoSync) {
            Text("Background sync", style = MaterialTheme.typography.titleSmall)
            Note("Syncs about once an hour while the ring is nearby. Android may delay it to save battery.")
            if (state.autoSync) Note(when {
                state.lastSync == null -> "Starts after your first sync."
                state.autoTime == null -> "Hasn't run yet."
                state.autoError == null -> "Last ran ${whenText(state.autoTime)}."
                else -> "Last tried ${whenText(state.autoTime)}. ${state.autoError}"
            })
        }
        Divided()
        TextButton({ confirm = true }, enabled = state.busy == null) { Text("Remove ring") }
    }
    if (confirm) Confirm("Remove this ring?", "Data already on this phone is kept.", "Remove", { confirm = false }, actions.forget)
}

@Composable
private fun HealthPanel(state: UiState, actions: Actions) = Panel("Health Connect") {
    if (!state.healthAvailable) {
        Note("Health Connect isn't available on this phone.")
        return@Panel
    }
    var open by rememberSaveable { mutableStateOf(false) }
    val chosen = HealthPoint.entries - state.healthOff
    val sent = if (state.healthEnabled) chosen.filter { it in state.healthAllowed } else emptyList()
    val missing = if (state.healthEnabled) chosen - sent.toSet() else emptyList()
    SwitchRow(state.healthEnabled, actions.setHealth) { Note("Adds your ring's data to Health Connect after each sync.") }
    Row(
        Modifier.fillMaxWidth().clickable(onClickLabel = "Open the list of data") { open = true }.padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text("Review data sent", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
            Note(when {
                !state.healthEnabled -> "Nothing is being sent"
                missing.isEmpty() -> "Sending ${sent.size} of ${HealthPoint.entries.size}"
                else -> "Sending ${sent.size} of ${HealthPoint.entries.size}. ${missing.size} not allowed yet"
            })
        }
        OpenIcon()
    }
    if (open) Popup("Data sent to Health Connect", state, { open = false }) {
        if (missing.isNotEmpty()) {
            Note("Not allowed in Health Connect yet: ${missing.joinToString { it.label.lowercase() }}.")
            Button(actions.askHealthMissing, Modifier.padding(vertical = 8.dp)) { Text("Allow the rest") }
        }
        HealthPoint.entries.forEach { p ->
            // While Health Connect is off, the switches show what will be sent once it's on.
            val on = if (state.healthEnabled) p in sent else p in chosen
            SwitchRow(on, { actions.setHealthPoint(p, it) }) {
                Text(p.label)
                p.note?.let { Note(it) }
            }
        }
        Note("Turning something off stops new data. What's already in Health Connect stays until you delete it there.")
        TextButton(actions.openHealth) { Text("Open Health Connect") }
    }
}

/** The picture of the ring, in the color chosen on the Ring tab. */
@Composable
private fun RingImage(color: RingColor) = Image(
    painterResource(if (color == RingColor.SILVER) R.drawable.ring_silver else R.drawable.ring_black),
    contentDescription = "${color.label} ring", Modifier.size(72.dp),
)

/** The ring only shows its clock through new readings, so there's nothing to check just after setting it. */
private fun clockNote(state: UiState): String {
    val set = state.clockSet
    val synced = state.lastSync
    return when {
        set != null && (synced == null || synced < set + 35 * 60) -> "Set to this phone's time ${whenText(set)}. Sync again after about 35 minutes to check it."
        state.newestReading != null && synced != null -> clockCheck(state.newestReading, synced, ::clock)
        else -> "Sync to check the ring's clock."
    }
}

@Composable
private fun Confirm(title: String, text: String, action: String, close: () -> Unit, confirm: () -> Unit) = AlertDialog(
    onDismissRequest = close, title = { Text(title) }, text = { Text(text) },
    confirmButton = { TextButton({ close(); confirm() }) { Text(action) } },
    dismissButton = { TextButton(close) { Text("Cancel") } },
)
