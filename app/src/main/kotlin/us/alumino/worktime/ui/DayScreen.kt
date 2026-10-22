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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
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
import us.alumino.worktime.R
import us.alumino.worktime.data.EventWithMatches
import us.alumino.worktime.data.Location
import us.alumino.worktime.data.LocationWithBssids
import us.alumino.worktime.data.ScanEvent
import us.alumino.worktime.data.ScanMatch
import us.alumino.worktime.schedule.SlotSchedule
import us.alumino.worktime.schedule.WorkHours
import java.time.LocalDate
import java.time.ZoneId

/** One slot on the day: its rows (empty = expected workday slot with no data). */
private data class SlotGroup(val slotStartMs: Long, val events: List<EventWithMatches>)

/** One location's matches on the day; first/last are nominal scan times (see [WorkHours]). */
private data class LocationStats(
    val locationId: Long,
    val location: Location,
    val firstNominalMs: Long,
    val lastNominalMs: Long,
    val matchedSlots: Int,
)

/** Location id -> location (for its chip) and sort position, from the locations flow. */
private class Names(locations: List<LocationWithBssids>) {
    private val byId = locations.associate { it.location.id to it.location }

    /** The location, or an unstyled "#id" stand-in while the flow catches up. */
    fun location(id: Long): Location = byId[id] ?: Location(id, "#$id", null, Int.MAX_VALUE)

    fun order(id: Long): Int = byId[id]?.sortOrder ?: Int.MAX_VALUE

    /** Whether hours here count; unknown ids count until the flow catches up. */
    fun tracked(id: Long): Boolean = byId[id]?.tracked ?: true

    /** Matches in location sort order. */
    fun sorted(matches: List<ScanMatch>): List<ScanMatch> =
        matches.sortedWith(compareBy({ order(it.locationId) }, { it.locationId }))
}

private const val SKIPPED_PREFIX = "skipped:"

/** "runnow" / "test" for manual rows, else null (prefix before ':' in [ScanEvent.source]). */
private fun manualPrefix(source: String): String? =
    listOf("runnow:", "test:").firstOrNull { source.startsWith(it) }?.removeSuffix(":")

/** Hours per tracked location; untracked ones only show in the slots. */
private fun locationStats(events: List<EventWithMatches>, names: Names): List<LocationStats> =
    events
        .flatMap { e -> e.matches.filter { names.tracked(it.locationId) }.map { m -> m.locationId to e.event } }
        .groupBy({ it.first }, { it.second })
        .map { (locId, evs) ->
            LocationStats(
                locationId = locId,
                location = names.location(locId),
                firstNominalMs = evs.minOf { WorkHours.nominalMs(it.slotStartMs, it.offsetMin) },
                lastNominalMs = evs.maxOf { WorkHours.nominalMs(it.slotStartMs, it.offsetMin) },
                matchedSlots = evs.map { it.slotStartMs }.distinct().size,
            )
        }
        .sortedWith(compareBy({ names.order(it.locationId) }, { it.locationId }))

/**
 * Groups [events] by slot and, on a workday, adds empty groups for slots of the
 * currently selected [scanHours] that already started (before [nowMs]) but have
 * no rows at all.
 */
private fun slotGroups(
    localDate: String,
    events: List<EventWithMatches>,
    nowMs: Long,
    scanHours: Set<Int>,
): List<SlotGroup> {
    val bySlot = events.groupBy { it.event.slotStartMs }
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
fun DayScreen(localDate: String, onOpenMap: (Long) -> Unit, onBack: () -> Unit) {
    val dao = App.instance.db.scanEventDao()
    val events by remember(localDate) { dao.eventsForDate(localDate) }.collectAsState(initial = null)
    val locations by remember { App.instance.locations.locations() }.collectAsState(initial = emptyList())
    val names = remember(locations) { Names(locations) }
    val prefs = App.instance.prefs
    val snapshot by remember { prefs.flow() }.collectAsState(initial = prefs.snapshot())

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(Format.day(localDate)) },
                navigationIcon = { BackButton(onBack) },
            )
        }
    ) { inner ->
        val rows = events
        // Re-evaluated whenever the events change (each new scan), which keeps "no data" gaps current.
        val nowMs = System.currentTimeMillis()
        val groups = remember(rows, snapshot.scanHours) {
            rows?.let { slotGroups(localDate, it, nowMs, snapshot.scanHours) }.orEmpty()
        }
        val stats = remember(rows, names) { rows?.let { locationStats(it, names) }.orEmpty() }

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
                    EmptyState(
                        R.drawable.ic_calendar,
                        title = "No scans",
                        body = "Nothing was recorded on this day yet.",
                    )
                }
                return@LazyColumn
            }
            if (stats.isEmpty()) {
                if (rows.any { it.matches.isNotEmpty() }) {
                    item(key = "header-untracked") { UntrackedNote() }
                } else {
                    item(key = "header-none") { NoMatchCard() }
                }
            } else {
                items(stats, key = { "loc-${it.locationId}" }) { st -> LocationCard(st) }
            }
            item(key = "slots-header") {
                Text(
                    "Slots",
                    Modifier.padding(top = 8.dp),
                    style = MaterialTheme.typography.titleMedium,
                )
            }
            items(groups, key = { it.slotStartMs }) { g -> SlotSection(g, names, onOpenMap) }
        }
    }
}

