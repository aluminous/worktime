package us.alumino.worktime.ui.map

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import us.alumino.worktime.data.LocationWithBssids
import us.alumino.worktime.map.EdgeLod
import us.alumino.worktime.map.FrameGeometry
import us.alumino.worktime.map.LineBatches
import us.alumino.worktime.map.MapSnapshot
import us.alumino.worktime.map.Node
import us.alumino.worktime.ui.LocationStyle
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/** Zoom (relative to fit-to-screen) at which labels switch to [longLabel]. */
internal const val LABEL_ZOOM = 2f

/** SSID first, if any, then [Node.shortLabel] ("Guest dd:69:ed"): the label when zoomed in. */
private fun Node.longLabel(): String = if (ssid.isEmpty()) shortLabel else "$ssid $shortLabel"

/** The theme colours the map is drawn in. */
internal data class MapColors(
    val edge: Color,
    val ring: Color,
    val lastScan: Color,
    val halo: Color,
    val bubbleFill: Color,
    val bubbleStroke: Color,
    val other: Color,
    val label: Color,
    val count: Color,
)

/**
 * Per-node and per-community drawing attributes of one snapshot for the current locations and
 * highlighted scan: colours, icons, sizes and orders in per-index arrays, so a frame looks nothing
 * up by BSSID. Built on the main thread when the snapshot, the locations or the scan change.
 */
internal class NodeStyles(d: MapSnapshot, locations: List<LocationWithBssids>, ringedBssids: Collection<String>, other: Color, density: Density) {
    private val g = d.graph
    private val scene = d.scene
    private val n = g.nodes.size

    /** Per location style (index): fill colour, icon colour and icon ("" for none). */
    val styleFill: IntArray
    val styleOn: IntArray
    val styleIcon: Array<String>

    /** Per node: style index of the first location designating it (or a member of its group), or -1. */
    val nodeStyle = IntArray(n) { -1 }
    /** Per node: in the highlighted (last or slot) scan. */
    val ringed = BooleanArray(n)
    /** Per node: radius in px (designated nodes with an icon at least [ICON_RADIUS]). */
    val radius = FloatArray(n)
    /** Designated nodes last, so their colour and icon stay on top in dense clusters. */
    val drawOrder: IntArray
    /** Label priority (after the selected node): ringed, designated, then most scans. */
    val labelOrder: IntArray

    /** Per community: a member is ringed. */
    val communityRinged = BooleanArray(d.communities.size)
    /** Per community: up to four location styles for its bubble's dots, most members first (-1: none). */
    val dots = IntArray(4 * d.communities.size) { -1 }
    /** Per community: its member count as text, and its bubble radius in px (grows slowly with the count). */
    val countText = Array(d.communities.size) { d.communities[it].size.toString() }
    val bubbleRadius = FloatArray(d.communities.size)

    init {
        val styleOf = HashMap<Long, Int>()
        val ids = ArrayList<Long>()
        val fills = ArrayList<Int>()
        val ons = ArrayList<Int>()
        val icons = ArrayList<String>()
        for (l in locations) {
            val loc = l.location
            for (b in l.bssids) {
                val node = d.nodeOf(b.bssid) ?: continue
                if (nodeStyle[node] >= 0) continue
                nodeStyle[node] = styleOf.getOrPut(loc.id) {
                    fills += if (loc.color == 0) other.toArgb() else loc.color
                    ons += if (loc.color == 0) Color.Black.toArgb() else LocationStyle.onColor(loc.color)
                    icons += loc.icon
                    ids += loc.id
                    fills.size - 1
                }
            }
        }
        styleFill = fills.toIntArray()
        styleOn = ons.toIntArray()
        styleIcon = icons.toTypedArray()
        for (b in ringedBssids) d.nodeOf(b)?.let { ringed[it] = true }

        val maxScans = g.nodes.maxOfOrNull { it.scans } ?: 1
        val scansLog = ln(max(maxScans, 2).toFloat())
        val iconPx = with(density) { ICON_RADIUS.toPx() }
        for (i in 0 until n) {
            var r = with(density) { (4f + 6f * ln(g.nodes[i].scans.toFloat()) / scansLog).coerceIn(4f, 10f).dp.toPx() }
            val s = nodeStyle[i]
            if (s >= 0 && styleIcon[s].isNotEmpty()) r = max(r, iconPx)
            radius[i] = r
        }
        drawOrder = (0 until n).sortedBy { nodeStyle[it] >= 0 }.toIntArray()
        labelOrder = (0 until n).sortedWith(
            compareBy<Int>({ !ringed[it] }, { nodeStyle[it] < 0 }).thenByDescending { g.nodes[it].scans }.thenBy { it },
        ).toIntArray()

        for ((c, members) in d.communities.withIndex()) {
            communityRinged[c] = members.any { ringed[it] }
            bubbleRadius[c] = with(density) { (12f + 2.5f * sqrt(members.size.toFloat())).coerceIn(14f, 30f).dp.toPx() }
            val counts = HashMap<Int, Int>()
            for (i in members) if (nodeStyle[i] >= 0) counts.merge(nodeStyle[i], 1, Int::plus)
            // Most members first, then the lower location id.
            counts.entries.sortedWith(compareByDescending<Map.Entry<Int, Int>> { it.value }.thenBy { ids[it.key] })
                .take(4).forEachIndexed { k, e -> dots[4 * c + k] = e.key }
        }
    }

