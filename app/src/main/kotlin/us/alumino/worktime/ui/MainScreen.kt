package us.alumino.worktime.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import us.alumino.worktime.App
import us.alumino.worktime.R
import us.alumino.worktime.data.DayLocationSummary
import us.alumino.worktime.scan.SlotScanService
import us.alumino.worktime.schedule.AlarmScheduler
import us.alumino.worktime.schedule.WorkHours
import java.time.LocalDate

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(
    permissions: PermissionState,
    refreshKey: Int,
    onOpenSettings: () -> Unit,
    onOpenLocations: () -> Unit,
    onOpenMap: () -> Unit,
    onOpenDay: (String) -> Unit,
) {
    val ctx = LocalContext.current
    val prefs = App.instance.prefs
    val dao = App.instance.db.scanEventDao()
    val snapshot by remember { prefs.flow() }.collectAsState(initial = prefs.snapshot())
    val summaries by remember { dao.daySummaries() }.collectAsState(initial = null)
    // Re-read on resume so the screen rolls over at midnight.
    val today = remember(refreshKey) { LocalDate.now().toString() }
    // One entry per day (newest first, as the query orders it), lines in location sort order.
    val days = remember(summaries) { summaries.orEmpty().groupBy { it.localDate } }
    val history = remember(days, today) { days.filterKeys { it != today }.toList() }

    var nextAlarm by remember { mutableStateOf(AlarmScheduler.nextScheduled(ctx)) }
    LaunchedEffect(snapshot, refreshKey) {
        // Re-poll periodically: the service reschedules after each slot run.
        while (true) {
            nextAlarm = AlarmScheduler.nextScheduled(ctx)
            delay(30_000)
        }
    }

    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val runNow = {
        val started = SlotScanService.startRunNow(ctx)
        scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            snackbar.showSnackbar(
                if (started) "Slot run started; results appear in about a minute."
                else "Can't scan: precise location or location services are off."
            )
        }
        Unit
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("WorkTime") },
                actions = {
                    IconButton(onClick = onOpenMap) {
                        AppIcon(R.drawable.ic_map, contentDescription = "BSSID map")
                    }
                    IconButton(onClick = onOpenSettings) {
                        AppIcon(R.drawable.ic_settings, contentDescription = "Settings")
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { inner ->
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = inner.calculateTopPadding() + 8.dp,
                bottom = inner.calculateBottomPadding() + 24.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (!permissions.allRequiredOk) {
                item(key = "warn-perms") {
                    WarningCard(
                        title = "Setup incomplete",
                        body = "Scans can't run until location access is set up.",
                        onClick = onOpenSettings,
                    )
                }
            }
            if (snapshot.targetCount == 0) {
                item(key = "warn-targets") {
                    WarningCard(
                        title = "No access points",
                        body = "Add a BSSID to a location so scans have something to match.",
                        onClick = onOpenLocations,
                    )
                }
            }
            if (snapshot.enabled && snapshot.scanHours.isEmpty()) {
                item(key = "warn-hours") {
                    WarningCard(
                        title = "No scan hours",
                        body = "Nothing is scheduled. Pick scan hours in Settings.",
                        onClick = onOpenSettings,
                    )
                }
            }
            item(key = "today") {
                TodayCard(
                    lines = days[today].orEmpty(),
                    loaded = summaries != null,
                    enabled = snapshot.enabled,
                    nextAlarm = nextAlarm,
                    onClick = { onOpenDay(today) },
                    onRunNow = runNow,
                )
            }
            item(key = "history-header") {
                Text(
                    "History",
                    Modifier.padding(start = 4.dp, top = 12.dp),
                    style = MaterialTheme.typography.titleMedium,
                )
            }
            if (summaries != null && history.isEmpty()) {
                item(key = "history-empty") {
                    EmptyState(
                        R.drawable.ic_calendar,
                        title = "No history yet",
                        body = "Each day with matched scans gets a card here.",
                    )
                }
            } else {
                items(history, key = { it.first }) { (date, lines) ->
                    DayCard(date, lines, onClick = { onOpenDay(date) })
                }
            }
        }
    }
}

