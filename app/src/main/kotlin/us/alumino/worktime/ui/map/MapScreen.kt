package us.alumino.worktime.ui.map

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.withContext
import us.alumino.worktime.App
import us.alumino.worktime.R
import us.alumino.worktime.data.LastScanSighting
import us.alumino.worktime.data.LocationWithBssids
import us.alumino.worktime.data.Sightings
import us.alumino.worktime.map.MapSnapshot
import us.alumino.worktime.map.component
import us.alumino.worktime.map.componentOf
import us.alumino.worktime.ui.AppIcon
import us.alumino.worktime.ui.BackButton
import us.alumino.worktime.ui.EmptyState
import us.alumino.worktime.ui.Format
import us.alumino.worktime.ui.LocationChip

/**
 * Experimental map of every BSSID in the long-term aggregates (map.Aggregates): access
 * points heard together are drawn close, groups never heard together are drawn apart.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MapScreen(slotStartMs: Long, onBack: () -> Unit) {
    val store = App.instance.mapStore
    val openedAt = remember { SystemClock.elapsedRealtime() }
    val locations by remember { App.instance.locations.locations() }.collectAsState(initial = emptyList())
    val latest by remember { App.instance.db.sightingDao().lastScan() }.collectAsState(initial = emptyList())
    // null while loading, so the "nothing stored" note doesn't flash.
    val slotScan by remember(slotStartMs) {
        if (slotStartMs != 0L) App.instance.db.sightingDao().slotScan(slotStartMs) else flowOf(emptyList())
    }.collectAsState(initial = null)
    // A slot with no stored sightings falls back to the default (most recent scan).
    val forSlot = slotStartMs != 0L && !slotScan.isNullOrEmpty()
    val slotEmpty = slotStartMs != 0L && slotScan?.isEmpty() == true
    val lastScan = if (forSlot) slotScan.orEmpty() else latest
    val lastRssi = remember(lastScan) { lastScan.associate { it.bssid to it.rssi } }
    val highlighted = remember(lastScan) { lastScan.map { it.bssid } }

    val state by store.state.collectAsState()
    val data = state.snapshot
    // The cached map is drawn at once; while the screen is started, every change to the
    // aggregates (and this open) asks the store for a background refresh if it is stale.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { store.watch() }
    }
    var grouping by remember { mutableStateOf(App.instance.prefs.mapGroupAps) }
    var menuOpen by remember { mutableStateOf(false) }
    var confirmRebuild by remember { mutableStateOf(false) }
    // "Show only connected": the BSSID (group key) of the node whose connected component the map is
    // filtered to. Found by member (nodeOf), so it survives a refresh that renumbers the nodes and,
    // where possible, a grouping toggle that changes the node's key.
    var focus by rememberSaveable { mutableStateOf<String?>(null) }
    // The node is gone from a new snapshot (e.g. after a rebuild): drop the filter.
    LaunchedEffect(data) { if (data != null && focus != null && data.nodeOf(focus!!) == null) focus = null }
    // The filtered snapshot, built off the main thread once per (snapshot, focus). Until it is ready
    // the value still holds the previous one, so the map keeps drawing what it drew.
    val focused by produceState<Focused?>(null, data, focus) {
        val full = data
        val key = focus
        val node = if (full == null || key == null) null else full.nodeOf(key)
        value = if (full == null || key == null || node == null) null
        else Focused(key, withContext(Dispatchers.Default) { full.component(node) })
    }
    // What the canvas and the sheet show: every index below is into this snapshot.
    val f = focused.takeIf { focus != null }
    val shown = f?.snapshot ?: data
    val shownFocus = f?.key
    BackHandler(enabled = focus != null) { focus = null }
    // By BSSID (group key), so a refresh that renumbers the nodes keeps the sheet on the same node.
    var selected by remember { mutableStateOf<String?>(null) }
    val selectedIndex = selected?.let { shown?.indexOf(it) }
    // The node is gone from a new snapshot (e.g. after a rebuild): close its sheet for good.
    LaunchedEffect(shown) { if (shown != null && selected != null && selectedIndex == null) selected = null }
    val busy = state.refreshing

    val other = MaterialTheme.colorScheme.outline

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("BSSID map") },
                navigationIcon = { BackButton(onBack) },
                actions = {
                    TextButton(enabled = !busy, onClick = store::recompute) { Text("Recompute") }
                    Box {
                        IconButton(onClick = { menuOpen = true }) {
                            AppIcon(R.drawable.ic_more_vert, contentDescription = "More options")
                        }
                        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                            DropdownMenuItem(
                                text = { Text("Group radios of one AP") },
                                trailingIcon = { Checkbox(checked = grouping, onCheckedChange = null) },
                                enabled = !busy,
                                onClick = {
                                    menuOpen = false
                                    grouping = !grouping
                                    App.instance.prefs.mapGroupAps = grouping
                                    // The store sees the grouping differ from the snapshot's; the
                                    // stored layout stays as the warm start.
                                    store.refresh()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("Rebuild map data") },
                                enabled = !busy,
                                onClick = {
                                    menuOpen = false
                                    confirmRebuild = true
                                },
                            )
                        }
                    }
                },
            )
        },
    ) { inner ->
        Column(Modifier.fillMaxSize().padding(inner)) {
            val d = data
            when {
                d == null && (state.refreshing || !state.failed) -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
                d == null -> EmptyState(
                    R.drawable.ic_warning,
                    title = "Couldn't build the map",
                    body = "See the WorkTime log for details.",
                )
                d.graph.nodes.isEmpty() -> EmptyState(
                    R.drawable.ic_map,
                    title = "No sightings yet",
                    body = "The map is built from the networks that scheduled scans saw. " +
                        "A network needs to show up in two scans.",
                )
                else -> {
                    Summary(d, busy)
                    if (slotEmpty) {
                        Text(
                            "No scan results stored for this slot",
                            Modifier.padding(horizontal = 16.dp),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Legend(locations, other, lastScan, slotStartMs.takeIf { forSlot })
                    val s = shown ?: d
                    if (shownFocus != null) FocusBar(s, shownFocus, onClear = { focus = null })
                    MapCanvas(
                        s,
                        locations = locations,
                        highlighted = highlighted,
                        other = other,
                        selected = selectedIndex,
                        onSelect = { selected = s.graph.nodes[it].bssid },
                        openedAt = openedAt,
                        modifier = Modifier.fillMaxWidth().weight(1f),
                        focus = shownFocus,
                    )
                }
            }
        }
    }

    if (confirmRebuild) {
        AlertDialog(
            onDismissRequest = { confirmRebuild = false },
            title = { Text("Rebuild map data?") },
            text = {
                Text(
                    "Recomputes the map's long-term data from the raw sightings of the last " +
                        "${Sightings.WINDOW_DAYS} days. Everything the map learned before that is lost.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmRebuild = false
                    store.rebuild()
                }) { Text("Rebuild") }
            },
            dismissButton = {
                TextButton(onClick = { confirmRebuild = false }) { Text("Cancel") }
            },
        )
    }

    val d = shown
    val node = selectedIndex
    if (d != null && node != null) {
        ModalBottomSheet(onDismissRequest = { selected = null }) {
            val best = d.graph.nodes[node].members.mapNotNull { lastRssi[it] }.maxOrNull()
            val connected = remember(d, node) { d.graph.componentOf(node).size }
            NodeSheet(
                d.graph, node, locations, best, forSlot,
                // Nothing to filter when the component is everything shown, or the node alone.
                connected = connected.takeIf { it in 2 until d.graph.nodes.size },
                filtered = focus != null,
                onFocus = {
                    focus = if (focus != null) null else d.graph.nodes[node].bssid
                    selected = null
                },
            )
        }
    }
}

/** A filtered map: the focus key and the snapshot of its component ([MapSnapshot.component]). */
private class Focused(val key: String, val snapshot: MapSnapshot)

