package us.alumino.worktime.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import us.alumino.worktime.App
import us.alumino.worktime.R
import us.alumino.worktime.data.LocationWithBssids
import us.alumino.worktime.data.Sightings
import us.alumino.worktime.scan.SlotScanService
import us.alumino.worktime.schedule.AlarmScheduler
import us.alumino.worktime.schedule.ScanPattern
import java.io.File
import java.time.Instant
import java.time.ZoneId

/** Slot coverage of the selected hours: "08:00–22:30", or several runs joined by ", ". */
private fun hoursSummary(hours: Set<Int>): String {
    val runs = mutableListOf<IntRange>()
    for (h in hours.sorted()) {
        val last = runs.lastOrNull()
        if (last != null && last.last == h - 1) runs[runs.lastIndex] = last.first..h else runs += h..h
    }
    return runs.joinToString(", ") { "%02d:00–%02d:30".format(it.first, it.last) }
}

/** Short explanation of a pattern preset (null = none). */
private fun patternDescription(p: ScanPattern): String? = when (p) {
    ScanPattern.AROUND -> "Around each half hour"
    ScanPattern.WIDE -> "Wider window around each half hour"
    ScanPattern.LEADING -> "Leading up to each half hour"
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    permissions: PermissionState,
    onPermissionsChanged: () -> Unit,
    onOpenLocations: () -> Unit,
    onOpenLog: () -> Unit,
    onBack: () -> Unit,
) {
    val ctx = LocalContext.current
    val prefs = App.instance.prefs
    val snapshot by remember { prefs.flow() }.collectAsState(initial = prefs.snapshot())
    val locations by remember { App.instance.locations.locations() }.collectAsState(initial = null)
    val reschedule = { AlarmScheduler.ensureNextAlarm(ctx) }

    val stats = remember { App.instance.db.dataStatsDao() }
    val eventStats by remember { stats.eventStats() }.collectAsState(initial = null)
    val sightingStats by remember { stats.sightingStats() }.collectAsState(initial = null)
    val locationStats by remember { stats.locationStats() }.collectAsState(initial = null)
    val aggregateStats by remember { stats.aggregateStats() }.collectAsState(initial = null)
    var dbBytes by remember { mutableStateOf<Long?>(null) }
    // Re-read on open and whenever the counts change (a few stat() calls).
    LaunchedEffect(eventStats, sightingStats, locationStats, aggregateStats) {
        dbBytes = withContext(Dispatchers.IO) { databaseBytes(ctx) }
    }

    var editingHours by rememberSaveable { mutableStateOf(false) }
    var editingPattern by rememberSaveable { mutableStateOf(false) }

    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Settings") },
                navigationIcon = { BackButton(onBack) },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { inner ->
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                top = inner.calculateTopPadding(),
                bottom = inner.calculateBottomPadding() + 16.dp,
            ),
        ) {
            // Missing required permissions silently break tracking: show them first.
            if (!permissions.allRequiredOk) permissionsSection(permissions, onPermissionsChanged)

            item(key = "tracking-header") { SectionHeader("Tracking") }
            item(key = "enabled") {
                SwitchItem(
                    icon = R.drawable.ic_wifi,
                    title = "Tracking",
                    summary = if (snapshot.enabled) "Scans Wi-Fi around each scheduled half hour"
                    else "Paused; no scans are scheduled",
                    checked = snapshot.enabled,
                    onChange = {
                        prefs.enabled = it
                        reschedule()
                    },
                )
            }
            item(key = "aggressive") {
                SwitchItem(
                    icon = R.drawable.ic_alarm,
                    title = "Aggressive wake",
                    summary = "Alarm-clock alarms keep scans on time in deep Doze " +
                        "(shows an alarm icon).",
                    checked = snapshot.aggressiveMode,
                    onChange = {
                        prefs.aggressiveMode = it
                        reschedule()
                    },
                )
            }

            item(key = "schedule-header") { SectionHeader("Schedule") }
            item(key = "hours") {
                NavItem(
                    icon = R.drawable.ic_schedule,
                    title = "Scan hours",
                    summary = if (snapshot.scanHours.isEmpty()) "None selected; nothing is scheduled"
                    else "Mon–Fri · " + hoursSummary(snapshot.scanHours),
                    error = snapshot.scanHours.isEmpty(),
                    onClick = { editingHours = true },
                )
            }
            item(key = "pattern") {
                NavItem(
                    icon = R.drawable.ic_timeline,
                    title = "Scan pattern",
                    summary = listOfNotNull(snapshot.scanPattern.label, patternDescription(snapshot.scanPattern))
                        .joinToString(" · "),
                    onClick = { editingPattern = true },
                )
            }

            item(key = "data-header") { SectionHeader("Locations & data") }
            item(key = "locations") {
                NavItem(
                    icon = R.drawable.ic_location,
                    title = "Locations",
                    summary = locationsSummary(locations, snapshot.targetCount),
                    error = snapshot.targetCount == 0,
                    onClick = onOpenLocations,
                )
            }
            item(key = "log") {
                NavItem(
                    icon = R.drawable.ic_list,
                    title = "Raw log",
                    summary = "Every scan event, newest first",
                    onClick = onOpenLog,
                )
            }
            item(key = "test") {
                ListItem(
                    headlineContent = { Text("Test scan") },
                    supportingContent = { Text("Scan once now and add a test row to the log") },
                    leadingContent = { RowIcon(R.drawable.ic_play) },
                    modifier = Modifier.clickable {
                        val started = SlotScanService.startTestScan(ctx)
                        scope.launch {
                            snackbar.currentSnackbarData?.dismiss()
                            snackbar.showSnackbar(
                                if (started) "Test scan started."
                                else "Can't scan: precise location or location services are off."
                            )
                        }
                    },
                )
            }

            item(key = "stored-header") { SectionHeader("Stored data") }
            item(key = "stored-events") {
                InfoItem(
                    icon = R.drawable.ic_list,
                    title = "Scan events",
                    summary = eventStats?.let {
                        "${it.count} events · matched ${it.matched}" + oldestSuffix(it.oldestMs)
                    },
                )
            }
            item(key = "stored-sightings") {
                InfoItem(
                    icon = R.drawable.ic_wifi,
                    title = "Sightings",
                    summary = sightingStats?.let {
                        "${it.count} rows" + oldestSuffix(it.oldestMs) + " · kept ${Sightings.WINDOW_DAYS} days"
                    },
                )
            }
            item(key = "stored-map") {
                InfoItem(
                    icon = R.drawable.ic_map,
                    title = "Map data",
                    summary = aggregateStats?.let {
                        "${it.nodes} access points · ${it.pairs} pairs" +
                            (it.sinceMs?.let { ms -> " · since ${Format.day(ms)}" } ?: "")
                    },
                )
            }
            item(key = "stored-size") {
                InfoItem(
                    icon = R.drawable.ic_database,
                    title = "Database size",
                    summary = dbBytes?.let { Format.bytes(it) },
                )
            }
            item(key = "stored-locations") {
                InfoItem(
                    icon = R.drawable.ic_location,
                    title = "Locations / BSSIDs",
                    summary = locationStats?.let {
                        (if (it.locations == 1) "1 location" else "${it.locations} locations") +
                            " · " + Format.bssids(it.bssids)
                    },
                )
            }

            if (permissions.allRequiredOk) permissionsSection(permissions, onPermissionsChanged)
        }
    }

    if (editingHours) {
        ScanHoursDialog(
            initial = snapshot.scanHours,
            onDismiss = { editingHours = false },
            onConfirm = {
                editingHours = false
                prefs.scanHours = it
                reschedule()
            },
        )
    }
    if (editingPattern) {
        ScanPatternDialog(
            selected = snapshot.scanPattern,
            onDismiss = { editingPattern = false },
            onSelect = {
                editingPattern = false
                prefs.scanPattern = it
                reschedule()
            },
        )
    }
}

