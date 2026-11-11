package us.alumino.worktime.ui

import android.animation.ValueAnimator
import android.os.SystemClock
import android.util.Log
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import us.alumino.worktime.App
import us.alumino.worktime.R
import us.alumino.worktime.TAG
import us.alumino.worktime.data.LastScanSighting
import us.alumino.worktime.data.Location
import us.alumino.worktime.data.LocationWithBssids
import us.alumino.worktime.data.Sightings
import us.alumino.worktime.map.Aggregates
import us.alumino.worktime.map.CoGraph
import us.alumino.worktime.map.Communities
import us.alumino.worktime.map.Cooccurrence
import us.alumino.worktime.map.Layout
import us.alumino.worktime.map.LayoutStore
import us.alumino.worktime.map.MapLayout
import us.alumino.worktime.map.Node
import us.alumino.worktime.map.SolvedLayout
import us.alumino.worktime.map.StageTimer
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The graph and its per-component layouts; packing to the canvas happens in [MapCanvas].
 * [sinceMs] is the earliest first sighting in the aggregates (the map's horizon).
 */
private class MapData(val graph: CoGraph, val solved: SolvedLayout, val sinceMs: Long?)

/** Packed positions (metres) by BSSID: what [Layout.align] fits a new solve to. */
private fun MapLayout.positions(g: CoGraph): Map<String, Pair<Float, Float>> =
    g.nodes.indices.associate { g.nodes[it].bssid to (x(it) to y(it)) }

/** SSID first, if any, then [Node.shortLabel] ("Guest dd:69:ed"): the label when zoomed in. */
private fun Node.longLabel(): String = if (ssid.isEmpty()) shortLabel else "$ssid $shortLabel"

/** Zoom (relative to fit-to-screen) at which labels switch to [longLabel]. */
private const val LABEL_ZOOM = 2f

/** A community narrower than this on screen collapses into a bubble: its labels would be an unreadable pile. */
private const val COLLAPSE_DP = 96

/** A bubble expands only once its community is this wide, so zooming near the threshold doesn't flicker. */
private const val EXPAND_DP = 120

/** Share of the canvas width a tapped bubble's community is zoomed to fill (well past [EXPAND_DP]). */
private const val BUBBLE_FILL = 0.6f

/** Duration of a community's bubble ↔ nodes transition. */
private const val EXPAND_MS = 350

/** Duration of the move from one layout to the next. */
private const val MOVE_MS = 600

/*
 * Recency fading: places not visited lately recede but stay readable (the map keeps
 * them for a year). Fully opaque within FADE_START_DAYS, linear down to FADE_MIN_ALPHA
 * at FADE_END_DAYS, flat after that.
 */
private const val FADE_START_DAYS = 2f
private const val FADE_END_DAYS = 30f
private const val FADE_MIN_ALPHA = 0.4f

/** Alpha for a node last heard at [lastSeenMs] (0 = unknown, drawn as fresh). */
private fun fade(lastSeenMs: Long, nowMs: Long): Float {
    if (lastSeenMs <= 0) return 1f
    val days = (nowMs - lastSeenMs) / 86_400_000f
    val t = ((days - FADE_START_DAYS) / (FADE_END_DAYS - FADE_START_DAYS)).coerceIn(0f, 1f)
    return 1f - t * (1f - FADE_MIN_ALPHA)
}

private fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t
private fun lerp(a: Offset, b: Offset, t: Float) = a + (b - a) * t

/**
 * Experimental map of every BSSID in the long-term aggregates (map.Aggregates): access
 * points heard together are drawn close, groups never heard together are drawn apart.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MapScreen(slotStartMs: Long, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val store = remember { LayoutStore(ctx) }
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

    // Bumped by "Recompute" and the grouping toggle; each value runs the pipeline once.
    var generation by remember { mutableIntStateOf(0) }
    var grouping by remember { mutableStateOf(App.instance.prefs.mapGroupAps) }
    var menuOpen by remember { mutableStateOf(false) }
    var confirmRebuild by remember { mutableStateOf(false) }
    var rebuilding by remember { mutableStateOf(false) }
    val screenScope = rememberCoroutineScope()
    var data by remember { mutableStateOf<MapData?>(null) }
    var loading by remember { mutableStateOf(true) }
    var failed by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<Int?>(null) }

    LaunchedEffect(generation) {
        loading = true
        try {
            val timer = StageTimer()
            val dao = App.instance.db.aggregateDao()
            val nodes = dao.nodes()
            val pairs = dao.pairs(Cooccurrence.MIN_COUNT)
            val sinceMs = nodes.minOfOrNull { it.firstSeenMs }
            val scanCount = dao.scanCount(sinceMs ?: 0)
            timer.lap("query")
            val old = data
            // O(pairs) to build and O(n²) per layout iteration: keep it off the main thread.
            val next = withContext(Dispatchers.Default) {
                val graph = Cooccurrence.build(nodes, pairs, grouping, scanCount)
                timer.lap("graph")
                val stored = store.load()
                // Turn each group to match the picture on screen (or the stored one), so a
                // recompute from MDS does not come out rotated or mirrored.
                val previous = old?.let { Layout.pack(it.solved, 1.0).positions(it.graph) }
                    ?: stored.mapValues { (_, p) -> p.x.toFloat() to p.y.toFloat() }
                timer.lap("load")
                val solved = Layout.solve(graph, stored)
                timer.lap("solve")
                val aligned = Layout.align(previous, solved)
                timer.lap("align")
                // Stored positions only matter within a component, so any packing will do.
                val packed = Layout.pack(aligned, 1.0)
                timer.lap("pack")
                store.save(graph, packed)
                timer.lap("save")
                MapData(graph, aligned, sinceMs) to stored.isEmpty()
            }
            data = next.first
            val g = next.first.graph
            Log.i(
                TAG,
                "map: refresh $timer · ${g.nodes.size} nodes, ${g.edges.size} edges, " +
                    "${g.components.size} components · ${if (next.second) "cold" else "warm"} start, " +
                    "grouping ${if (grouping) "on" else "off"}",
            )
            failed = false
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "map: computation failed", e)
            failed = true
        }
        loading = false
    }

    // Member BSSID -> its node's BSSID (the group key for a grouped AP).
    val nodeOf = remember(data) {
        data?.graph?.nodes?.flatMap { n -> n.members.map { it to n.bssid } }?.toMap().orEmpty()
    }
    // First (by sortOrder) location that designates each BSSID (or any member of a group,
    // under its key); its colour fills the node.
    val locationOf = remember(locations, nodeOf) {
        buildMap<String, Location> {
            locations.forEach { l ->
                l.bssids.forEach {
                    putIfAbsent(it.bssid, l.location)
                    nodeOf[it.bssid]?.let { key -> putIfAbsent(key, l.location) }
                }
            }
        }
    }
    val lastScanNodes = remember(lastRssi, nodeOf) { lastRssi.keys.map { nodeOf[it] ?: it }.toSet() }
    val other = MaterialTheme.colorScheme.outline

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("BSSID map") },
                navigationIcon = { BackButton(onBack) },
                actions = {
                    TextButton(
                        enabled = !loading,
                        onClick = {
                            store.clear()
                            selected = null
                            generation++
                        },
                    ) { Text("Recompute") }
                    Box {
                        IconButton(onClick = { menuOpen = true }) {
                            AppIcon(R.drawable.ic_more_vert, contentDescription = "More options")
                        }
                        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                            DropdownMenuItem(
                                text = { Text("Group radios of one AP") },
                                trailingIcon = { Checkbox(checked = grouping, onCheckedChange = null) },
                                enabled = !loading,
                                onClick = {
                                    menuOpen = false
                                    grouping = !grouping
                                    App.instance.prefs.mapGroupAps = grouping
                                    // Same as Recompute, but the stored layout stays as the warm start.
                                    selected = null
                                    generation++
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("Rebuild map data") },
                                enabled = !loading && !rebuilding,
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
                d == null && loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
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
                    Summary(d, loading || rebuilding)
                    if (slotEmpty) {
                        Text(
                            "No scan results stored for this slot",
                            Modifier.padding(horizontal = 16.dp),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Legend(locations, other, lastScan, slotStartMs.takeIf { forSlot })
                    MapCanvas(
                        d,
                        locationOf = locationOf,
                        lastScan = lastScanNodes,
                        other = other,
                        selected = selected,
                        onSelect = { selected = it },
                        modifier = Modifier.fillMaxWidth().weight(1f),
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
                    rebuilding = true
                    screenScope.launch {
                        try {
                            val (nodes, pairs) = withContext(Dispatchers.IO) { Aggregates.rebuild(App.instance.db) }
                            Log.i(TAG, "aggregates: rebuilt $nodes nodes, $pairs pairs")
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Log.e(TAG, "aggregates: rebuild failed", e)
                        }
                        rebuilding = false
                        selected = null
                        generation++
                    }
                }) { Text("Rebuild") }
            },
            dismissButton = {
                TextButton(onClick = { confirmRebuild = false }) { Text("Cancel") }
            },
        )
    }

    val d = data
    val node = selected
    if (d != null && node != null && node < d.graph.nodes.size) {
        ModalBottomSheet(onDismissRequest = { selected = null }) {
            val best = d.graph.nodes[node].members.mapNotNull { lastRssi[it] }.maxOrNull()
            NodeSheet(d.graph, node, locations, best, forSlot)
        }
    }
}

@Composable
private fun Summary(d: MapData, loading: Boolean) {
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
    // The slot is always reserved so the legend and canvas don't shift while recomputing.
    Box(Modifier.fillMaxWidth().height(4.dp)) {
        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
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

/**
 * Pan/zoom canvas in world metres. Positions are transformed by hand rather than via
 * graphicsLayer so node radii, strokes and labels keep their dp size at any zoom.
 *
 * Two rendering-only density reductions (zooming in always shows everything):
 * a community ([Communities]) that is small on screen collapses into a bubble, and a
 * label is drawn only where it covers no higher-priority label or node.
 */
@Composable
private fun MapCanvas(
    d: MapData,
    locationOf: Map<String, Location>,
    lastScan: Set<String>,
    other: Color,
    selected: Int?,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val g = d.graph
    var size by remember { mutableStateOf(IntSize.Zero) }
    // Packed to the canvas shape; only this cheap step re-runs on rotation or fold.
    val aspect = if (size.width > 0 && size.height > 0) size.width.toDouble() / size.height else 1.0
    val l = remember(d, aspect) { Layout.pack(d.solved, aspect) }
    // screen = offset + world * scale (px per metre).
    var scale by remember { mutableFloatStateOf(0f) }
    var fitScale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }

    // A new layout (from Recompute) moves nodes from where they are drawn to [l] over
    // [progress]; repacking for a new canvas shape snaps. Nodes not in [from] fade in.
    val progress = remember { Animatable(1f) }
    var from by remember { mutableStateOf<Map<String, Offset>>(emptyMap()) }
    var shown by remember { mutableStateOf<Pair<MapData, MapLayout>?>(null) }

    LaunchedEffect(l, size) {
        if (size == IntSize.Zero || g.nodes.isEmpty()) return@LaunchedEffect
        val prev = shown
        shown = d to l
        val animate = prev != null && prev.first !== d && ValueAnimator.areAnimatorsEnabled()
        if (animate) {
            // Start from the drawn positions, which may be mid-way through a previous move.
            val (pd, pl) = prev
            val t = progress.value
            from = pd.graph.nodes.indices.associate { i ->
                val bssid = pd.graph.nodes[i].bssid
                val end = Offset(pl.x(i), pl.y(i))
                bssid to (from[bssid]?.let { lerp(it, end, t) } ?: end)
            }
            progress.snapTo(0f)
        } else {
            progress.snapTo(1f)
        }
        var minX = Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        for (i in g.nodes.indices) {
            minX = min(minX, l.x(i)); maxX = max(maxX, l.x(i))
            minY = min(minY, l.y(i)); maxY = max(maxY, l.y(i))
        }
        val w = max(maxX - minX, 10f)
        val h = max(maxY - minY, 10f)
        val s = 0.85f * min(size.width / w, size.height / h)
        val o = Offset(
            size.width / 2f - (minX + maxX) / 2f * s,
            size.height / 2f - (minY + maxY) / 2f * s,
        )
        fitScale = s
        if (!animate || scale == 0f) {
            scale = s
            offset = o
        }
        if (animate) {
            // The view glides from wherever it was panned or zoomed to the new fit.
            val s0 = if (scale == 0f) s else scale
            val o0 = offset
            progress.animateTo(1f, tween(MOVE_MS, easing = FastOutSlowInEasing)) {
                scale = lerp(s0, s, value)
                offset = lerp(o0, o, value)
            }
        }
    }

    val maxScans = remember(g) { g.nodes.maxOfOrNull { it.scans } ?: 1 }
    // Recency alpha per node (see [fade]); fixed per graph, which is rebuilt on every open.
    val faded = remember(g) {
        val now = System.currentTimeMillis()
        FloatArray(g.nodes.size) { fade(g.nodes[it].lastSeenMs, now) }
    }
    // Designated nodes are drawn last, so their colour and icon stay on top in dense clusters.
    val order = remember(g, locationOf) { g.nodes.indices.sortedBy { g.nodes[it].bssid in locationOf } }
    // Label priority: selected, ringed, designated, then most scans.
    val labelOrder = remember(g, locationOf, lastScan, selected) {
        g.nodes.indices.sortedWith(
            compareBy<Int>(
                { it != selected },
                { g.nodes[it].bssid !in lastScan },
                { g.nodes[it].bssid !in locationOf },
            ).thenByDescending { g.nodes[it].scans }.thenBy { it },
        )
    }
    // Timed (map-perf): Louvain runs on the main thread here.
    val communities = remember(g) {
        val start = SystemClock.elapsedRealtime()
        Communities.detect(g).also {
            Log.i(TAG, "map: communities ${SystemClock.elapsedRealtime() - start} ms on the main thread · ${it.size} communities")
        }
    }
    val communityOf = remember(communities) {
        IntArray(g.nodes.size).also { a -> communities.forEachIndexed { ci, c -> c.forEach { a[it] = ci } } }
    }
    // Which communities should be bubbles, kept across frames for the hysteresis. Only
    // drawing and taps read it, so a plain array (no recomposition) is enough.
    val collapsed = remember(communities) { BooleanArray(communities.size) }
    // Whether [collapsed] has been decided once: the first decision snaps instead of animating.
    val decided = remember(communities) { BooleanArray(communities.size) }
    // Per community: 0 = drawn as a bubble, 1 = drawn as its nodes; animates between the two.
    val expansion = remember(communities) { List(communities.size) { Animatable(1f) } }
    val scope = rememberCoroutineScope()
    var zoomJob by remember { mutableStateOf<Job?>(null) }
    val edgeColor = MaterialTheme.colorScheme.onSurfaceVariant
    val ringColor = MaterialTheme.colorScheme.onSurface
    val lastScanColor = MaterialTheme.colorScheme.primary
    val haloColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.8f)
    val bubbleFill = MaterialTheme.colorScheme.surfaceVariant
    val bubbleStroke = MaterialTheme.colorScheme.outline
    val labelStyle = MaterialTheme.typography.labelSmall.copy(color = MaterialTheme.colorScheme.onSurface)
    val countStyle = MaterialTheme.typography.labelMedium.copy(color = MaterialTheme.colorScheme.onSurfaceVariant)
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    // Both labels of every node, measured once per graph rather than per frame (on the main thread: timed).
    val labels = remember(g, measurer, labelStyle) {
        val start = SystemClock.elapsedRealtime()
        g.nodes.map { n ->
            val short = measurer.measure(n.shortLabel, labelStyle)
            short to if (n.ssid.isEmpty()) short else measurer.measure(n.longLabel(), labelStyle)
        }.also {
            Log.i(TAG, "map: labels ${SystemClock.elapsedRealtime() - start} ms on the main thread · ${it.size} nodes")
        }
    }
    // Member count of every community that can collapse.
    val counts = remember(communities, measurer, countStyle) {
        communities.map { c -> if (c.size > 1) measurer.measure("${c.size}", countStyle) else null }
    }
    // Designated nodes are drawn at least this big so their location icon fits inside.
    val iconRadius = 8.dp
    // Location dots along a bubble's bottom edge.
    val dotRadius = 5.dp
    // Location id -> fill colour and its icon, measured once in the on-colour (node and bubble-dot size).
    val styles = remember(locationOf, measurer, density, other) {
        fun glyph(icon: String, on: Color, radius: Dp) = icon.takeIf { it.isNotEmpty() }?.let {
            val fontSize = with(density) { (radius * 1.1f).toSp() }
            measurer.measure(it, TextStyle(color = on, fontSize = fontSize, lineHeight = fontSize))
        }
        locationOf.values.distinctBy { it.id }.associate { loc ->
            val fill = if (loc.color == 0) other else Color(loc.color)
            val on = if (loc.color == 0) Color.Black else Color(LocationStyle.onColor(loc.color))
            loc.id to Triple(fill, glyph(loc.icon, on, iconRadius), glyph(loc.icon, on, dotRadius))
        }
    }
    // Up to four locations per community, most members first.
    val bubbleLocations = remember(communities, locationOf) {
        communities.map { c ->
            c.mapNotNull { locationOf[g.nodes[it].bssid] }.groupBy { it.id }.values
                .sortedWith(compareByDescending<List<Location>> { it.size }.thenBy { it.first().id })
                .take(4).map { it.first().id }
        }
    }

    /** World bounding circle (centre, radius) of community [ci] with node positions from [pos]. */
    fun circleOf(ci: Int, pos: (Int) -> Offset): Pair<Offset, Float> {
        val c = communities[ci]
        var minX = Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        for (i in c) {
            val p = pos(i)
            minX = min(minX, p.x); maxX = max(maxX, p.x)
            minY = min(minY, p.y); maxY = max(maxY, p.y)
        }
        val centre = Offset((minX + maxX) / 2f, (minY + maxY) / 2f)
        return centre to c.maxOf { (pos(it) - centre).getDistance() }
    }
    /** World centroid of community [ci]: where its bubble sits. */
    fun centroidOf(ci: Int, pos: (Int) -> Offset): Offset {
        val c = communities[ci]
        var x = 0f
        var y = 0f
        for (i in c) pos(i).let { x += it.x; y += it.y }
        return Offset(x / c.size, y / c.size)
    }
    /** Bubble radius in px: grows slowly with the member count, independent of zoom. */
    fun bubbleRadius(ci: Int) = with(density) {
        (12f + 2.5f * sqrt(communities[ci].size.toFloat())).coerceIn(14f, 30f).dp.toPx()
    }
    // A community counts as a bubble for taps until it is half-way expanded.
    fun isBubble(ci: Int) = communities[ci].size > 1 && expansion[ci].value < 0.5f

    // --- Benchmark tour (MapTour): idle unless requested. Moves scale / offset frame by
    // frame as gestures would; the draw lambda reports its duration to [tour].
    val tour = remember { MapTour.Recorder() }
    LaunchedEffect(l, size, communities) {
        MapTour.requested.collect {
            if (size == IntSize.Zero || g.nodes.isEmpty()) return@collect
            zoomJob?.cancel()
            val final = { i: Int -> Offset(l.x(i), l.y(i)) }
            var minX = Float.MAX_VALUE
            var minY = Float.MAX_VALUE
            var maxX = -Float.MAX_VALUE
            var maxY = -Float.MAX_VALUE
            for (i in g.nodes.indices) {
                minX = min(minX, l.x(i)); maxX = max(maxX, l.x(i))
                minY = min(minY, l.y(i)); maxY = max(maxY, l.y(i))
            }
            val fit = MapTour.View(Offset((minX + maxX) / 2f, (minY + maxY) / 2f), fitScale)
            // The community with the most internal edges, framed as a tap on its bubble would.
            val internal = IntArray(communities.size)
            for (e in g.edges) if (communityOf[e.a] == communityOf[e.b]) internal[communityOf[e.a]]++
            val (wc, wr) = circleOf(internal.indices.maxBy { internal[it] }, final)
            val focus = MapTour.View(wc, (BUBBLE_FILL * size.width / max(2 * wr, 0.01f)).coerceIn(fitScale * 0.5f, fitScale * 50f))
            val centre = Offset(size.width / 2f, size.height / 2f)
            val start = SystemClock.elapsedRealtime()
            tour.start()
            try {
                for (frame in 0 until MapTour.FRAMES) {
                    withFrameNanos { }
                    val v = MapTour.view(frame, fit, focus, fitScale * 50f, minX, maxX, size.width.toFloat())
                    tour.frame = frame
                    scale = v.scale
                    offset = centre - v.centre * v.scale
                }
                withFrameNanos { } // the last view's draw
            } finally {
                tour.finish(SystemClock.elapsedRealtime() - start)
            }
        }
    }
    // --- end of benchmark tour

    Canvas(
        modifier
            .onSizeChanged { size = it }
            .pointerInput(l) {
                detectTransformGestures { centroid, pan, zoom, _ ->
                    zoomJob?.cancel()
                    val next = (scale * zoom).coerceIn(fitScale * 0.5f, fitScale * 50f)
                    val z = next / scale
                    offset = centroid - (centroid - offset) * z + pan
                    scale = next
                }
            }
            .pointerInput(l) {
                detectTapGestures { pos ->
                    val final = { i: Int -> Offset(l.x(i), l.y(i)) }
                    // Bubbles first: a tap zooms until the community fills most of the width,
                    // which takes it past the expand threshold.
                    var bubble = -1
                    var bubbleDist = Float.MAX_VALUE
                    for (ci in communities.indices) {
                        if (!isBubble(ci)) continue
                        val dist = (offset + centroidOf(ci, final) * scale - pos).getDistance()
                        if (dist <= bubbleRadius(ci) + 4.dp.toPx() && dist < bubbleDist) {
                            bubble = ci
                            bubbleDist = dist
                        }
                    }
                    if (bubble >= 0) {
                        val (wc, wr) = circleOf(bubble, final)
                        val s0 = scale
                        val s1 = (BUBBLE_FILL * size.width / max(2 * wr, 0.01f))
                            .coerceIn(fitScale * 0.5f, fitScale * 50f)
                        val c0 = offset + wc * s0
                        val c1 = Offset(size.width / 2f, size.height / 2f)
                        zoomJob?.cancel()
                        zoomJob = scope.launch {
                            Animatable(0f).animateTo(1f, tween(MOVE_MS, easing = FastOutSlowInEasing)) {
                                val s = lerp(s0, s1, value)
                                scale = s
                                offset = lerp(c0, c1, value) - wc * s
                            }
                        }
                        return@detectTapGestures
                    }
                    val limit = 24.dp.toPx()
                    var best = -1
                    var bestDist = limit
                    for (i in g.nodes.indices) {
                        if (isBubble(communityOf[i])) continue
                        val p = Offset(offset.x + l.x(i) * scale, offset.y + l.y(i) * scale)
                        val dist = (p - pos).getDistance()
                        if (dist <= bestDist) {
                            best = i
                            bestDist = dist
                        }
                    }
                    if (best >= 0) onSelect(best)
                }
            },
    ) {
        if (scale == 0f) return@Canvas
        val tourStart = if (tour.frame >= 0) System.nanoTime() else 0L
        val t = progress.value
        val moving = t < 1f
        val n = g.nodes.size
        // World position of node i at this frame of the move; taps use the final ones.
        fun world(i: Int): Offset {
            val end = Offset(l.x(i), l.y(i))
            if (!moving) return end
            return from[g.nodes[i].bssid]?.let { lerp(it, end, t) } ?: end
        }
        // New nodes (and their edges) grow and fade in; everything else is fully drawn.
        fun appear(i: Int) = if (moving && g.nodes[i].bssid !in from) t else 1f
        fun at(i: Int) = world(i).let { Offset(offset.x + it.x * scale, offset.y + it.y * scale) }

        // Collapse communities that are small on screen (the selected node's never). [p] is
        // each community's expansion this frame: 0 = bubble, 1 = nodes.
        val p = FloatArray(communities.size) { 1f }
        val bubbleAt = arrayOfNulls<Offset>(communities.size)
        val collapsePx = COLLAPSE_DP.dp.toPx()
        val expandPx = EXPAND_DP.dp.toPx()
        val selectedCommunity = selected?.takeIf { it < n }?.let { communityOf[it] } ?: -1
        for (ci in communities.indices) {
            if (communities[ci].size < 2) continue
            val diameter = 2 * circleOf(ci, ::world).second * scale
            val was = collapsed[ci]
            collapsed[ci] = ci != selectedCommunity && if (was) diameter < expandPx else diameter < collapsePx
            val target = if (collapsed[ci]) 0f else 1f
            val anim = expansion[ci]
            if (!decided[ci]) {
                decided[ci] = true
                p[ci] = target
                scope.launch { anim.snapTo(target) }
            } else {
                if (collapsed[ci] != was) {
                    scope.launch {
                        if (ValueAnimator.areAnimatorsEnabled()) {
                            anim.animateTo(target, tween(EXPAND_MS, easing = FastOutSlowInEasing))
                        } else {
                            anim.snapTo(target)
                        }
                    }
                }
                p[ci] = anim.value
            }
            if (p[ci] < 1f) bubbleAt[ci] = offset + centroidOf(ci, ::world) * scale
        }
        // Where node i is drawn: on its way out of (or into) its community's bubble.
        fun pos(i: Int): Offset {
            val ci = communityOf[i]
            val c = bubbleAt[ci] ?: return at(i)
            return lerp(c, at(i), p[ci])
        }

        val stroke = 1.dp.toPx()
        // Edges touching a bubble are drawn once per pair of ends, from its centre, at the
        // strongest member edge's alpha. Ends: node index, or n + community for a bubble.
        // Mid-transition, every edge is drawn between the nodes' animated positions.
        val bundled = HashMap<Long, Float>()
        val ends = (n + communities.size).toLong()
        for (e in g.edges) {
            var alpha = (0.15f + 0.6f * e.weight.toFloat()).coerceAtMost(1f) * min(appear(e.a), appear(e.b)) *
                min(faded[e.a], faded[e.b])
            val ca = communityOf[e.a]
            val cb = communityOf[e.b]
            if (ca == cb) {
                // Internal edges fade with the expansion and vanish into the bubble.
                alpha *= p[ca]
                if (alpha > 0f) drawLine(edgeColor.copy(alpha = alpha), pos(e.a), pos(e.b), strokeWidth = stroke)
                continue
            }
            val stable = (p[ca] == 0f || p[ca] == 1f) && (p[cb] == 0f || p[cb] == 1f)
            val ua = if (p[ca] == 0f) n + ca else e.a
            val ub = if (p[cb] == 0f) n + cb else e.b
            if (!stable || (ua == e.a && ub == e.b)) {
                drawLine(edgeColor.copy(alpha = alpha), pos(e.a), pos(e.b), strokeWidth = stroke)
            } else {
                bundled.merge(min(ua, ub) * ends + max(ua, ub), alpha, ::max)
            }
        }
        fun end(u: Int) = if (u < n) at(u) else bubbleAt[u - n]!!
        for ((key, alpha) in bundled) {
            drawLine(edgeColor.copy(alpha = alpha), end((key / ends).toInt()), end((key % ends).toInt()), strokeWidth = stroke)
        }

        // Bubbles, under the nodes leaving them: member count inside, up to four location
        // dots on the bottom edge; they fade out as the community expands.
        val occlusion = LabelOcclusion(cell = 48.dp.toPx())
        for (ci in communities.indices) {
            val c = bubbleAt[ci] ?: continue
            val radius = bubbleRadius(ci)
            var r = radius
            if (c.x < -r || c.y < -r || c.x > size.width + r || c.y > size.height + r) continue
            val members = communities[ci]
            val alpha = members.maxOf { appear(it) } * members.maxOf { faded[it] } * (1f - p[ci])
            drawCircle(bubbleFill, r, c, alpha = alpha)
            drawCircle(bubbleStroke, r, c, alpha = alpha, style = Stroke(1.5.dp.toPx()))
            counts[ci]?.let { text ->
                drawText(text, topLeft = Offset(c.x - text.size.width / 2f, c.y - text.size.height / 2f), alpha = alpha)
            }
            val locs = bubbleLocations[ci]
            if (locs.isNotEmpty()) {
                val dot = dotRadius.toPx()
                // Neighbouring dots overlap a little, centred on the bottom of the circle.
                val step = (1.8f * dot) / r
                locs.forEachIndexed { k, id ->
                    val (fill, _, glyph) = styles[id] ?: return@forEachIndexed
                    val angle = (PI / 2).toFloat() + (k - (locs.size - 1) / 2f) * step
                    val at = c + Offset(cos(angle), sin(angle)) * r
                    drawCircle(fill, dot, at, alpha = alpha)
                    drawCircle(bubbleFill, dot, at, alpha = alpha, style = Stroke(1.dp.toPx()))
                    glyph?.let { gl ->
                        drawText(gl, topLeft = Offset(at.x - gl.size.width / 2f, at.y - gl.size.height / 2f), alpha = alpha)
                    }
                }
                r += dot
            }
            if (members.any { g.nodes[it].bssid in lastScan }) {
                r = max(r, radius + 4.dp.toPx())
                drawCircle(lastScanColor, radius + 4.dp.toPx(), c, alpha = alpha, style = Stroke(2.dp.toPx()))
            }
            occlusion.addCircle(c.x, c.y, r)
        }

        // Nodes; [outer] keeps each fully expanded node's outermost ring radius for the
        // labels (-1 = no label). Nodes of an expanding community grow and fade in.
        val outer = FloatArray(n) { -1f }
        val longLabels = scale / fitScale >= LABEL_ZOOM
        val scansLog = ln(max(maxScans, 2).toFloat())
        for (i in order) {
            val pc = p[communityOf[i]]
            if (pc <= 0f) continue
            val node = g.nodes[i]
            val c = pos(i)
            val loc = locationOf[node.bssid]
            val style = loc?.let { styles[it.id] }
            val grow = appear(i) * pc
            if (grow <= 0f) continue
            var radius = (4f + 6f * ln(node.scans.toFloat()) / scansLog).coerceIn(4f, 10f).dp.toPx()
            if (style?.second != null) radius = max(radius, iconRadius.toPx())
            radius *= grow
            if (c.x < -radius || c.y < -radius || c.x > size.width + radius || c.y > size.height + radius) continue
            drawCircle(style?.first ?: other, radius, c, alpha = grow * faded[i])
            style?.second?.let { g ->
                drawText(g, topLeft = Offset(c.x - g.size.width / 2f, c.y - g.size.height / 2f), alpha = grow * faded[i])
            }
            // Seen in the last scan: a primary ring just outside the node; the selection ring goes outside that.
            var r = radius
            if (node.bssid in lastScan) {
                r = radius + 4.dp.toPx()
                drawCircle(lastScanColor, r, c, alpha = grow, style = Stroke(2.dp.toPx()))
            }
            if (i == selected) {
                r += 3.dp.toPx()
                drawCircle(ringColor, r, c, style = Stroke(2.dp.toPx()))
            }
            if (pc == 1f) outer[i] = r
        }

        // Every node carries its BSSID; colour and icon carry the location. A label is drawn
        // only where it covers no higher-priority label or node; it reappears on zooming in.
        val pad = 2.dp.toPx()
        val margin = 2.dp.toPx()
        for (i in labelOrder) {
            val r = outer[i]
            if (r < 0f) continue
            val c = at(i)
            occlusion.addCircle(c.x, c.y, r, owner = i)
            val text = labels[i].let { if (longLabels) it.second else it.first }
            val topLeft = Offset(c.x + r + 3.dp.toPx(), c.y - text.size.height / 2f)
            val left = topLeft.x - pad
            val right = topLeft.x + text.size.width + pad
            val bottom = topLeft.y + text.size.height
            if (occlusion.hits(left - margin, topLeft.y - margin, right + margin, bottom + margin, owner = i)) continue
            occlusion.addRect(left, topLeft.y, right, bottom)
            val grow = appear(i)
            // Translucent halo keeps labels legible over edges and neighbouring nodes.
            drawRoundRect(
                haloColor,
                topLeft = Offset(left, topLeft.y),
                size = Size(right - left, text.size.height.toFloat()),
                cornerRadius = CornerRadius(pad * 2),
                alpha = grow,
            )
            drawText(text, topLeft = topLeft, alpha = grow * faded[i])
        }
        if (tourStart != 0L) tour.record(System.nanoTime() - tourStart)
    }
}