    companion object {
        /** Designated nodes are drawn at least this big so their location icon fits inside. */
        val ICON_RADIUS: Dp = 8.dp
        /** Location dots along a bubble's bottom edge. */
        val DOT_RADIUS: Dp = 5.dp
    }
}

/**
 * Per-snapshot scratch the renderer reuses every frame: the edge planner and its line batches,
 * each node's label ring radius and the label cache (each node's short
 * and long label, 2i and 2i + 1, created and measured the first time it is drawn: measuring all
 * 21 k nodes of a year up front cost too much memory and main-thread time).
 */
internal class SceneScratch(val snapshot: MapSnapshot) {
    val planner = EdgeLod.Planner(snapshot.scene)
    val lines = LineBatches()
    val outer = FloatArray(snapshot.graph.nodes.size)
    val labelText = arrayOfNulls<String>(2 * snapshot.graph.nodes.size)
    val labelWidth = FloatArray(2 * snapshot.graph.nodes.size)
    /** Time spent creating and measuring labels, and how many. */
    var labelNanos = 0L
    var labelsMeasured = 0
}

/**
 * Draws a frame of the map on a native [Canvas] in this order: edges ([EdgeLod]: batched lines),
 * bubbles (member count, location dots, highlight ring), nodes (designated last, with icon, rings),
 * labels (by priority, each only where it covers no higher-priority label, node or bubble). Holds
 * one [Paint] per style, built from the theme's colours and typography so labels look as Compose
 * text did. Allocates nothing per frame; mutates only [SceneScratch].
 */
internal class MapRenderer(private val colors: MapColors, labelStyle: TextStyle, countStyle: TextStyle, density: Density) {
    private val px = density.density
    private val stroke = 1f * px
    private val labelGap = 3f * px
    private val haloPad = 2f * px
    private val labelMargin = 2f * px
    private val ringGap = 4f * px
    private val selectGap = 3f * px
    private val ringWidth = 2f * px
    private val bubbleStrokeWidth = 1.5f * px
    private val dotRadius = with(density) { NodeStyles.DOT_RADIUS.toPx() }
    private val occlusion = LabelOcclusion(cell = 48f * px)

    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = stroke
        strokeCap = Paint.Cap.BUTT
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val label = TextPaint(labelStyle, colors.label, density, Paint.Align.LEFT)
    private val count = TextPaint(countStyle, colors.count, density, Paint.Align.CENTER)
    /** Location icons inside nodes and inside bubble dots: font size 1.1 × the radius, line height = font size. */
    private val nodeGlyph = TextPaint(glyphStyle(NodeStyles.ICON_RADIUS, density), Color.Black, density, Paint.Align.CENTER)
    private val dotGlyph = TextPaint(glyphStyle(NodeStyles.DOT_RADIUS, density), Color.Black, density, Paint.Align.CENTER)
    private val halo = RectF()

    private val edgeArgb = colors.edge.toArgb()
    private val otherArgb = colors.other.toArgb()
    private val ringArgb = colors.ring.toArgb()
    private val lastScanArgb = colors.lastScan.toArgb()
    private val haloArgb = colors.halo.toArgb()
    private val bubbleFillArgb = colors.bubbleFill.toArgb()
    private val bubbleStrokeArgb = colors.bubbleStroke.toArgb()

