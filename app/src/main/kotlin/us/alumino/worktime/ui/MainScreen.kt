package us.alumino.worktime.ui

import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import us.alumino.worktime.App
import us.alumino.worktime.Prefs
import us.alumino.worktime.data.DaySummary
import us.alumino.worktime.schedule.AlarmScheduler
import us.alumino.worktime.schedule.ScanPattern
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
    val days by remember { dao.daySummaries() }.collectAsState(initial = emptyList())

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
            item(key = "schedule") {
                ScheduleCard(
                    snapshot = snapshot,
                    onHourChange = { hour, checked ->
                        prefs.scanHours = if (checked) prefs.scanHours + hour else prefs.scanHours - hour
                        reschedule()
                    },
                    onPatternChange = {
                        prefs.scanPattern = it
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
                    FilledTonalButton(onClick = { onNavigate(Screen.PICKER) }) { Text("Pick BSSIDs") }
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
                items(days, key = { it.localDate }) { day -> DayRow(day, onClick = { onOpenDay(day.localDate) }) }
            }
        }
    }
}

@Composable
private fun StatusCard(
    snapshot: Prefs.Snapshot,
    nextAlarm: Long?,
    onEnabledChange: (Boolean) -> Unit,
    onAggressiveChange: (Boolean) -> Unit,
) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            SwitchRow("Tracking enabled", snapshot.enabled, onEnabledChange)
            if (snapshot.bssids.isEmpty()) {
                Text(
                    "⚠ No BSSID designated",
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodyMedium,
                )
            } else {
                Text("BSSIDs: ${snapshot.bssids.size} designated", style = MaterialTheme.typography.bodyMedium)
            }
            Text(
                "Min signal: " + (snapshot.minRssi?.let { Format.dbm(it) } ?: "off"),
                style = MaterialTheme.typography.bodyMedium,
            )
            Text("Next scan: ${Format.next(nextAlarm)}", style = MaterialTheme.typography.bodyMedium)
            SwitchRow("Aggressive wake (alarm-clock mode)", snapshot.aggressiveMode, onAggressiveChange)
        }
    }
}

/** Scan hours (one checkbox per hour; H = slots H:00 and H:30) and scan pattern. */
@Composable
private fun ScheduleCard(
    snapshot: Prefs.Snapshot,
    onHourChange: (Int, Boolean) -> Unit,
    onPatternChange: (ScanPattern) -> Unit,
) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Scan hours (Mon–Fri, :00 and :30)", style = MaterialTheme.typography.titleSmall)
            if (snapshot.scanHours.isEmpty()) {
                Text(
                    "⚠ No hours selected; nothing is scheduled",
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            for (row in (0..23).chunked(6)) {
                Row(Modifier.fillMaxWidth()) {
                    for (hour in row) {
                        val checked = hour in snapshot.scanHours
                        Column(
                            Modifier
                                .weight(1f)
                                .toggleable(checked, role = Role.Checkbox) { onHourChange(hour, it) },
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Checkbox(checked = checked, onCheckedChange = null)
                            Text("%02d".format(hour), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
            Text("Scan pattern", style = MaterialTheme.typography.titleSmall)
            Column(Modifier.selectableGroup()) {
                for (pattern in ScanPattern.entries) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .selectable(
                                selected = pattern == snapshot.scanPattern,
                                role = Role.RadioButton,
                            ) { onPatternChange(pattern) }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = pattern == snapshot.scanPattern, onClick = null)
                        Spacer(Modifier.width(8.dp))
                        Text(pattern.label, style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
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
private fun DayRow(day: DaySummary, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().clickable(onClick = onClick)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(Format.day(day.localDate), Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            Text(Format.duration(day.lastMs - day.firstMs), style = MaterialTheme.typography.titleSmall)
        }
        Row(Modifier.fillMaxWidth()) {
            Text(
                "First ${Format.hm(day.firstMs)} · Last ${Format.hm(day.lastMs)}",
                Modifier.weight(1f),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                "${day.matchedCount} slots",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        HorizontalDivider(Modifier.padding(top = 8.dp))
    }
}