/** The SSIDs of a node's members ("Guest / Office"), or "Hidden network". */
private fun Node.title(): String = ssids.joinToString(" / ").ifEmpty { "Hidden network" }

@Composable
private fun NodeSheet(g: CoGraph, i: Int, locations: List<LocationWithBssids>, lastRssi: Int?, forSlot: Boolean) {
    val node = g.nodes[i]
    val repo = App.instance.locations
    val scope = rememberCoroutineScope()
    var creating by remember { mutableStateOf(false) }
    // A grouped AP counts as designated if any member is; adding or removing acts on all members.
    val (designated, others) = locations.partition { l -> l.bssids.any { it.bssid in node.members } }
    val neighbours = remember(g, i) {
        g.edges.filter { it.a == i || it.b == i }.sortedBy { it.distance }
    }
    LazyColumn(Modifier.fillMaxWidth()) {
        item(key = "head") {
            Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(node.title(), style = MaterialTheme.typography.titleLarge)
                if (node.grouped) {
                    Text(Format.bssids(node.members.size), style = MaterialTheme.typography.bodyMedium)
                    Text(
                        node.members.indices.joinToString("\n") { m ->
                            val f = node.memberFrequencies[m]
                            node.members[m] + if (f != 0) "  " + Format.band(f) else ""
                        },
                        style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    Text(node.bssid, style = MaterialTheme.typography.bodyMedium)
                }
                Text(
                    "Seen in ${node.scans} scans · best ${Format.dbmProximity(node.bestRssi)}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (node.lastSeenMs > 0) {
                    Text(
                        "First seen ${Format.day(node.firstSeenMs)} · last seen ${Format.next(node.lastSeenMs)}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Format.bandWidth(node.frequencyMhz, node.channelWidthMhz)?.let {
                    Text(
                        it,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                lastRssi?.let {
                    Text(
                        (if (forSlot) "In that scan" else "In the last scan") + " · ${Format.dbm(it)}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                if (designated.isEmpty()) {
                    Text(
                        "Not designated for a location",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        itemVerticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "Designated for",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        designated.forEach { l ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                LocationChip(l.location)
                                IconButton(
                                    onClick = {
                                        scope.launch { node.members.forEach { repo.removeBssid(l.location.id, it) } }
                                    },
                                    modifier = Modifier.size(32.dp),
                                ) {
                                    AppIcon(
                                        R.drawable.ic_close,
                                        contentDescription = "Remove from ${l.location.name}",
                                        size = 16.dp,
                                    )
                                }
                            }
                        }
                    }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    others.forEach { l ->
                        AssistChip(
                            onClick = { scope.launch { node.members.forEach { repo.addBssid(l.location.id, it) } } },
                            label = { Text("+ ${l.location.name}") },
                            leadingIcon = { LocationDot(l.location, size = 18.dp) },
                        )
                    }
                    AssistChip(
                        onClick = { creating = true },
                        label = { Text("New location…") },
                        leadingIcon = { AppIcon(R.drawable.ic_add, contentDescription = null, size = 18.dp) },
                    )
                }
            }
        }
        item(key = "nb-header") {
            SectionHeader(if (neighbours.isEmpty()) "No neighbours" else "Neighbours (${neighbours.size})")
        }
        items(neighbours, key = { "${it.a}-${it.b}" }) { e ->
            val other = g.nodes[if (e.a == i) e.b else e.a]
            ListItem(
                headlineContent = { Text(other.title()) },
                supportingContent = {
                    val name = if (other.grouped) other.shortLabel else other.bssid
                    Text("$name · %.0f m · ${e.count} together".format(e.distance))
                },
            )
        }
        item(key = "end") { HorizontalDivider(Modifier.padding(top = 8.dp, bottom = 24.dp)) }
    }
    if (creating) {
        NewLocationDialog(
            onDismiss = { creating = false },
            onConfirm = { name ->
                creating = false
                scope.launch {
                    val id = repo.add(name)
                    node.members.forEach { repo.addBssid(id, it) }
                }
            },
        )
    }
}

/** Name prompt for a new location that will hold the selected BSSID (as in LocationsScreen). */
@Composable
private fun NewLocationDialog(onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var name by remember { mutableStateOf("") }
    val trimmed = name.trim()
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("New location") },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                modifier = Modifier.fillMaxWidth().focusRequester(focus),
                label = { Text("Name") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.Words,
                    imeAction = ImeAction.Done,
                ),
                keyboardActions = KeyboardActions(onDone = { if (trimmed.isNotEmpty()) onConfirm(trimmed) }),
            )
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(trimmed) }, enabled = trimmed.isNotEmpty()) { Text("Add") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}
