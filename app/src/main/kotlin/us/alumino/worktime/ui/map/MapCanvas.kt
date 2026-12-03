package us.alumino.worktime.ui.map

import android.animation.ValueAnimator
import android.os.SystemClock
import android.util.Log
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import us.alumino.worktime.TAG
import us.alumino.worktime.data.LocationWithBssids
import us.alumino.worktime.map.Bubbles
import us.alumino.worktime.map.FrameGeometry
import us.alumino.worktime.map.Layout
import us.alumino.worktime.map.MapSnapshot
import us.alumino.worktime.map.TourPath
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Duration of the move from one layout to the next. */
private const val MOVE_MS = 600

/** Compose's FastOutSlowIn as a [Bubbles.Ease]. */
private val EASE = Bubbles.Ease { FastOutSlowInEasing.transform(it) }

/**
 * What the canvas draws for one snapshot packed to one canvas shape: the frame geometry (node
 * positions, community circles; mid-move during a layout change), the bubble state and the
 * renderer's per-snapshot scratch. A new canvas shape keeps all three (positions snap); a new
 * snapshot gets new ones, with the bubble state inherited ([Bubbles.inherit]) and [from] the
 * positions its nodes were drawn at (NaN: new to the map), which it moves from if [animated].
 */
private class Drawn(
    val snapshot: MapSnapshot,
    val geometry: FrameGeometry,
    val bubbles: Bubbles,
    val scratch: SceneScratch,
    val from: FloatArray?,
    val animated: Boolean,
    /** The filter ([MapCanvas]'s focus) of [snapshot]. */
    val focus: String?,
    /** [snapshot] applies a new filter: the camera moves to the fit even if zoomed in. */
    val refit: Boolean,
) {
    /** The camera has been moved for [from] (once, even if the canvas size changes later). */
    var handled = false
}

/**
 * A layout move in progress, advanced by the frame loop: positions go from where they were drawn to
 * the new layout. The camera follows: if the view was at fit it glides to the new fit; otherwise
 * it keeps [anchor] (the node nearest the screen centre) where it is on screen, so a background
 * refresh while zoomed in moves the map under the view instead of throwing the view away.
 */
private class Move(
    val anchor: Int,
    val s0: Float, val ox0: Float, val oy0: Float,
    // The target view: retargeted when the canvas changes size mid-glide (see the fit effect).
    var s1: Float, var ox1: Float, var oy1: Float,
) {
    var startNanos = -1L
}

/** What wakes the frame loop (a value per change: compared, not identity). */
private data class Wake(val scale: Float, val moves: Int, val selectedCommunity: Int)

/**
 * Pan/zoom canvas in world metres. Positions are transformed by hand rather than via
 * graphicsLayer so node radii, strokes and labels keep their dp size at any zoom.
 *
 * Rendering-only density reductions (zooming in always shows everything): a community that is small
 * on screen collapses into a bubble ([Bubbles]), edges beyond the frame's line budget thin out by
 * level ([us.alumino.worktime.map.EdgeLod]), and a label is drawn only where it covers no
 * higher-priority label or node ([MapRenderer]).
 *
 * State: the camera (scale, offset; written by gestures, bubble taps, the move and the tour) and
 * [Drawn]. Animations (bubble transitions, layout moves) are advanced by one frame loop that runs
 * only while something animates and bumps a tick the draw reads; the draw itself only reads state.
 *
 * [focus] names the filter [d] is drawn with (MapScreen's "Show only connected", null for the full
 * map): a new snapshot with a new non-null focus ends with the camera at its fit even when zoomed in.
 */
