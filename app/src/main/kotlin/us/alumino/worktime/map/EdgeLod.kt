package us.alumino.worktime.map

import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * How the map chooses which edges to draw in a frame: edge levels of detail under a line budget.
 *
 * **Levels** ([levels]): every node ranks its incident edges by [Edge.weight] (descending; ties:
 * shorter [Edge.distance], then the lower other endpoint), and an edge's level is the better of its
 * two ranks, `min(rank at a, rank at b)`. The edges below level K are the union of every node's K
 * strongest edges: local-rank sparsification (Satuluri, Parthasarathy, Ruan, "Local graph
 * sparsification for scalable clustering", SIGMOD 2011, which ranks by neighbourhood Jaccard
 * similarity; [Edge.weight] is a Jaccard index of scan sets, damped for few scans). Two properties
 * follow and the drawing relies on them:
 * - nesting: the level < K subgraph is contained in the level < K + 1 subgraph, so raising K only
 *   adds edges and a level can be faded in on top of the ones below;
 * - each node adds at most one edge per level, so `#edges(level < K) ≤ K · nodes`, and every node
 *   keeps its K strongest edges: dense groups thin out evenly instead of losing whole regions, and
 *   sparse ones (chains, a node with two neighbours) keep all of theirs.
 *
 * **Per frame** ([Planner.plan]): the candidates are the edges drawn individually (inside expanded
 * communities, between expanded ones, and everything touching a community mid-transition); they are
 * culled against the viewport and counted by level. The cutoff is fractional: `Kf` = the whole levels
 * whose cumulative count fits [EDGE_BUDGET], plus the share of the next level that still fits. Edges
 * below `floor(Kf)` are drawn at full strength, those at level `floor(Kf)` at alpha × `Kf − level`, so
 * the total alpha drawn equals the budget and panning (which changes the visible counts a little each
 * frame) fades the marginal level rather than popping it. Zoomed in, all candidates fit: every edge in
 * view is drawn, so the density of a group stays visible. Lines into collapsed bubbles are bundled
 * ([MapScene]): one line stands for the edges between a node and a bubble (or two bubbles), at the
 * lowest level among them, and counts against the budget like an edge. A bundled line stops
 * [Bubbles.RIM_GAP_DP] short of each bubble's rim ([Bubbles.radiusDp]), so overlapping bubbles and
 * the lines between them stay apart; with no room left between two rims it is not drawn (nor
 * counted). Its width grows with the edges it stands for ([widthClass]); individual edges are 1 dp.
 *
 * The planner writes lines in screen pixels into [LineBatches], one batch per width class and
 * quantised alpha, which the renderer draws with one `drawLines` call each. Nothing here allocates
 * once the scratch buffers have grown to the largest frame.
 */
object EdgeLod {
    /**
     * Lines drawn per frame. Chosen on the emulator (fast build, `-gpu host`, `real` tour; docs/map-perf.md,
     * "Draw time against lines"): recording stays near 1 ms at any budget, but render-thread and GPU
     * time grows with the lines, by about 0.5 ms per 1 000 on the emulator; up to 8 000 the tour stays
     * at ~2 % janky frames, 16 000 doubles that and 32 000 reaches 14 %. At 8 000 a dense place is
     * still visibly dense at mid zoom and nearly whole when zoomed in further (the tour's deepest view
     * has ~9 000 edges in view). Tune on the phone with the tour's `lines` and gfxinfo numbers.
     */
    const val EDGE_BUDGET = 8_000

    /**
     * Width classes of lines: class k is [widthDp] k wide. Individual edges are class 0 (1 dp); a
     * bundled line standing for n edges is class round(log2 n), capped, so width says how many
     * edges and alpha how strong the strongest is. Five classes keep the batches few.
     */
    const val WIDTH_CLASSES = 5

    /** Width class of a line standing for [edges] edges: round(log2 [edges]), at most [WIDTH_CLASSES] − 1. */
    fun widthClass(edges: Int): Int {
        if (edges <= 1) return 0
        val floor = 31 - Integer.numberOfLeadingZeros(edges)
        // Round in log space: up once edges ≥ 2^(floor + ½), i.e. edges² ≥ 2^(2·floor + 1).
        val k = if (edges.toLong() * edges >= 1L shl (2 * floor + 1)) floor + 1 else floor
        return min(k, WIDTH_CLASSES - 1)
    }