@Composable
private fun WarningCard(title: String, body: String, onClick: () -> Unit) {
    Card(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.errorContainer,
            contentColor = MaterialTheme.colorScheme.onErrorContainer,
        ),
    ) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            AppIcon(R.drawable.ic_warning, contentDescription = null)
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                Text(body, style = MaterialTheme.typography.bodyMedium)
            }
            Spacer(Modifier.width(8.dp))
            AppIcon(R.drawable.ic_chevron_right, contentDescription = null)
        }
    }
}

/** Rounded span incl. break, in ms (see [WorkHours]). */
private fun DayLocationSummary.spanMs(): Long = WorkHours.spanMs(firstNominalMs, lastNominalMs)

/**
 * Rounded start – end, e.g. "09:30 – 19:00". When rounding leaves no span (a
 * single match at 09:01 would read "09:30 – 09:00"), shows the nominal times.
 */
private fun DayLocationSummary.workRange(): String =
    if (spanMs() > 0) Format.range(WorkHours.startOf(firstNominalMs), WorkHours.endOf(lastNominalMs))
    else Format.range(firstNominalMs, lastNominalMs)

/** Today at a glance: time per location, tracking status, and "Run now". */
@Composable
private fun TodayCard(
    lines: List<DayLocationSummary>,
    loaded: Boolean,
    enabled: Boolean,
    nextAlarm: Long?,
    onClick: () -> Unit,
    onRunNow: () -> Unit,
) {
    val dim = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.7f)
    Card(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
    ) {
        Column(Modifier.padding(20.dp)) {
            Text("Today", style = MaterialTheme.typography.labelLarge, color = dim)
            val first = lines.firstOrNull()
            if (!loaded) {
                // Same height as the duration line, so the card doesn't jump once data arrives.
                Text("", style = MaterialTheme.typography.displaySmall)
            } else if (first == null) {
                Text(
                    "No time logged yet",
                    Modifier.padding(top = 4.dp),
                    style = MaterialTheme.typography.headlineSmall,
                )
            } else {
                Text(
                    Format.worked(first.spanMs()),
                    style = MaterialTheme.typography.displaySmall,
                )
                ChipLine(first, first.workRange())
                for (l in lines.drop(1)) {
                    ChipLine(l, "${Format.worked(l.spanMs())} · ${l.workRange()}", Modifier.padding(top = 4.dp))
                }
            }
            HorizontalDivider(
                Modifier.padding(vertical = 16.dp),
                color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.12f),
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusLine(
                    icon = if (enabled) R.drawable.ic_schedule else R.drawable.ic_pause,
                    text = when {
                        !enabled -> "Tracking paused"
                        nextAlarm == null -> "No scan scheduled"
                        else -> "Next scan ${Format.next(nextAlarm)}"
                    },
                    color = if (enabled && nextAlarm != null) Color.Unspecified else dim,
                    modifier = Modifier.weight(1f),
                )
                FilledTonalButton(
                    onClick = onRunNow,
                    contentPadding = ButtonDefaults.ButtonWithIconContentPadding,
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = MaterialTheme.colorScheme.surface,
                        contentColor = MaterialTheme.colorScheme.primary,
                    ),
                ) {
                    AppIcon(R.drawable.ic_play, contentDescription = null, size = ButtonDefaults.IconSize)
                    Spacer(Modifier.size(ButtonDefaults.IconSpacing))
                    Text("Run now")
                }
            }
        }
    }
}

/** Location chip followed by [text], e.g. "(●Work) 09:30 – 19:00". */
@Composable
private fun ChipLine(l: DayLocationSummary, text: String, modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        LocationChip(l.name, l.color, l.icon)
        Spacer(Modifier.width(8.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun StatusLine(@DrawableRes icon: Int, text: String, color: Color, modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        AppIcon(icon, contentDescription = null, size = 18.dp)
        Spacer(Modifier.width(8.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, color = color)
    }
}

@Composable
private fun DayCard(localDate: String, lines: List<DayLocationSummary>, onClick: () -> Unit) {
    val dim = MaterialTheme.colorScheme.onSurfaceVariant
    Card(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(Format.day(localDate), style = MaterialTheme.typography.titleMedium)
            for (l in lines) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        LocationChip(l.name, l.color, l.icon)
                        Text(
                            l.workRange(),
                            style = MaterialTheme.typography.bodySmall,
                            color = dim,
                        )
                    }
                    Text(
                        Format.worked(l.spanMs()),
                        Modifier.padding(start = 8.dp),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }
    }
}