@Composable
internal fun MapCanvas(
    d: MapSnapshot,
    locations: List<LocationWithBssids>,
    highlighted: List<String>,
    other: Color,
    selected: Int?,
    onSelect: (Int) -> Unit,
    openedAt: Long,
    modifier: Modifier = Modifier,
    focus: String? = null,
) {
    val scene = d.scene
    val n = scene.nodeCount
    val density = LocalDensity.current
    var size by remember { mutableStateOf(IntSize.Zero) }
    // Packed to the canvas shape; only this cheap step re-runs on rotation or fold.
    val aspect = if (size.width > 0 && size.height > 0) size.width.toDouble() / size.height else 1.0
    val l = remember(d, aspect) { Layout.pack(d.solved, aspect) }

    // Camera: screen = offset + world * scale (px per metre).
    var scale by remember { mutableFloatStateOf(0f) }
    var ox by remember { mutableFloatStateOf(0f) }
    var oy by remember { mutableFloatStateOf(0f) }
    var fitScale by remember { mutableFloatStateOf(1f) }
    val fit = remember { FloatArray(2) } // the fit view's offset
    val collapsePx = with(density) { Bubbles.COLLAPSE_DP.dp.toPx() }
    val expandPx = with(density) { Bubbles.EXPAND_DP.dp.toPx() }
    val animate = ValueAnimator.areAnimatorsEnabled()
    // The selected node's community never collapses.
    val selectedCommunity = selected?.takeIf { it < n }?.let { scene.communityOf[it] } ?: -1
    val selectedCommunityState = rememberUpdatedState(selectedCommunity)

    var tick by remember { mutableIntStateOf(0) } // bumped when the frame loop changed something drawn
    var moves by remember { mutableIntStateOf(0) } // bumped when a move starts, to wake the frame loop
    val previous = remember { arrayOfNulls<Drawn>(1) } // what was drawn last (not state: read once per layout)
    val move = remember { arrayOfNulls<Move>(1) }

    val drawn = remember(d, l) {
        val prev = previous[0]
        val same = prev?.snapshot === d
        val geometry = if (same) prev.geometry else FrameGeometry(scene)
        val bubbles = if (same) prev.bubbles else Bubbles(scene).also { b ->
            if (prev != null) b.inherit(prev.bubbles, Bubbles.ancestry(prev.snapshot, d))
        }
        // A new snapshot starts from the drawn positions (NaN for nodes new to the map, which fade
        // in); it moves from there unless animations are off.
        val from = if (prev != null && !same) {
            FloatArray(2 * n).also { s ->
                for (i in 0 until n) {
                    val old = prev.snapshot.indexOf(d.graph.nodes[i].bssid)
                    s[2 * i] = if (old == null) Float.NaN else prev.geometry.x(old)
                    s[2 * i + 1] = if (old == null) Float.NaN else prev.geometry.y(old)
                }
            }
        } else null
        geometry.setLayout(l.points, from.takeIf { animate })
        // Decide bubbles before the first draw of a new snapshot (the camera, if any, is unchanged).
        val s = Snapshot.withoutReadObservation { scale }
        if (s > 0f) bubbles.update(System.nanoTime(), s, geometry, collapsePx, expandPx, selectedCommunity, animate, EASE)
        // Applying a filter (a new focus) fits the camera to it; a background refresh of the same
        // filter, or clearing it, keeps the usual anchor / glide behaviour.
        val refit = from != null && focus != null && focus != prev?.focus
        Drawn(d, geometry, bubbles, if (same) prev.scratch else SceneScratch(d), from, from != null && animate, focus, refit)
            .also { previous[0] = it }
    }
    val geometry = drawn.geometry
    val bubbles = drawn.bubbles

    /** One frame of animation at [now]: the move, then the bubbles. True while anything still animates. */
    fun step(now: Long): Boolean {
        var changed = false
        move[0]?.let { m ->
            if (m.startNanos < 0) m.startNanos = now
            val f = ((now - m.startNanos) / (MOVE_MS * 1e6f)).coerceIn(0f, 1f)
            val t = EASE.at(f)
            if (m.anchor >= 0) {
                // Keep the anchor node still on screen while the map moves under it.
                val x0 = geometry.x(m.anchor)
                val y0 = geometry.y(m.anchor)
                geometry.update(t)
                ox -= (geometry.x(m.anchor) - x0) * scale
                oy -= (geometry.y(m.anchor) - y0) * scale
            } else {
                // The view glides from wherever it was to the new fit.
                geometry.update(t)
                scale = m.s0 + (m.s1 - m.s0) * t
                ox = m.ox0 + (m.ox1 - m.ox0) * t
                oy = m.oy0 + (m.oy1 - m.oy0) * t
            }
            if (f >= 1f) move[0] = null
            changed = true
        }
        if (scale > 0f && bubbles.update(now, scale, geometry, collapsePx, expandPx, selectedCommunityState.value, animate, EASE)) {
            changed = true
        }
        if (changed) tick++
        return move[0] != null || bubbles.animating
    }

    // A new layout: fit the camera to it. A new snapshot moves in (or snaps, without animations);
    // a new canvas shape snaps to the new fit.
    LaunchedEffect(drawn, size) {
        if (size == IntSize.Zero || n == 0) return@LaunchedEffect
        val bounds = FloatArray(4)
        geometry.bounds(bounds)
        val w = max(bounds[2] - bounds[0], 10f)
        val h = max(bounds[3] - bounds[1], 10f)
        val s = 0.85f * min(size.width / w, size.height / h)
        val fx = size.width / 2f - (bounds[0] + bounds[2]) / 2f * s
        val fy = size.height / 2f - (bounds[1] + bounds[3]) / 2f * s
        val wasFit = drawn.refit || scale == 0f || (abs(scale / fitScale - 1f) < 1e-3f && abs(ox - fit[0]) < 1f && abs(oy - fit[1]) < 1f)
        val from = drawn.from
        if (from != null && !drawn.handled) {
            drawn.handled = true
            // Zoomed in, the node nearest the centre of the view stays put on screen.
            val anchor = if (wasFit) -1 else anchorNode(from, (size.width / 2f - ox) / scale, (size.height / 2f - oy) / scale)
            when {
                drawn.animated -> {
                    move[0] = Move(anchor, scale, ox, oy, s, fx, fy)
                    moves++
                }
                anchor >= 0 -> {
                    ox -= (geometry.x(anchor) - from[2 * anchor]) * scale
                    oy -= (geometry.y(anchor) - from[2 * anchor + 1]) * scale
                }
                else -> {
                    scale = s
                    ox = fx
                    oy = fy
                }
            }
        } else {
            val m = move[0]
            if (m != null && m.anchor < 0) {
                // A glide to the fit is under way (e.g. the filter bar appeared or went with the new
                // snapshot, resizing the canvas): let it end at the fit of the new size.
                m.s1 = s
                m.ox1 = fx
                m.oy1 = fy
            } else {
                scale = s
                ox = fx
                oy = fy
            }
        }
        fitScale = s
        fit[0] = fx
        fit[1] = fy
        if (!bubbles.ready) bubbles.update(System.nanoTime(), scale, geometry, collapsePx, expandPx, selectedCommunity, animate, EASE)
    }

    // The frame loop: runs while something animates, woken by camera, selection or move changes.
    LaunchedEffect(drawn) {
        snapshotFlow { Wake(scale, moves, selectedCommunityState.value) }.collect {
            do {
                val more = withFrameNanos { step(it) }
            } while (more)
        }
    }

    val scope = rememberCoroutineScope()
    var zoomJob by remember { mutableStateOf<Job?>(null) }
    val colors = MapColors(
        edge = MaterialTheme.colorScheme.onSurfaceVariant,
        ring = MaterialTheme.colorScheme.onSurface,
        lastScan = MaterialTheme.colorScheme.primary,
        halo = MaterialTheme.colorScheme.surface.copy(alpha = 0.8f),
        bubbleFill = MaterialTheme.colorScheme.surfaceVariant,
        bubbleStroke = MaterialTheme.colorScheme.outline,
        other = other,
        label = MaterialTheme.colorScheme.onSurface,
        count = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    val labelStyle = MaterialTheme.typography.labelSmall
    val countStyle = MaterialTheme.typography.labelMedium
    val renderer = remember(colors, labelStyle, countStyle, density) {
        MapRenderer(colors, labelStyle, countStyle, density)
    }
    val styles = remember(d, locations, highlighted, other, density) { NodeStyles(d, locations, highlighted, other, density) }

    // --- Benchmark tour (MapTour): idle unless requested. Moves the camera frame by frame as
    // gestures would; the draw lambda reports its duration and lines to [tour].
    val tour = remember { MapTour.Recorder() }
    LaunchedEffect(drawn, size) {
        MapTour.requested.collect {
            if (size == IntSize.Zero || n == 0) return@collect
            zoomJob?.cancel()
            val bounds = FloatArray(4)
            geometry.bounds(bounds)
            val fitView = TourPath.View((bounds[0] + bounds[2]) / 2f, (bounds[1] + bounds[3]) / 2f, fitScale)
            val tourFocus = TourPath.focus(scene, geometry, size.width.toFloat(), fitScale * 0.5f, fitScale * 50f)
            val start = SystemClock.elapsedRealtime()
            tour.start()
            try {
                for (frame in 0 until TourPath.FRAMES) {
                    withFrameNanos { }
                    val v = TourPath.view(frame, fitView, tourFocus, fitScale * 50f, bounds[0], bounds[2], size.width.toFloat())
                    tour.frame = frame
                    scale = v.scale
                    ox = size.width / 2f - v.x * v.scale
                    oy = size.height / 2f - v.y * v.scale
                }
                withFrameNanos { } // the last view's draw
            } finally {
                tour.finish(SystemClock.elapsedRealtime() - start)
            }
        }
    }
    // --- end of benchmark tour

    // Timed (map-perf): from the screen opening to its first drawn map, and the first frame's labels.
    // A plain array: a state write in the draw lambda would invalidate it again.
    val firstDrawLogged = remember { BooleanArray(2) }

    Canvas(
        modifier
            .clipToBounds()
            .onSizeChanged { size = it }
            .pointerInput(drawn) {
                detectTransformGestures { centroid, pan, zoom, _ ->
                    zoomJob?.cancel()
                    val next = (scale * zoom).coerceIn(fitScale * 0.5f, fitScale * 50f)
                    val z = next / scale
                    ox = centroid.x - (centroid.x - ox) * z + pan.x
                    oy = centroid.y - (centroid.y - oy) * z + pan.y
                    scale = next
                }
            }
            .pointerInput(drawn) {
                detectTapGestures { pos ->
                    // Bubbles first, the nearest whose tap target (larger than small bubbles) holds
                    // the tap: it zooms until the community fills most of the width, which takes it
                    // past the expand threshold.
                    var bubble = -1
                    var bubbleDist = Float.MAX_VALUE
                    for (c in 0 until scene.communityCount) {
                        if (!bubbles.isBubble(c)) continue
                        val dx = ox + geometry.centroidX[c] * scale - pos.x
                        val dy = oy + geometry.centroidY[c] * scale - pos.y
                        val dist = sqrt(dx * dx + dy * dy)
                        if (dist <= Bubbles.hitRadiusDp(scene.communitySize(c)).dp.toPx() && dist < bubbleDist) {
                            bubble = c
                            bubbleDist = dist
                        }
                    }
                    if (bubble >= 0) {
                        val wx = geometry.circleX[bubble]
                        val wy = geometry.circleY[bubble]
                        val s0 = scale
                        val s1 = Bubbles.zoomScale(geometry.circleR[bubble], size.width.toFloat(), fitScale * 0.5f, fitScale * 50f)
                        val cx0 = ox + wx * s0
                        val cy0 = oy + wy * s0
                        zoomJob?.cancel()
                        zoomJob = scope.launch {
                            Animatable(0f).animateTo(1f, tween(MOVE_MS, easing = FastOutSlowInEasing)) {
                                val s = s0 + (s1 - s0) * value
                                scale = s
                                ox = cx0 + (size.width / 2f - cx0) * value - wx * s
                                oy = cy0 + (size.height / 2f - cy0) * value - wy * s
                            }
                        }
                        return@detectTapGestures
                    }
                    val limit = 24.dp.toPx()
                    var best = -1
                    var bestDist = limit
                    for (i in 0 until n) {
                        if (bubbles.isBubble(scene.communityOf[i])) continue
                        val dx = ox + geometry.x(i) * scale - pos.x
                        val dy = oy + geometry.y(i) * scale - pos.y
                        val dist = sqrt(dx * dx + dy * dy)
                        if (dist <= bestDist) {
                            best = i
                            bestDist = dist
                        }
                    }
                    if (best >= 0) onSelect(best)
                }
            },
    ) {
        tick // read: redraw when the frame loop changed something
        val s = scale
        if (s == 0f || !bubbles.ready) return@Canvas
        if (!firstDrawLogged[0]) {
            firstDrawLogged[0] = true
            Log.i(TAG, "map: first draw ${SystemClock.elapsedRealtime() - openedAt} ms after opening · $n nodes")
        }
        val tourStart = if (tour.frame >= 0) System.nanoTime() else 0L
        val lines = renderer.draw(
            drawContext.canvas.nativeCanvas, drawn.scratch, styles, geometry, bubbles.expansion,
            s, ox, oy, this.size.width, this.size.height, selected ?: -1, s / fitScale >= LABEL_ZOOM,
        )
        if (tourStart != 0L) tour.record(System.nanoTime() - tourStart, lines)
        if (!firstDrawLogged[1]) {
            firstDrawLogged[1] = true
            Log.i(
                TAG,
                "map: labels ${drawn.scratch.labelNanos / 1_000_000} ms on the main thread in the first frame · " +
                    "${drawn.scratch.labelsMeasured} of $n nodes measured",
            )
        }
    }
}

/** Among nodes that were on the map before ([start] not NaN), the one starting nearest world point ([x], [y]). */
private fun anchorNode(start: FloatArray, x: Float, y: Float): Int {
    var best = -1
    var bestD = Float.MAX_VALUE
    for (i in 0 until start.size / 2) {
        val sx = start[2 * i]
        if (sx.isNaN()) continue
        val dx = sx - x
        val dy = start[2 * i + 1] - y
        val dd = dx * dx + dy * dy
        if (dd < bestD) {
            best = i
            bestD = dd
        }
    }
    return best
}