    /** Stroke width in dp of width class [k]: 1 dp, plus 0.75 dp per doubling of the edges, up to 4 dp. */
    fun widthDp(k: Int): Float = 1f + 0.75f * k

    /**
     * Level of every edge ([a], [b] endpoints; [weight], [distance] as in [Edge]) among [nodeCount]
     * nodes: `min(rank at a, rank at b)`, ranks from 0. Deterministic: depends only on the arguments.
     */
    fun levels(nodeCount: Int, a: IntArray, b: IntArray, weight: DoubleArray, distance: DoubleArray): IntArray {
        val m = a.size
        val start = IntArray(nodeCount + 1)
        for (e in 0 until m) {
            start[a[e] + 1]++
            start[b[e] + 1]++
        }
        for (i in 0 until nodeCount) start[i + 1] += start[i]
        val incident = IntArray(2 * m)
        val next = start.copyOf()
        for (e in 0 until m) {
            incident[next[a[e]]++] = e
            incident[next[b[e]]++] = e
        }
        val level = IntArray(m) { Int.MAX_VALUE }
        val buffer = IntArray((0 until nodeCount).maxOfOrNull { start[it + 1] - start[it] } ?: 0)
        for (v in 0 until nodeCount) {
            val from = start[v]
            val to = start[v + 1]
            // Stronger first; ties: nearer, then the lower other endpoint (unique per incident edge).
            sortIndices(incident, from, to, buffer) { e, f ->
                val byWeight = weight[f].compareTo(weight[e])
                if (byWeight != 0) return@sortIndices byWeight
                val byDistance = distance[e].compareTo(distance[f])
                if (byDistance != 0) return@sortIndices byDistance
                (a[e] + b[e] - v).compareTo(a[f] + b[f] - v)
            }
            for (k in from until to) level[incident[k]] = min(level[incident[k]], k - from)
        }
        return level
    }

    /** Stable merge sort of [xs] in [from, to) by [compare], using [buffer] (at least to − from long). */
    private inline fun sortIndices(xs: IntArray, from: Int, to: Int, buffer: IntArray, crossinline compare: (Int, Int) -> Int) {
        var width = 1
        val n = to - from
        while (width < n) {
            var lo = 0
            while (lo < n - width) {
                val mid = lo + width
                val hi = min(lo + 2 * width, n)
                var i = lo
                var j = mid
                var k = 0
                while (i < mid && j < hi) buffer[k++] = if (compare(xs[from + j], xs[from + i]) < 0) xs[from + j++] else xs[from + i++]
                while (i < mid) buffer[k++] = xs[from + i++]
                while (j < hi) buffer[k++] = xs[from + j++]
                System.arraycopy(buffer, 0, xs, from + lo, k)
                lo += 2 * width
            }
            width *= 2
        }
    }

    /**
     * The fractional cutoff for [hist] (candidate edges per level, [levels] entries) under [budget]:
     * K whole levels plus the fraction of level K that fits, or [levels] when everything fits.
     */
    fun cutoff(hist: IntArray, levels: Int, budget: Int): Float {
        var total = 0
        for (k in 0 until levels) {
            val h = hist[k]
            if (total + h > budget) return k + (budget - total).toFloat() / h
            total += h
        }
        return levels.toFloat()
    }

    /** Alpha factor of an edge at [level] under cutoff [kf]: 1 below it, the fraction at it, 0 above. */
    fun factor(level: Int, kf: Float): Float = (kf - level).coerceIn(0f, 1f)

    /**
     * Per-frame line selection for one [MapScene]; holds the scratch buffers, so keep one per scene.
     * Not thread-safe (one frame at a time).
     */
    class Planner(private val scene: MapScene) {
        /** Per community: its bubble's radius in dp ([Bubbles.radiusDp]). */
        private val bubbleDp = FloatArray(scene.communityCount) { Bubbles.radiusDp(scene.communitySize(it)) }
        private val hist = IntArray(scene.levelCount + 1)
        /** Per group this frame: [SKIP], [FULL], [PARTIAL] or [BUNDLE]. */
        private val mode = ByteArray(scene.groupCount)
        /** Visible edges (scene positions) of the [PARTIAL] groups. */
        private var partial = IntArray(1024)
        private var partialCount = 0
        /** Visible bundled lines: a [MapScene.sideNode] index, or −(group + 1) for a bubble-to-bubble line. */
        private var bundled = IntArray(256)
        /** For a node's line: the community whose bubble it goes to. */
        private var bundledTo = IntArray(256)
        private var bundledCount = 0

