package us.alumino.worktime.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import us.alumino.worktime.App
import us.alumino.worktime.Prefs
import us.alumino.worktime.data.DayLocationSummary
import us.alumino.worktime.data.LocationWithBssids
import us.alumino.worktime.schedule.AlarmScheduler
import us.alumino.worktime.scan.SlotScanService

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(
    permissions: PermissionState,
    refreshKey: Int,
    onPermissionsChanged: () -> Unit,
    onNavigate: (Screen) -> Unit,
    onOpenDay: (String) -> Unit,
) {
    val ctx = LocalContext.current
    val prefs = App.instance.prefs
    val dao = App.instance.db.scanEventDao()
    val snapshot by remember { prefs.flow() }.collectAsState(initial = prefs.snapshot())
    val summaries by remember { dao.daySummaries() }.collectAsState(initial = emptyList())
    val locations by remember { App.instance.locations.locations() }.collectAsState(initial = emptyList())
    // One entry per day (newest first, as the query orders it), lines in location sort order.
    val days = remember(summaries) { summaries.groupBy { it.localDate }.toList() }

    // Bumped after we (re)schedule so the "Next scan" line re-reads immediately.
    var scheduleTick by remember { mutableIntStateOf(0) }
    var nextAlarm by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(snapshot, scheduleTick, refreshKey) {
        // Re-poll periodically: the service reschedules after each slot run.
        while (true) {
            nextAlarm = AlarmScheduler.nextScheduled(ctx)
            delay(30_000)
        }
    }
    val reschedule = {
        AlarmScheduler.ensureNextAlarm(ctx)
        scheduleTick++
    }

    Scaffold(topBar = { TopAppBar(title = { Text("WorkTime") }) }) { inner ->
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = inner.calculateTopPadding() + 8.dp,
                bottom = inner.calculateBottomPadding() + 16.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "status") {
                StatusCard(
                    snapshot = snapshot,
                    locations = locations,
                    nextAlarm = nextAlarm,
                    onEnabledChange = {
                        prefs.enabled = it
                        reschedule()
                    },
                    onAggressiveChange = {
                        prefs.aggressiveMode = it
                        reschedule()
                    },
                )
            }
            item(key = "perms") {
                PermissionsCard(permissions, onChanged = onPermissionsChanged)
            }
            item(key = "buttons") {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilledTonalButton(onClick = { onNavigate(Screen.LOCATIONS) }) { Text("Locations") }
                    FilledTonalButton(onClick = { SlotScanService.startTestScan(ctx) }) { Text("Test scan") }
                    FilledTonalButton(onClick = { SlotScanService.startRunNow(ctx) }) { Text("Run slot now") }
                    FilledTonalButton(onClick = { onNavigate(Screen.LOG) }) { Text("Raw log") }
                }
            }
            item(key = "days-header") {
                Text("Days", style = MaterialTheme.typography.titleMedium)
            }
            if (days.isEmpty()) {
                item(key = "days-empty") {
                    Text(
                        "No matched scans yet.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                items(days, key = { it.first }) { (date, lines) ->
                    DayCard(date, lines, onClick = { onOpenDay(date) })
                }
            }
        }
    }
}

@Composable
private fun StatusCard(
    snapshot: Prefs.Snapshot,
    locations: List<LocationWithBssids>,
    nextAlarm: Long?,
    onEnabledChange: (Boolean) -> Unit,
    onAggressiveChange: (Boolean) -> Unit,
) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            SwitchRow("Tracking enabled", snapshot.enabled, onEnabledChange)
            if (snapshot.targetCount == 0) {
                Text(
                    "⚠ No location has a BSSID",
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodyMedium,
                )
            } else {
                Text(
                    "Locations: " + locations.joinToString(", ") { "${it.location.name} (${it.bssids.size})" },
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            Text("Next scan: ${Format.next(nextAlarm)}", style = MaterialTheme.typography.bodyMedium)
            SwitchRow("Aggressive wake (alarm-clock mode)", snapshot.aggressiveMode, onAggressiveChange)
        }
    }
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        Spacer(Modifier.width(8.dp))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun DayCard(localDate: String, lines: List<DayLocationSummary>, onClick: () -> Unit) {
    val dim = MaterialTheme.colorScheme.onSurfaceVariant
    Card(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(Format.day(localDate), style = MaterialTheme.typography.titleSmall)
            for (l in lines) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(l.name, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    Text(
                        Format.range(l.firstMs, l.lastMs),
                        Modifier.padding(start = 8.dp),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        Format.duration(l.lastMs - l.firstMs),
                        Modifier.width(64.dp).padding(start = 8.dp),
                        style = MaterialTheme.typography.bodyMedium,
                        textAlign = TextAlign.End,
                    )
                    Text(
                        Format.slots(l.slotCount),
                        Modifier.width(72.dp).padding(start = 8.dp),
                        style = MaterialTheme.typography.bodyMedium,
                        color = dim,
                        textAlign = TextAlign.End,
                    )
                }
            }
        }
    }
}
