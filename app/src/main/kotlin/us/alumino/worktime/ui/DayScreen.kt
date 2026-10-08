package us.alumino.worktime.ui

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
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import us.alumino.worktime.App
import us.alumino.worktime.data.ScanEvent
import us.alumino.worktime.schedule.SlotSchedule
import java.time.LocalDate
import java.time.ZoneId

/** One slot on the day: its rows (empty = expected workday slot with no data). */
private data class SlotGroup(val slotStartMs: Long, val events: List<ScanEvent>)

private data class DayStats(val firstMs: Long, val lastMs: Long, val matchedSlots: Int)

private const val SKIPPED_PREFIX = "skipped:"

/** "runnow" / "test" for manual rows, else null (prefix before ':' in [ScanEvent.source]). */
private fun manualPrefix(source: String): String? =
    listOf("runnow:", "test:").firstOrNull { source.startsWith(it) }?.removeSuffix(":")

private fun dayStats(events: List<ScanEvent>): DayStats? {
    val matched = events.filter { it.matched }
    if (matched.isEmpty()) return null
    return DayStats(
        firstMs = matched.minOf { it.scannedAtMs },
        lastMs = matched.maxOf { it.scannedAtMs },
        matchedSlots = matched.map { it.slotStartMs }.distinct().size,
    )
}

/**
 * Groups [events] by slot and, on a workday, adds empty groups for slots of the
 * currently selected [scanHours] that already started (before [nowMs]) but have
 * no rows at all.
 */
private fun slotGroups(
    localDate: String,
    events: List<ScanEvent>,
    nowMs: Long,
    scanHours: Set<Int>,
): List<SlotGroup> {
    val bySlot = events.groupBy { it.slotStartMs }
    val missing = runCatching { LocalDate.parse(localDate) }.getOrNull()
        ?.let { date ->
            val zone = ZoneId.systemDefault()
            SlotSchedule.slotStartsOn(date, zone, scanHours)
                .map { it.toInstant().toEpochMilli() }
                .filter { it < nowMs && it !in bySlot }
        }
        .orEmpty()
    return (bySlot.map { (start, rows) -> SlotGroup(start, rows) } + missing.map { SlotGroup(it, emptyList()) })
        .sortedBy { it.slotStartMs }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DayScreen(localDate: String, onBack: () -> Unit) {
    val dao = App.instance.db.scanEventDao()
    val events by remember(localDate) { dao.eventsForDate(localDate) }.collectAsState(initial = null)
    val prefs = App.instance.prefs
    val snapshot by remember { prefs.flow() }.collectAsState(initial = prefs.snapshot())

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(Format.day(localDate)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Text("←", style = MaterialTheme.typography.titleLarge)
                    }
                },
            )
        }
    ) { inner ->
        val rows = events
        // Re-evaluated whenever the events change (each new scan), which keeps "no data" gaps current.
        val nowMs = System.currentTimeMillis()
        val groups = remember(rows, snapshot.scanHours) {
            rows?.let { slotGroups(localDate, it, nowMs, snapshot.scanHours) }.orEmpty()
        }
        val stats = remember(rows) { rows?.let { dayStats(it) } }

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
            if (rows == null) return@LazyColumn
            if (rows.isEmpty()) {
                item(key = "empty") {
                    Text(
                        "No scan events for this day.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                return@LazyColumn
            }
            item(key = "header") { HeaderCard(stats) }
            items(groups, key = { it.slotStartMs }) { g -> SlotSection(g) }
        }
    }
}

@Composable
private fun HeaderCard(stats: DayStats?) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (stats == null) {
                Text(
                    "No matched scans.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("Duration", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                    Text(Format.duration(stats.lastMs - stats.firstMs), style = MaterialTheme.typography.titleSmall)
                }
                Text("First match: ${Format.hm(stats.firstMs)}", style = MaterialTheme.typography.bodyMedium)
                Text("Last match: ${Format.hm(stats.lastMs)}", style = MaterialTheme.typography.bodyMedium)
                Text("Matched slots: ${stats.matchedSlots}", style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

@Composable
private fun SlotSection(g: SlotGroup) {
    val dim = MaterialTheme.colorScheme.onSurfaceVariant
    val rows = g.events
    val skipped = rows.size == 1 && rows[0].source.startsWith(SKIPPED_PREFIX)
    val anyMatched = rows.any { it.matched }
    val bestRssi = rows.filter { it.matched }.mapNotNull { it.rssi }.maxOrNull()
    // Label manual runs ("runnow", "test") when every row in the slot shares that prefix.
    val manual = rows.map { manualPrefix(it.source) }.distinct().singleOrNull()

    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                Format.hm(g.slotStartMs) + (manual?.let { " · $it" } ?: ""),
                Modifier.weight(1f),
                style = MaterialTheme.typography.titleSmall,
                color = if (rows.isEmpty()) dim else MaterialTheme.colorScheme.onSurface,
            )
            when {
                rows.isEmpty() -> Text("no data", style = MaterialTheme.typography.bodyMedium, color = dim)
                skipped -> Text("skipped", style = MaterialTheme.typography.bodyMedium, color = dim)
                anyMatched -> Text(
                    "✓" + (bestRssi?.let { " " + Format.dbm(it) } ?: ""),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
                else -> Text(
                    "✗",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
        rows.forEach { e -> ScanLine(e) }
        HorizontalDivider(Modifier.padding(top = 8.dp))
    }
}

@Composable
private fun ScanLine(e: ScanEvent) {
    val dim = MaterialTheme.colorScheme.onSurfaceVariant
    Row(Modifier.fillMaxWidth().padding(start = 8.dp, top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            Format.signed(e.offsetMin).padStart(2) + "  " + Format.hms(e.scannedAtMs),
            fontFamily = FontFamily.Monospace,
            style = MaterialTheme.typography.bodySmall,
        )
        Spacer(Modifier.width(8.dp))
        Text(
            if (e.matched) "✓" else "✗",
            color = if (e.matched) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodySmall,
        )
        Spacer(Modifier.width(8.dp))
        Text(
            listOfNotNull(
                e.rssi?.let { Format.dbm(it) },
                e.source,
                "${e.resultCount} results",
            ).joinToString(" · "),
            Modifier.weight(1f),
            style = MaterialTheme.typography.bodySmall,
            color = dim,
        )
    }
}