        /** The cutoff of the last [plan] (levels below it drawn at full strength); for tests and logs. */
        var lastCutoff = 0f
            private set
        /** Lines in view before the cutoff, and lines drawn (≤ budget plus part of one level), in the last [plan]. */
        var lastCandidates = 0
            private set
        var lastLines = 0
            private set

        // Frame inputs, kept in fields for the helpers below.
        private lateinit var g: FrameGeometry
        private lateinit var p: FloatArray
        private var scale = 1f
        private var ox = 0f
        private var oy = 0f
        private var vl = 0f
        private var vt = 0f
        private var vr = 0f
        private var vb = 0f
        private var dp = 1f

        /**
         * Fills [out] with this frame's lines in screen pixels (screen = offset + world × [scale]),
         * for a [width] × [height] px canvas at [dp] px per dp (bubble sizes). [geometry] holds this
         * frame's world positions and community circles, [expansion] each community's 0 (bubble) … 1
         * (nodes) ([Bubbles]).
         */
        fun plan(
            geometry: FrameGeometry,
            expansion: FloatArray,
            scale: Float,
            offsetX: Float,
            offsetY: Float,
            width: Float,
            height: Float,
            dp: Float,
            out: LineBatches,
            budget: Int = EDGE_BUDGET,
        ) {
            g = geometry
            p = expansion
            this.scale = scale
            ox = offsetX
            oy = offsetY
            vl = -offsetX / scale
            vt = -offsetY / scale
            vr = (width - offsetX) / scale
            vb = (height - offsetY) / scale
            this.dp = dp
            out.clear()
            hist.fill(0)
            partialCount = 0
            bundledCount = 0
            val s = scene

            // 1. Classify every group (community or community pair), cull, and count the lines in view by level.
            for (gi in 0 until s.groupCount) {
                val ca = s.groupA[gi]
                val cb = s.groupB[gi]
                val pa = p[ca]
                val pb = p[cb]
                if (ca == cb && pa <= 0f) {
                    mode[gi] = SKIP
                    continue
                }
                // Bounding box of everything the group draws: its communities' circles (nodes on their
                // way into or out of a bubble stay inside its circle).
                val l = min(g.circleX[ca] - g.circleR[ca], g.circleX[cb] - g.circleR[cb])
                val t = min(g.circleY[ca] - g.circleR[ca], g.circleY[cb] - g.circleR[cb])
                val r = max(g.circleX[ca] + g.circleR[ca], g.circleX[cb] + g.circleR[cb])
                val b = max(g.circleY[ca] + g.circleR[ca], g.circleY[cb] + g.circleR[cb])
                if (r < vl || l > vr || b < vt || t > vb) {
                    mode[gi] = SKIP
                } else if (ca != cb && (pa == 0f || pb == 0f) && (pa == 0f || pa == 1f) && (pb == 0f || pb == 1f)) {
                    // A side is a bubble and neither is moving: bundled lines.
                    mode[gi] = BUNDLE
                    countBundle(gi)
                } else if (l >= vl && r <= vr && t >= vt && b <= vb) {
                    mode[gi] = FULL
                    var prev = s.groupStart[gi]
                    for (run in s.runStart[gi] until s.runStart[gi + 1]) {
                        hist[s.runLevel[run]] += s.runEnd[run] - prev
                        prev = s.runEnd[run]
                    }
                } else {
                    mode[gi] = PARTIAL
                    for (e in s.groupStart[gi] until s.groupStart[gi + 1]) {
                        if (!visible(wx(s.edgeA[e]), wy(s.edgeA[e]), wx(s.edgeB[e]), wy(s.edgeB[e]))) continue
                        if (partialCount == partial.size) partial = partial.copyOf(2 * partial.size)
                        partial[partialCount++] = e
                        hist[s.edgeLevel[e]]++
                    }
                }
            }

            // 2. The fractional cutoff.
            val kf = cutoff(hist, s.levelCount, budget)
            val top = ceil(kf).toInt() // levels below this are drawn
            lastCutoff = kf
            lastCandidates = hist.sum()

            // 3. Emit: whole visible groups in level order up to the cutoff, then the partly visible and bundled lines.
            for (gi in 0 until s.groupCount) {
                if (mode[gi] != FULL) continue
                for (e in s.groupStart[gi] until s.groupStart[gi + 1]) {
                    if (s.edgeLevel[e] >= top) break
                    emitEdge(e, kf, out)
                }
            }
            for (k in 0 until partialCount) {
                val e = partial[k]
                if (s.edgeLevel[e] < top) emitEdge(e, kf, out)
            }
            for (k in 0 until bundledCount) emitBundled(bundled[k], bundledTo[k], kf, out)
            lastLines = out.lines
        }