@Composable
private fun NoMatchCard() {
    Card(Modifier.fillMaxWidth()) {
        Text(
            "No matched scans.",
            Modifier.padding(16.dp),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun UntrackedNote() {
    Text(
        "Only untracked locations matched",
        Modifier.padding(horizontal = 4.dp),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun LocationCard(st: LocationStats) {
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
    ) {
        Column(Modifier.padding(20.dp)) {
            LocationChip(st.location, size = ChipSize.Medium)
            Text(
                Format.worked(WorkHours.spanMs(st.firstNominalMs, st.lastNominalMs)),
                style = MaterialTheme.typography.displaySmall,
            )
            Row(Modifier.fillMaxWidth().padding(top = 12.dp)) {
                Stat("Start (rounded)", Format.hm(WorkHours.startOf(st.firstNominalMs)), Modifier.weight(1f))
                Stat("End (rounded)", Format.hm(WorkHours.endOf(st.lastNominalMs)), Modifier.weight(1f))
                Stat("Matched slots", st.matchedSlots.toString(), Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun Stat(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier) {
        Text(value, style = MaterialTheme.typography.titleMedium)
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.7f),
        )
    }
}

@Composable
private fun SlotSection(g: SlotGroup, names: Names, onOpenMap: (Long) -> Unit) {
    val dim = MaterialTheme.colorScheme.onSurfaceVariant
    val rows = g.events
    val skipped = rows.size == 1 && rows[0].event.source.startsWith(SKIPPED_PREFIX)
    val anyMatched = rows.any { it.event.matched }
    val slotMatches = rows.flatMap { it.matches }
    val matchedLocations = names.sorted(slotMatches).map { it.locationId }.distinct().map(names::location)
    val bestRssi = slotMatches.maxOfOrNull { it.rssi }
        ?: rows.filter { it.event.matched }.mapNotNull { it.event.rssi }.maxOrNull()
    // Label manual runs ("runnow", "test") when every row in the slot shares that prefix.
    val manual = rows.map { manualPrefix(it.event.source) }.distinct().singleOrNull()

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
                anyMatched -> {
                    Text("✓", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
                    matchedLocations.forEach {
                        Spacer(Modifier.width(4.dp))
                        LocationChip(it)
                    }
                    bestRssi?.let {
                        Spacer(Modifier.width(6.dp))
                        RssiReading(it, color = MaterialTheme.colorScheme.primary)
                    }
                }
                else -> Text(
                    "✗",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            if (rows.isNotEmpty() && !skipped) {
                IconButton(onClick = { onOpenMap(g.slotStartMs) }, modifier = Modifier.size(32.dp)) {
                    AppIcon(R.drawable.ic_map, contentDescription = "Show on map", tint = dim, size = 18.dp)
                }
            }
        }
        rows.forEach { e -> ScanLine(e, names) }
        HorizontalDivider(Modifier.padding(top = 8.dp))
    }
}

/** "−50 dBm (same room)". */
private fun reading(rssi: Int): String = "${Format.dbm(rssi)} (${Proximity.of(rssi).label})"

@Composable
private fun ScanLine(em: EventWithMatches, names: Names) {
    val e = em.event
    val dim = MaterialTheme.colorScheme.onSurfaceVariant
    // Each match as dot + "−50 dBm (same room)"; fall back to the event's RSSI if it has no match rows.
    val matches = names.sorted(em.matches)
    val fallback = if (matches.isEmpty()) e.rssi?.let(::reading) else null
    val small = MaterialTheme.typography.bodySmall
    Row(Modifier.fillMaxWidth().padding(start = 8.dp, top = 2.dp), verticalAlignment = Alignment.Top) {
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
        FlowRow(
            Modifier.weight(1f),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            for (m in matches) {
                LocationDot(names.location(m.locationId), size = 14.dp)
                Text(reading(m.rssi) + " ·", style = small, color = dim)
            }
            Text(
                (listOfNotNull(fallback, e.source, "${e.resultCount} results", e.pressureHpa?.let(Format::hpa))).joinToString(" · "),
                style = small,
                color = dim,
            )
        }
    }
}