private fun LazyListScope.permissionsSection(permissions: PermissionState, onChanged: () -> Unit) {
    item(key = "perms-header") { SectionHeader("Permissions") }
    item(key = "perms") { PermissionRows(permissions, onChanged) }
}

private fun locationsSummary(locations: List<LocationWithBssids>?, targetCount: Int): String = when {
    locations == null -> "\u00A0" // keeps the row height stable while loading
    locations.isEmpty() -> "None yet"
    targetCount == 0 -> "No location has a BSSID"
    else -> locations.joinToString(", ") { "${it.location.name} (${it.bssids.size})" }
}

/** " · oldest Tue, Oct 6 09:00", or "" when there is nothing stored. */
private fun oldestSuffix(oldestMs: Long?): String {
    if (oldestMs == null) return ""
    val date = Instant.ofEpochMilli(oldestMs).atZone(ZoneId.systemDefault()).toLocalDate().toString()
    return " · oldest ${Format.day(date)} ${Format.hm(oldestMs)}"
}

/** worktime.db plus its -wal / -shm files, in bytes (missing files count 0). */
private fun databaseBytes(ctx: android.content.Context): Long {
    val db = ctx.getDatabasePath("worktime.db")
    return listOf(db, File(db.path + "-wal"), File(db.path + "-shm")).sumOf { if (it.exists()) it.length() else 0L }
}