        /** World x of node [i] as drawn: on its way out of (or into) its community's bubble. */
        private fun wx(i: Int): Float {
            val c = scene.communityOf[i]
            val pc = p[c]
            return if (pc >= 1f) g.x(i) else g.centroidX[c] + (g.x(i) - g.centroidX[c]) * pc
        }

        private fun wy(i: Int): Float {
            val c = scene.communityOf[i]
            val pc = p[c]
            return if (pc >= 1f) g.y(i) else g.centroidY[c] + (g.y(i) - g.centroidY[c]) * pc
        }

        /** Whether the segment's bounding box meets the view (conservative: a long diagonal may pass by). */
        private fun visible(ax: Float, ay: Float, bx: Float, by: Float): Boolean =
            max(ax, bx) >= vl && min(ax, bx) <= vr && max(ay, by) >= vt && min(ay, by) <= vb

        private fun addBundled(line: Int, bubble: Int, level: Int) {
            if (bundledCount == bundled.size) {
                bundled = bundled.copyOf(2 * bundled.size)
                bundledTo = bundledTo.copyOf(2 * bundledTo.size)
            }
            bundledTo[bundledCount] = bubble
            bundled[bundledCount++] = line
            hist[level]++
        }

        /** A bundle's lines in view: one between two bubbles, or one per node of the expanded side. */
        private fun countBundle(gi: Int) {
            val s = scene
            val ca = s.groupA[gi]
            val cb = s.groupB[gi]
            if (p[ca] == 0f && p[cb] == 0f) {
                if (visible(g.centroidX[ca], g.centroidY[ca], g.centroidX[cb], g.centroidY[cb]) &&
                    room(g.centroidX[ca], g.centroidY[ca], rimPx(ca), g.centroidX[cb], g.centroidY[cb], rimPx(cb))
                ) {
                    addBundled(-(gi + 1), cb, s.edgeLevel[s.groupStart[gi]])
                }
                return
            }
            val side = if (p[ca] == 0f) 1 else 0
            val bubble = if (side == 0) cb else ca
            val bx = g.centroidX[bubble]
            val by = g.centroidY[bubble]
            val rb = rimPx(bubble)
            for (k in s.sideStart[2 * gi + side] until s.sideStart[2 * gi + side + 1]) {
                val i = s.sideNode[k]
                if (visible(g.x(i), g.y(i), bx, by) && room(g.x(i), g.y(i), 0f, bx, by, rb)) addBundled(k, bubble, s.sideLevel[k])
            }
        }

        /** Where a bundled line ends short of community [c]'s bubble: its radius plus the rim gap, in px. */
        private fun rimPx(c: Int): Float = (bubbleDp[c] + Bubbles.RIM_GAP_DP) * dp

        /** Whether a line between world points a and b, cut back by [ra] and [rb] px at its ends, has any length left. */
        private fun room(ax: Float, ay: Float, ra: Float, bx: Float, by: Float, rb: Float): Boolean {
            val dx = (bx - ax) * scale
            val dy = (by - ay) * scale
            val r = ra + rb
            return dx * dx + dy * dy > r * r
        }

        /** Adds the line between world points a and b cut back by [ra] and [rb] px (caller checked [room]). */
        private fun addTrimmed(alpha: Float, widthClass: Int, ax: Float, ay: Float, ra: Float, bx: Float, by: Float, rb: Float, out: LineBatches) {
            val x0 = ox + ax * scale
            val y0 = oy + ay * scale
            val x1 = ox + bx * scale
            val y1 = oy + by * scale
            val dx = x1 - x0
            val dy = y1 - y0
            val d = sqrt(dx * dx + dy * dy)
            val ux = dx / d
            val uy = dy / d
            out.add(alpha, x0 + ux * ra, y0 + uy * ra, x1 - ux * rb, y1 - uy * rb, widthClass)
        }