/** "Connected to Office (dd:69:ed) · 12 BSSIDs · 30 links" over a filtered map [d], with a button that clears the filter. */
@Composable
private fun FocusBar(d: MapSnapshot, key: String, onClear: () -> Unit) {
    val g = d.graph
    val node = d.nodeOf(key)?.let { g.nodes[it] }
    val bssids = g.nodes.sumOf { it.members.size }
    val aps = if (bssids > g.nodes.size) " · ${g.nodes.size} APs" else ""
    val links = if (g.edges.size == 1) "1 link" else "${g.edges.size} links"
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .background(MaterialTheme.colorScheme.secondaryContainer, MaterialTheme.shapes.small)
            .padding(start = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            (node?.let { "Connected to ${it.title()} (${it.shortLabel})" } ?: "Connected") +
                " · ${Format.bssids(bssids)}$aps · $links",
            Modifier.weight(1f),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSecondaryContainer,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        IconButton(onClick = onClear) {
            AppIcon(R.drawable.ic_close, contentDescription = "Show all", size = 18.dp)
        }
    }
}

@Composable
private fun Summary(d: MapSnapshot, refreshing: Boolean) {
    val g = d.graph
    val groups = g.components.count { it.size > 1 }
    val bssids = g.nodes.sumOf { it.members.size }
    // "19 BSSIDs · 7 APs" once grouping merged anything.
    val aps = if (bssids > g.nodes.size) " · ${g.nodes.size} APs" else ""
    Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
        Text(
            "${g.scanCount} scans · ${Format.bssids(bssids)}$aps · " +
                (if (groups == 1) "1 group" else "$groups groups") +
                (d.sinceMs?.let { " · since ${Format.day(it)}" } ?: ""),
            style = MaterialTheme.typography.bodyMedium,
        )
        Text(
            "stress %.3f · %d iterations".format(d.solved.stress, d.solved.iterations),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    // The slot is always reserved so the legend and canvas don't shift while refreshing.
    Box(Modifier.fillMaxWidth().height(4.dp)) {
        if (refreshing) LinearProgressIndicator(Modifier.fillMaxWidth())
    }
}

/**
 * One chip per location, a grey dot for undesignated BSSIDs, then the highlight ring:
 * the last scan's, or the slot's when [slotStartMs] is set.
 */
@Composable
private fun Legend(
    locations: List<LocationWithBssids>,
    other: Color,
    lastScan: List<LastScanSighting>,
    slotStartMs: Long?,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        locations.forEach { LocationChip(it.location) }
        Row(
            Modifier.padding(start = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(Modifier.size(10.dp).background(other, CircleShape))
            Text("other", style = MaterialTheme.typography.labelMedium)
        }
        lastScan.firstOrNull()?.let {
            Row(
                Modifier.padding(start = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(Modifier.size(12.dp).border(2.dp, MaterialTheme.colorScheme.primary, CircleShape))
                Text(
                    slotStartMs?.let { ms -> "seen at ${Format.next(ms)}" }
                        ?: "seen in last scan · ${Format.hm(it.scannedAtMs)}",
                    style = MaterialTheme.typography.labelMedium,
                )
            }
        }
    }
}