@Composable
private fun RowIcon(@DrawableRes icon: Int) {
    AppIcon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun SwitchItem(
    @DrawableRes icon: Int,
    title: String,
    summary: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = { Text(summary) },
        leadingContent = { RowIcon(icon) },
        trailingContent = { Switch(checked = checked, onCheckedChange = null) },
        modifier = Modifier.toggleable(checked, role = Role.Switch, onValueChange = onChange),
    )
}

@Composable
private fun NavItem(
    @DrawableRes icon: Int,
    title: String,
    summary: String,
    onClick: () -> Unit,
    error: Boolean = false,
) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = {
            Text(summary, color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
        },
        leadingContent = { RowIcon(icon) },
        modifier = Modifier.clickable(onClick = onClick),
    )
}

/** Read-only row; a null [summary] (still loading) keeps the row height stable. */
@Composable
private fun InfoItem(@DrawableRes icon: Int, title: String, summary: String?) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = { Text(summary ?: "\u00A0") },
        leadingContent = { RowIcon(icon) },
    )
}

/** Hour grid (H = slots H:00 and H:30); edits a copy that is applied on Save. */
@Composable
private fun ScanHoursDialog(initial: Set<Int>, onDismiss: () -> Unit, onConfirm: (Set<Int>) -> Unit) {
    var hours by rememberSaveable { mutableStateOf(initial.toList()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { AppIcon(R.drawable.ic_schedule, contentDescription = null) },
        title = { Text("Scan hours") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    "Each hour scans its :00 and :30 slots, Monday to Friday.",
                    Modifier.padding(bottom = 8.dp),
                    style = MaterialTheme.typography.bodyMedium,
                )
                for (row in (0..23).chunked(6)) {
                    Row(Modifier.fillMaxWidth()) {
                        for (hour in row) {
                            val checked = hour in hours
                            Column(
                                Modifier
                                    .weight(1f)
                                    .toggleable(checked, role = Role.Checkbox) {
                                        hours = if (it) hours + hour else hours - hour
                                    },
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Checkbox(checked = checked, onCheckedChange = null)
                                Text(
                                    "%02d".format(hour),
                                    Modifier.padding(top = 2.dp, bottom = 6.dp),
                                    style = MaterialTheme.typography.labelMedium,
                                )
                            }
                        }
                    }
                }
                if (hours.isEmpty()) {
                    Text(
                        "No hours selected; nothing will be scheduled.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = { onConfirm(hours.toSet()) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun ScanPatternDialog(selected: ScanPattern, onDismiss: () -> Unit, onSelect: (ScanPattern) -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { AppIcon(R.drawable.ic_timeline, contentDescription = null) },
        title = { Text("Scan pattern") },
        text = {
            Column(Modifier.selectableGroup()) {
                Text(
                    "Minutes relative to each slot at which a scan runs.",
                    Modifier.padding(bottom = 8.dp),
                    style = MaterialTheme.typography.bodyMedium,
                )
                for (pattern in ScanPattern.entries) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .selectable(selected = pattern == selected, role = Role.RadioButton) {
                                onSelect(pattern)
                            }
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = pattern == selected, onClick = null)
                        Spacer(Modifier.width(16.dp))
                        Column {
                            Text(pattern.label, style = MaterialTheme.typography.bodyLarge)
                            patternDescription(pattern)?.let {
                                Text(
                                    it,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}
