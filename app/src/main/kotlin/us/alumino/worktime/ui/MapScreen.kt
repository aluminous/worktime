package us.alumino.worktime.ui

import android.animation.ValueAnimator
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
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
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
import us.alumino.worktime.map.CoGraph
import us.alumino.worktime.map.Cooccurrence
import us.alumino.worktime.map.Layout
import us.alumino.worktime.map.LayoutStore
import us.alumino.worktime.map.MapLayout
import us.alumino.worktime.map.Node
import us.alumino.worktime.map.SolvedLayout
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

/** The graph and its per-component layouts; packing to the canvas happens in [MapCanvas]. */
private class MapData(val graph: CoGraph, val solved: SolvedLayout)

/** Packed positions (metres) by BSSID: what [Layout.align] fits a new solve to. */
private fun MapLayout.positions(g: CoGraph): Map<String, Pair<Float, Float>> =
    g.nodes.indices.associate { g.nodes[it].bssid to (x(it) to y(it)) }

/** The last three octets of the BSSID ("dd:69:ed"): every node's label. */
private fun Node.shortLabel(): String = bssid.takeLast(8)

/** SSID first, if any, then the short BSSID ("Guest dd:69:ed"): the label when zoomed in. */
private fun Node.longLabel(): String = if (ssid.isEmpty()) shortLabel() else "$ssid ${shortLabel()}"

/** Zoom (relative to fit-to-screen) at which labels switch to [longLabel]. */
private const val LABEL_ZOOM = 2f

/** Duration of the move from one layout to the next. */
private const val MOVE_MS = 600

private fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t
private fun lerp(a: Offset, b: Offset, t: Float) = a + (b - a) * t