        private fun emitEdge(e: Int, kf: Float, out: LineBatches) {
            val s = scene
            val a = s.edgeA[e]
            val b = s.edgeB[e]
            val ca = s.communityOf[a]
            var alpha = s.edgeAlpha[e] * min(g.appear(a), g.appear(b)) * factor(s.edgeLevel[e], kf)
            // Internal edges fade with the expansion and vanish into the bubble.
            if (ca == s.communityOf[b]) alpha *= p[ca]
            out.add(alpha, ox + wx(a) * scale, oy + wy(a) * scale, ox + wx(b) * scale, oy + wy(b) * scale)
        }

        private fun emitBundled(line: Int, bubble: Int, kf: Float, out: LineBatches) {
            val s = scene
            if (line < 0) {
                val gi = -line - 1
                val ca = s.groupA[gi]
                val cb = s.groupB[gi]
                val alpha = s.bundleAlpha[gi] * min(g.communityAppear(ca), g.communityAppear(cb)) * factor(s.edgeLevel[s.groupStart[gi]], kf)
                addTrimmed(
                    alpha, widthClass(s.bundleEdges(gi)),
                    g.centroidX[ca], g.centroidY[ca], rimPx(ca), g.centroidX[cb], g.centroidY[cb], rimPx(cb), out,
                )
                return
            }
            // A node's line: from the node's centre (drawn over it) to the bubble's rim.
            val i = s.sideNode[line]
            val alpha = s.sideAlpha[line] * min(g.appear(i), g.communityAppear(bubble)) * factor(s.sideLevel[line], kf)
            addTrimmed(alpha, widthClass(s.sideEdges[line]), g.x(i), g.y(i), 0f, g.centroidX[bubble], g.centroidY[bubble], rimPx(bubble), out)
        }

        private companion object {
            const val SKIP: Byte = 0
            const val FULL: Byte = 1
            const val PARTIAL: Byte = 2
            const val BUNDLE: Byte = 3
        }
    }
}

/**
 * A frame's lines grouped by width class ([EdgeLod.widthClass]) and quantised alpha: [BATCHES]
 * batches of (x0, y0, x1, y1) floats, batch `widthClass · BUCKETS + alpha bucket`, drawn with one
 * call each (only the non-empty ones; nearly all lines are 1 dp edges). Translucent lines of one
 * colour blend the same in any order, so batching changes nothing on screen except alpha rounding
 * (to the nearest 1/[BUCKETS], at most 1/32 off). Buffers grow to the largest frame and are reused.
 */
class LineBatches {
    /** Coordinates of batch k: [counts] k floats of [coords] k. Wider classes hold only bundled lines: start small. */
    val coords = Array(BATCHES) { FloatArray(if (it < BUCKETS) 256 else 16) }
    val counts = IntArray(BATCHES)

    /** Lines in all batches. */
    val lines: Int get() = counts.sum() / 4

    fun clear() = counts.fill(0)

    /** Adds a line at [alpha] in [widthClass]; false (and nothing added) if it rounds to invisible. */
    fun add(alpha: Float, x0: Float, y0: Float, x1: Float, y1: Float, widthClass: Int = 0): Boolean {
        val k = (alpha * BUCKETS + 0.5f).toInt() - 1
        if (k < 0) return false
        val bucket = widthClass * BUCKETS + min(k, BUCKETS - 1)
        var a = coords[bucket]
        val n = counts[bucket]
        if (n + 4 > a.size) {
            a = a.copyOf(2 * a.size)
            coords[bucket] = a
        }
        a[n] = x0
        a[n + 1] = y0
        a[n + 2] = x1
        a[n + 3] = y1
        counts[bucket] = n + 4
        return true
    }

    companion object {
        /** Alpha levels per width class. */
        const val BUCKETS = 16
        const val BATCHES = EdgeLod.WIDTH_CLASSES * BUCKETS

        /** The alpha batch [k] is drawn with. */
        fun alphaOf(k: Int): Float = (k % BUCKETS + 1f) / BUCKETS

        /** The width class ([EdgeLod.widthDp]) batch [k] is drawn with. */
        fun widthClassOf(k: Int): Int = k / BUCKETS
    }
}