    /**
     * A Compose [TextStyle] as a native paint: size, weight, letter spacing and colour; [height] is
     * the line height and [baseline] the baseline's offset from the top of the line, centred in
     * it as Material's text styles centre it (LineHeightStyle Center, no trim).
     */
    private class TextPaint(style: TextStyle, color: Color, density: Density, align: Paint.Align) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = with(density) { style.fontSize.toPx() }
            if (style.letterSpacing != TextUnit.Unspecified && style.letterSpacing.isSp) {
                letterSpacing = style.letterSpacing.value / style.fontSize.value
            }
            typeface = Typeface.create(Typeface.DEFAULT, style.fontWeight?.weight ?: 400, false)
            textAlign = align
            this.color = (if (style.color != Color.Unspecified) style.color else color).toArgb()
        }
        val argb = paint.color
        private val metrics = paint.fontMetricsInt
        val height: Float = ceil(
            if (style.lineHeight != TextUnit.Unspecified) with(density) { style.lineHeight.toPx() }
            else (metrics.descent - metrics.ascent).toFloat(),
        )
        val baseline: Float = (height - (metrics.descent - metrics.ascent)) / 2f - metrics.ascent
    }

    private fun glyphStyle(radius: Dp, density: Density): TextStyle {
        val size = with(density) { (radius * 1.1f).toSp() }
        return TextStyle(fontSize = size, lineHeight = size)
    }

    private fun withAlpha(argb: Int, alpha: Float): Int {
        val a = ((argb ushr 24) * alpha.coerceIn(0f, 1f) + 0.5f).toInt()
        return (argb and 0xFFFFFF) or (a shl 24)
    }

    /**
     * Draws [scratch]'s snapshot with node positions from [geometry], bubble state [expansion]
     * ([us.alumino.worktime.map.Bubbles]) and the camera (screen = offset + world × [scale]) on a
     * [width] × [height] px canvas; [selected] node or -1; [longLabels] past [LABEL_ZOOM].
     * Returns the number of edge lines drawn.
     */
    fun draw(
        canvas: Canvas,
        scratch: SceneScratch,
        styles: NodeStyles,
        geometry: FrameGeometry,
        expansion: FloatArray,
        scale: Float,
        ox: Float,
        oy: Float,
        width: Float,
        height: Float,
        selected: Int,
        longLabels: Boolean,
    ): Int {
        val d = scratch.snapshot
        val scene = d.scene
        val g = geometry
        val p = expansion

        // Edges: planned (culled, levelled, bundled) and batched by alpha.
        val lines = scratch.lines
        scratch.planner.plan(g, p, scale, ox, oy, width, height, lines)
        for (k in 0 until LineBatches.BUCKETS) {
            val floats = lines.counts[k]
            if (floats == 0) continue
            linePaint.color = withAlpha(edgeArgb, LineBatches.alphaOf(k))
            canvas.drawLines(lines.coords[k], 0, floats, linePaint)
        }

        // Bubbles, under the nodes leaving them: member count inside, up to four location dots on
        // the bottom edge; they fade out as the community expands.
        occlusion.reset(width, height)
        for (c in 0 until scene.communityCount) {
            if (p[c] >= 1f) continue
            val cx = ox + g.centroidX[c] * scale
            val cy = oy + g.centroidY[c] * scale
            val radius = styles.bubbleRadius[c]
            var r = radius
            if (cx < -r || cy < -r || cx > width + r || cy > height + r) continue
            val alpha = g.communityAppear(c) * scene.communityFade[c] * (1f - p[c])
            fill.color = withAlpha(bubbleFillArgb, alpha)
            canvas.drawCircle(cx, cy, r, fill)
            ring.color = withAlpha(bubbleStrokeArgb, alpha)
            ring.strokeWidth = bubbleStrokeWidth
            canvas.drawCircle(cx, cy, r, ring)
            count.paint.color = withAlpha(count.argb, alpha)
            canvas.drawText(styles.countText[c], cx, cy - count.height / 2f + count.baseline, count.paint)
            var dots = 0
            while (dots < 4 && styles.dots[4 * c + dots] >= 0) dots++
            if (dots > 0) {
                // Neighbouring dots overlap a little, centred on the bottom of the circle.
                val step = (1.8f * dotRadius) / r
                for (k in 0 until dots) {
                    val s = styles.dots[4 * c + k]
                    val angle = (PI / 2).toFloat() + (k - (dots - 1) / 2f) * step
                    val x = cx + cos(angle) * r
                    val y = cy + sin(angle) * r
                    fill.color = withAlpha(styles.styleFill[s], alpha)
                    canvas.drawCircle(x, y, dotRadius, fill)
                    ring.color = withAlpha(bubbleFillArgb, alpha)
                    ring.strokeWidth = stroke
                    canvas.drawCircle(x, y, dotRadius, ring)
                    if (styles.styleIcon[s].isNotEmpty()) {
                        dotGlyph.paint.color = withAlpha(styles.styleOn[s], alpha)
                        canvas.drawText(styles.styleIcon[s], x, y - dotGlyph.height / 2f + dotGlyph.baseline, dotGlyph.paint)
                    }
                }
                r += dotRadius
            }
            if (styles.communityRinged[c]) {
                r = max(r, radius + ringGap)
                ring.color = withAlpha(lastScanArgb, alpha)
                ring.strokeWidth = ringWidth
                canvas.drawCircle(cx, cy, radius + ringGap, ring)
            }
            occlusion.addCircle(cx, cy, r)
        }

        // Nodes; [outer] keeps each fully expanded node's outermost ring radius for the labels
        // (-1 = no label). Nodes of an expanding community grow and fade in.
        val outer = scratch.outer
        outer.fill(-1f)
        for (i in styles.drawOrder) {
            val c = scene.communityOf[i]
            val pc = p[c]
            if (pc <= 0f) continue
            val grow = g.appear(i) * pc
            if (grow <= 0f) continue
            val x = ox + (if (pc >= 1f) g.x(i) else g.centroidX[c] + (g.x(i) - g.centroidX[c]) * pc) * scale
            val y = oy + (if (pc >= 1f) g.y(i) else g.centroidY[c] + (g.y(i) - g.centroidY[c]) * pc) * scale
            val radius = styles.radius[i] * grow
            if (x < -radius || y < -radius || x > width + radius || y > height + radius) continue
            val s = styles.nodeStyle[i]
            val alpha = grow * scene.nodeFade[i]
            fill.color = withAlpha(if (s >= 0) styles.styleFill[s] else otherArgb, alpha)
            canvas.drawCircle(x, y, radius, fill)
            if (s >= 0 && styles.styleIcon[s].isNotEmpty()) {
                nodeGlyph.paint.color = withAlpha(styles.styleOn[s], alpha)
                canvas.drawText(styles.styleIcon[s], x, y - nodeGlyph.height / 2f + nodeGlyph.baseline, nodeGlyph.paint)
            }
            // Seen in the highlighted scan: a primary ring just outside the node; the selection ring goes outside that.
            var r = radius
            if (styles.ringed[i]) {
                r = radius + ringGap
                ring.color = withAlpha(lastScanArgb, grow)
                ring.strokeWidth = ringWidth
                canvas.drawCircle(x, y, r, ring)
            }
            if (i == selected) {
                r += selectGap
                ring.color = ringArgb
                ring.strokeWidth = ringWidth
                canvas.drawCircle(x, y, r, ring)
            }
            if (pc == 1f) outer[i] = r
        }

        // Every node carries its BSSID; colour and icon carry the location. A label is drawn only
        // where it covers no higher-priority label or node; it reappears on zooming in.
        if (selected >= 0) drawLabel(canvas, scratch, selected, g, scale, ox, oy, longLabels)
        for (i in styles.labelOrder) if (i != selected) drawLabel(canvas, scratch, i, g, scale, ox, oy, longLabels)
        return lines.lines
    }

    private fun drawLabel(canvas: Canvas, scratch: SceneScratch, i: Int, g: FrameGeometry, scale: Float, ox: Float, oy: Float, longLabels: Boolean) {
        val r = scratch.outer[i]
        if (r < 0f) return
        val x = ox + g.x(i) * scale
        val y = oy + g.y(i) * scale
        occlusion.addCircle(x, y, r, owner = i)
        val node = scratch.snapshot.graph.nodes[i]
        val k = if (longLabels && node.ssid.isNotEmpty()) 2 * i + 1 else 2 * i
        var text = scratch.labelText[k]
        if (text == null) {
            val start = System.nanoTime()
            text = if (k % 2 == 1) node.longLabel() else node.shortLabel
            scratch.labelText[k] = text
            scratch.labelWidth[k] = ceil(label.paint.measureText(text))
            scratch.labelNanos += System.nanoTime() - start
            scratch.labelsMeasured++
        }
        val left = x + r + labelGap - haloPad
        val right = x + r + labelGap + scratch.labelWidth[k] + haloPad
        val top = y - label.height / 2f
        val bottom = top + label.height
        if (occlusion.hits(left - labelMargin, top - labelMargin, right + labelMargin, bottom + labelMargin, owner = i)) return
        occlusion.addRect(left, top, right, bottom)
        val grow = g.appear(i)
        // Translucent halo keeps labels legible over edges and neighbouring nodes.
        fill.color = withAlpha(haloArgb, grow)
        halo.set(left, top, right, bottom)
        canvas.drawRoundRect(halo, haloPad * 2, haloPad * 2, fill)
        label.paint.color = withAlpha(label.argb, grow * scratch.snapshot.scene.nodeFade[i])
        canvas.drawText(text, x + r + labelGap, top + label.baseline, label.paint)
    }
}