/**
 * Experimental map of every BSSID in the sightings window: access points heard
 * together are drawn close, groups never heard together are drawn apart.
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
    var data by remember { mutableStateOf<MapData?>(null) }
    var loading by remember { mutableStateOf(true) }
    var failed by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<Int?>(null) }

    LaunchedEffect(generation) {
        loading = true
        try {
            val rows = App.instance.db.sightingDao().sightingsSince(Sightings.windowStartMs())
            val old = data
            // O(k²) pairs per scan and O(n²) per layout iteration: keep it off the main thread.
            data = withContext(Dispatchers.Default) {
                val graph = Cooccurrence.build(rows, grouping)
                val stored = store.load()
                // Turn each group to match the picture on screen (or the stored one), so a
                // recompute from MDS does not come out rotated or mirrored.
                val previous = old?.let { Layout.pack(it.solved, 1.0).positions(it.graph) }
                    ?: stored.mapValues { (_, p) -> p.x.toFloat() to p.y.toFloat() }
                val solved = Layout.align(previous, Layout.solve(graph, stored))
                // Stored positions only matter within a component, so any packing will do.
                store.save(graph, Layout.pack(solved, 1.0))
                MapData(graph, solved)
            }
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
                    body = "The map is built from the networks that scheduled scans saw in the last " +
                        "${Sightings.WINDOW_DAYS} days. A network needs to show up in two scans.",
                )
                else -> {
                    Summary(d, loading)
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
                if (groups == 1) "1 group" else "$groups groups",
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
    // Designated nodes are drawn last, so their colour and icon stay on top in dense clusters.
    val order = remember(g, locationOf) { g.nodes.indices.sortedBy { g.nodes[it].bssid in locationOf } }
    val edgeColor = MaterialTheme.colorScheme.onSurfaceVariant
    val ringColor = MaterialTheme.colorScheme.onSurface
    val lastScanColor = MaterialTheme.colorScheme.primary
    val haloColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.8f)
    val labelStyle = MaterialTheme.typography.labelSmall.copy(color = MaterialTheme.colorScheme.onSurface)
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    // Both labels of every node, measured once per graph rather than per frame.
    val labels = remember(g, measurer, labelStyle) {
        g.nodes.map { n ->
            val short = measurer.measure(n.shortLabel(), labelStyle)
            short to if (n.ssid.isEmpty()) short else measurer.measure(n.longLabel(), labelStyle)
        }
    }
    // Designated nodes are drawn at least this big so their location icon fits inside.
    val iconRadius = 8.dp
    // Location id -> fill colour and its icon, measured once in the on-colour.
    val styles = remember(locationOf, measurer, density, other) {
        val fontSize = with(density) { (iconRadius * 1.1f).toSp() }
        locationOf.values.distinctBy { it.id }.associate { loc ->
            val fill = if (loc.color == 0) other else Color(loc.color)
            val on = if (loc.color == 0) Color.Black else Color(LocationStyle.onColor(loc.color))
            val glyph = loc.icon.takeIf { it.isNotEmpty() }?.let {
                measurer.measure(it, TextStyle(color = on, fontSize = fontSize, lineHeight = fontSize))
            }
            loc.id to (fill to glyph)
        }
    }

    Canvas(
        modifier
            .onSizeChanged { size = it }
            .pointerInput(l) {
                detectTransformGestures { centroid, pan, zoom, _ ->
                    val next = (scale * zoom).coerceIn(fitScale * 0.5f, fitScale * 50f)
                    val z = next / scale
                    offset = centroid - (centroid - offset) * z + pan
                    scale = next
                }
            }
            .pointerInput(l) {
                detectTapGestures { pos ->
                    val limit = 24.dp.toPx()
                    var best = -1
                    var bestDist = limit
                    for (i in g.nodes.indices) {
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
        val t = progress.value
        val moving = t < 1f
        // World position of node i at this frame of the move; taps use the final ones.
        fun world(i: Int): Offset {
            val end = Offset(l.x(i), l.y(i))
            if (!moving) return end
            return from[g.nodes[i].bssid]?.let { lerp(it, end, t) } ?: end
        }
        // New nodes (and their edges) grow and fade in; everything else is fully drawn.
        fun appear(i: Int) = if (moving && g.nodes[i].bssid !in from) t else 1f
        fun at(i: Int) = world(i).let { Offset(offset.x + it.x * scale, offset.y + it.y * scale) }
        val stroke = 1.dp.toPx()
        for (e in g.edges) {
            val alpha = (0.15f + 0.6f * e.weight.toFloat()).coerceAtMost(1f) * min(appear(e.a), appear(e.b))
            drawLine(
                edgeColor.copy(alpha = alpha),
                at(e.a),
                at(e.b),
                strokeWidth = stroke,
            )
        }
        val longLabels = scale / fitScale >= LABEL_ZOOM
        val scansLog = ln(max(maxScans, 2).toFloat())
        for (i in order) {
            val node = g.nodes[i]
            val c = at(i)
            val loc = locationOf[node.bssid]
            val style = loc?.let { styles[it.id] }
            val grow = appear(i)
            if (grow <= 0f) continue
            var radius = (4f + 6f * ln(node.scans.toFloat()) / scansLog).coerceIn(4f, 10f).dp.toPx()
            if (style?.second != null) radius = max(radius, iconRadius.toPx())
            radius *= grow
            if (c.x < -radius || c.y < -radius || c.x > size.width + radius || c.y > size.height + radius) continue
            drawCircle(style?.first ?: other, radius, c, alpha = grow)
            style?.second?.let { g ->
                drawText(g, topLeft = Offset(c.x - g.size.width / 2f, c.y - g.size.height / 2f), alpha = grow)
            }
            // Seen in the last scan: a primary ring just outside the node; the selection ring goes outside that.
            var outer = radius
            if (node.bssid in lastScan) {
                outer = radius + 4.dp.toPx()
                drawCircle(lastScanColor, outer, c, alpha = grow, style = Stroke(2.dp.toPx()))
            }
            if (i == selected) {
                outer += 3.dp.toPx()
                drawCircle(ringColor, outer, c, style = Stroke(2.dp.toPx()))
            }
            // Every node carries its BSSID; colour and icon carry the location.
            run {
                val text = labels[i].let { if (longLabels) it.second else it.first }
                val topLeft = Offset(c.x + outer + 3.dp.toPx(), c.y - text.size.height / 2f)
                // Translucent halo keeps labels legible over edges and neighbouring nodes.
                val pad = 2.dp.toPx()
                drawRoundRect(
                    haloColor,
                    topLeft = Offset(topLeft.x - pad, topLeft.y),
                    size = Size(text.size.width + 2 * pad, text.size.height.toFloat()),
                    cornerRadius = CornerRadius(pad * 2),
                    alpha = grow,
                )
                drawText(text, topLeft = topLeft, alpha = grow)
            }
        }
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
