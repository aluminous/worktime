package us.alumino.worktime.map

import java.util.stream.IntStream
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** A position in metres. */
data class Point(val x: Double, val y: Double)

/** Axis-aligned box in metres (y grows downwards, as on screen). */
data class Rect(val left: Float, val top: Float, val right: Float, val bottom: Float)

/**
 * Node positions for a [CoGraph]: x, y of node i at [points] 2i, 2i + 1 (metres).
 * [boxes] has one bounding box per [CoGraph.components] entry, in the same order.
 * [stress] is the normalised stress Σ w (|xi − xj| − d)² / Σ w d² over all components;
 * [iterations] is the largest iteration count of any component.
 */
class MapLayout(
    val points: FloatArray,
    val boxes: List<Rect>,
    val stress: Double,
    val iterations: Int,
) {
    fun x(i: Int): Float = points[2 * i]
    fun y(i: Int): Float = points[2 * i + 1]
}

/**
 * Per-component layouts in local metres (each component's top-left at 0, 0), before
 * packing. Kept by the screen so a new viewport aspect only re-runs [Layout.pack].
 */
class SolvedLayout internal constructor(
    val graph: CoGraph,
    /** One entry per [CoGraph.components] entry; null for singletons. */
    internal val parts: List<Part?>,
    val stress: Double,
    val iterations: Int,
) {
    internal class Part(val members: List<Int>, val xs: DoubleArray, val ys: DoubleArray, val width: Double, val height: Double)
}

/**
 * Stress-model layout (Gansner, Koren, North 2004) of each connected component,
 * then shelf packing of the components to a viewport aspect.
 *
 * Target distances are shortest paths over edge [Edge.distance], weighted
 * w = conf / d²: the 1/d² factor makes near pairs dominate, so local structure is
 * honoured before global shape. Positions start from classical MDS (deterministic,
 * globally sensible) or from [previous] positions, then improve by localized SMACOF
 * updates, which decrease stress monotonically without a step size to tune.
 */
object Layout {
    /** Above this many nodes only pivot rows of the distance matrix are used. */
    const val MAX_FULL = 400
    const val PIVOTS = 50
    const val MAX_ITERATIONS = 300
    const val TOLERANCE = 1e-4
    /** Gap between packed components. */
    const val GAP_M = 8.0
    /** Spacing of the isolated BSSIDs in the last row. */
    const val SINGLETON_SPACING_M = 4.0
    /** How far from its nearest placed neighbour a node without a stored position starts. */
    const val NEW_NODE_OFFSET_M = 1.0

    private const val POWER_STEPS = 300
    private const val GOLDEN_ANGLE = 2.399963229728653

    /** [solve] then [pack]; [aspect] is the viewport's width / height. */
    fun compute(graph: CoGraph, previous: Map<String, Point> = emptyMap(), aspect: Double = 1.0): MapLayout =
        pack(solve(graph, previous), aspect)

    /**
     * The stress solve of every component (the expensive part). Components are independent,
     * so with [parallel] they are solved on the common fork-join pool; each writes only its
     * own slot and the totals are summed in component order afterwards, so the result is the
     * same as solving them one after the other.
     */
    fun solve(graph: CoGraph, previous: Map<String, Point> = emptyMap(), parallel: Boolean = true): SolvedLayout {
        val adjacency = Adjacency(graph)
        val local = IntArray(graph.nodes.size)
        for (comp in graph.components) comp.forEachIndexed { i, g -> local[g] = i }
        val solved = arrayOfNulls<Component.Result>(graph.components.size)
        val range = IntStream.range(0, graph.components.size)
        (if (parallel) range.parallel() else range).forEach { k ->
            val comp = graph.components[k]
            if (comp.size > 1) solved[k] = Component(graph, comp, adjacency, local).solve(previous)
        }
        var raw = 0.0
        var norm = 0.0
        var iterations = 0
        for (c in solved) if (c != null) {
            raw += c.rawStress
            norm += c.norm
            iterations = max(iterations, c.iterations)
        }
        return SolvedLayout(graph, solved.map { it?.part }, if (norm > 0) raw / norm else 0.0, iterations)
    }

    /**
     * Shelf packing, largest component first; singletons in a final row of dots.
     * The row width is chosen so the packed box roughly has the viewport's [aspect]
     * (width / height): for total box area A, a W × H box with W / H = aspect has
     * W = sqrt(A · aspect). Never narrower than the widest component.
     */
    fun pack(solved: SolvedLayout, aspect: Double): MapLayout {
        val graph = solved.graph
        val out = FloatArray(graph.nodes.size * 2)
        val parts = solved.parts
        val multi = parts.filterNotNull()
        val singles = parts.count { it == null }
        val area = multi.sumOf { (it.width + GAP_M) * (it.height + GAP_M) } +
            singles * SINGLETON_SPACING_M * SINGLETON_SPACING_M
        val a = if (aspect.isFinite() && aspect > 0) aspect else 1.0
        val rowWidth = max(multi.maxOfOrNull { it.width } ?: 0.0, sqrt(area * a))
        var x = 0.0
        var y = 0.0
        var rowHeight = 0.0
        val boxes = ArrayList<Rect>(graph.components.size)
        val singletons = ArrayList<Int>()
        for ((k, c) in parts.withIndex()) {
            if (c == null) {
                singletons += k
                boxes += Rect(0f, 0f, 0f, 0f) // filled in below
                continue
            }
            if (x > 0 && x + c.width > rowWidth) {
                x = 0.0
                y += rowHeight + GAP_M
                rowHeight = 0.0
            }
            for (i in c.members.indices) {
                out[2 * c.members[i]] = (c.xs[i] + x).toFloat()
                out[2 * c.members[i] + 1] = (c.ys[i] + y).toFloat()
            }
            boxes += Rect(x.toFloat(), y.toFloat(), (x + c.width).toFloat(), (y + c.height).toFloat())
            x += c.width + GAP_M
            rowHeight = max(rowHeight, c.height)
        }
        if (singletons.isNotEmpty()) {
            if (multi.isNotEmpty()) y += rowHeight + GAP_M
            x = 0.0
            for (k in singletons) {
                if (x > rowWidth) {
                    x = 0.0
                    y += SINGLETON_SPACING_M
                }
                val node = graph.components[k][0]
                out[2 * node] = x.toFloat()
                out[2 * node + 1] = y.toFloat()
                boxes[k] = Rect(x.toFloat(), y.toFloat(), x.toFloat(), y.toFloat())
                x += SINGLETON_SPACING_M
            }
        }
        return MapLayout(out, boxes, solved.stress, solved.iterations)
    }

    /**
     * Turns each component of [solved] to best match [previous] positions (metres, by
     * BSSID). A stress solve is only defined up to rotation, reflection and translation,
     * so without this a recompute can flip a group that did not change.
     *
     * Per component with ≥ 2 nodes in [previous]: the orthogonal Procrustes fit of the
     * new positions of those nodes onto their previous ones. In 2-D, with both sets
     * centred, the best rotation of p onto q is θ = atan2(Σ px qy − py qx, Σ px qx + py qy)
     * and its fit is the length of that vector; the mirrored set (−x) is tried too and
     * the better of the two wins. Translation is dropped: [pack] places components anew.
     */
    fun align(previous: Map<String, Pair<Float, Float>>, solved: SolvedLayout): SolvedLayout {
        if (previous.isEmpty()) return solved
        val nodes = solved.graph.nodes
        val parts = solved.parts.map { part ->
            if (part == null) return@map null
            val shared = part.members.indices.filter { nodes[part.members[it]].bssid in previous }
            if (shared.size < 2) return@map part
            var pcx = 0.0
            var pcy = 0.0
            var qcx = 0.0
            var qcy = 0.0
            for (i in shared) {
                val q = previous.getValue(nodes[part.members[i]].bssid)
                pcx += part.xs[i]; pcy += part.ys[i]
                qcx += q.first; qcy += q.second
            }
            pcx /= shared.size; pcy /= shared.size
            qcx /= shared.size; qcy /= shared.size
            // a = Σ p·q, b = Σ p × q, for p as is and for p mirrored (x → −x).
            var a = 0.0
            var b = 0.0
            var am = 0.0
            var bm = 0.0
            for (i in shared) {
                val q = previous.getValue(nodes[part.members[i]].bssid)
                val px = part.xs[i] - pcx
                val py = part.ys[i] - pcy
                val qx = q.first - qcx
                val qy = q.second - qcy
                a += px * qx + py * qy
                b += px * qy - py * qx
                am += -px * qx + py * qy
                bm += -px * qy - py * qx
            }
            val mirror = hypot(am, bm) > hypot(a, b) + 1e-9
            val theta = if (mirror) atan2(bm, am) else atan2(b, a)
            if (!mirror && abs(theta) < 1e-9) return@map part
            val c = cos(theta)
            val s = sin(theta)
            val n = part.members.size
            val xs = DoubleArray(n)
            val ys = DoubleArray(n)
            for (i in 0 until n) {
                val x = if (mirror) -part.xs[i] else part.xs[i]
                val y = part.ys[i]
                xs[i] = c * x - s * y
                ys[i] = s * x + c * y
            }
            val minX = xs.min()
            val minY = ys.min()
            for (i in 0 until n) {
                xs[i] -= minX
                ys[i] -= minY
            }
            SolvedLayout.Part(part.members, xs, ys, xs.max(), ys.max())
        }
        return SolvedLayout(solved.graph, parts, solved.stress, solved.iterations)
    }

    /**
     * The undirected adjacency of a whole graph in CSR form: the edges at node i are
     * [to] / [len] / [conf] at [start] (i) until [start] (i + 1), in [CoGraph.edges] order.
     * Built once per solve and shared by every component, instead of each component
     * scanning all edges for its own.
     */
    private class Adjacency(graph: CoGraph) {
        val start = IntArray(graph.nodes.size + 1)
        val to = IntArray(2 * graph.edges.size)
        val len = DoubleArray(to.size)
        val conf = DoubleArray(to.size)

        init {
            for (e in graph.edges) {
                start[e.a + 1]++
                start[e.b + 1]++
            }
            for (i in 1 until start.size) start[i] += start[i - 1]
            val next = start.copyOf()
            fun add(u: Int, v: Int, e: Edge) {
                val k = next[u]++
                to[k] = v
                len[k] = e.distance
                conf[k] = e.weight
            }
            for (e in graph.edges) {
                add(e.a, e.b, e)
                add(e.b, e.a, e)
            }
        }
    }

    /**
     * Binary min-heap of (distance, node) for Dijkstra, ties by node, with lazy deletion
     * (a node is pushed again when its distance drops; stale entries are skipped on pop),
     * on primitive arrays: a PriorityQueue of boxed pairs cost more than the search itself.
     */
    private class Heap(capacity: Int) {
        private var keys = DoubleArray(capacity)
        private var vals = IntArray(capacity)
        var size = 0
            private set

        private fun less(a: Int, b: Int) = keys[a] < keys[b] || (keys[a] == keys[b] && vals[a] < vals[b])

        private fun swap(a: Int, b: Int) {
            val k = keys[a]; keys[a] = keys[b]; keys[b] = k
            val v = vals[a]; vals[a] = vals[b]; vals[b] = v
        }

        fun push(key: Double, value: Int) {
            if (size == keys.size) {
                keys = keys.copyOf(2 * size)
                vals = vals.copyOf(2 * size)
            }
            keys[size] = key
            vals[size] = value
            var c = size++
            while (c > 0) {
                val p = (c - 1) / 2
                if (!less(c, p)) break
                swap(c, p)
                c = p
            }
        }

        /** Key of the minimum; call before [pop]. */
        fun topKey() = keys[0]

        /** Removes the minimum and returns its node. */
        fun pop(): Int {
            val top = vals[0]
            size--
            keys[0] = keys[size]
            vals[0] = vals[size]
            var p = 0
            while (true) {
                val l = 2 * p + 1
                if (l >= size) break
                val c = if (l + 1 < size && less(l + 1, l)) l + 1 else l
                if (!less(c, p)) break
                swap(c, p)
                p = c
            }
            return top
        }

        fun clear() {
            size = 0
        }
    }

    /**
     * One connected component with ≥ 2 nodes, in local indices 0 until n ([local] maps a
     * graph node to its index within its own component).
     */
    private class Component(graph: CoGraph, private val members: List<Int>, all: Adjacency, local: IntArray) {
        val n = members.size
        private val xs = DoubleArray(n)
        private val ys = DoubleArray(n)
        private val bssids = members.map { graph.nodes[it].bssid }

        /** Local adjacency (CSR, as [Adjacency]): neighbour, edge length, edge confidence. */
        private val adjStart = IntArray(n + 1)
        private val adjTo: IntArray
        private val adjLen: DoubleArray
        private val adjConf: DoubleArray

        /** Sources of the distance rows: every node ([floyd]), or the pivots of the sparse fallback ([dijkstra]). */
        private val sources: IntArray
        private val rows: Array<DoubleArray>

        /**
         * Stress terms (CSR): node i's partners are [termJ] at [termStart] (i) until
         * [termStart] (i + 1), with target distance [termD] and weight [termW]; every pair
         * appears at both ends. The order is the one the update sums in.
         */
        private val termStart = IntArray(n + 1)
        private val termJ: IntArray
        private val termD: DoubleArray
        private val termW: DoubleArray

        private var rawStress = 0.0
        private var norm = 0.0
        private var iterations = 0

        /** What a solve leaves behind; the solver state (distance rows, terms) can go. */
        class Result(val part: SolvedLayout.Part, val rawStress: Double, val norm: Double, val iterations: Int)

        init {
            for (i in 0 until n) adjStart[i + 1] = adjStart[i] + all.start[members[i] + 1] - all.start[members[i]]
            adjTo = IntArray(adjStart[n])
            adjLen = DoubleArray(adjTo.size)
            adjConf = DoubleArray(adjTo.size)
            for (i in 0 until n) {
                var k = adjStart[i]
                for (e in all.start[members[i]] until all.start[members[i] + 1]) {
                    adjTo[k] = local[all.to[e]]
                    adjLen[k] = all.len[e]
                    adjConf[k] = all.conf[e]
                    k++
                }
            }
            sources = if (n <= MAX_FULL) IntArray(n) { it }
            else (0 until n).sortedWith(compareByDescending<Int> { adjStart[it + 1] - adjStart[it] }.thenBy { it })
                .take(PIVOTS).toIntArray()
            rows = if (n <= MAX_FULL) floyd() else Heap(adjTo.size + 1).let { heap -> Array(sources.size) { dijkstra(sources[it], heap) } }

            // Count, then fill: the same pair sequence twice, so every node's terms keep the
            // order in which its pairs come up.
            val count = IntArray(n)
            forEachPair { i, j, _, _ ->
                count[i]++
                count[j]++
            }
            for (i in 0 until n) termStart[i + 1] = termStart[i] + count[i]
            termJ = IntArray(termStart[n])
            termD = DoubleArray(termJ.size)
            termW = DoubleArray(termJ.size)
            val next = termStart.copyOf()
            forEachPair { i, j, d, conf ->
                val w = conf / (d * d)
                var k = next[i]++
                termJ[k] = j; termD[k] = d; termW[k] = w
                k = next[j]++
                termJ[k] = i; termD[k] = d; termW[k] = w
            }
        }

        /**
         * Every stress pair once, as (i, j, target distance, confidence). Full model: all
         * pairs i < j at their shortest-path distance, at the edge's confidence if adjacent
         * (else 1). Sparse fallback: the edges at their own length (non-pivots have no
         * distance row), then each pivot's row to every node it has no term with yet.
         */
        private inline fun forEachPair(f: (Int, Int, Double, Double) -> Unit) {
            if (n <= MAX_FULL) {
                val conf = DoubleArray(n)
                for (i in 0 until n) {
                    conf.fill(1.0)
                    for (k in adjStart[i] until adjStart[i + 1]) conf[adjTo[k]] = adjConf[k]
                    val row = rows[i]
                    for (j in i + 1 until n) f(i, j, row[j], conf[j])
                }
            } else {
                for (i in 0 until n) for (k in adjStart[i] until adjStart[i + 1]) {
                    if (i < adjTo[k]) f(i, adjTo[k], adjLen[k], adjConf[k])
                }
                // has[r][j]: pivot r already has a term with j (an edge, or an earlier pivot's row).
                val pivot = IntArray(n) { -1 }
                sources.forEachIndexed { r, p -> pivot[p] = r }
                val has = Array(sources.size) { r ->
                    val p = sources[r]
                    BooleanArray(n).also { h -> for (k in adjStart[p] until adjStart[p + 1]) h[adjTo[k]] = true }
                }
                for ((r, p) in sources.withIndex()) for (j in 0 until n) {
                    if (j == p || has[r][j]) continue
                    has[r][j] = true
                    if (pivot[j] >= 0) has[pivot[j]][p] = true
                    f(p, j, rows[r][j], 1.0)
                }
            }
        }

        /**
         * All-pairs shortest paths by Floyd–Warshall, for the full model. O(n³) with a
         * branch-free inner loop over flat rows beats n Dijkstra runs on these components
         * (one-off places and offices are near-cliques, so E ≈ n²/2): 31 vs 81 ms on the
         * `real` world. Row i, column j is the distance i → j.
         */
        private fun floyd(): Array<DoubleArray> {
            val d = Array(n) { DoubleArray(n) { Double.POSITIVE_INFINITY } }
            for (i in 0 until n) {
                d[i][i] = 0.0
                for (k in adjStart[i] until adjStart[i + 1]) if (adjLen[k] < d[i][adjTo[k]]) d[i][adjTo[k]] = adjLen[k]
            }
            for (k in 0 until n) {
                val rk = d[k]
                for (i in 0 until n) {
                    val ri = d[i]
                    val dik = ri[k]
                    if (dik == Double.POSITIVE_INFINITY) continue
                    for (j in 0 until n) {
                        val v = dik + rk[j]
                        if (v < ri[j]) ri[j] = v
                    }
                }
            }
            return d
        }

        private fun dijkstra(src: Int, heap: Heap): DoubleArray {
            val dist = DoubleArray(n) { Double.POSITIVE_INFINITY }
            dist[src] = 0.0
            heap.clear()
            heap.push(0.0, src)
            while (heap.size > 0) {
                val d = heap.topKey()
                val u = heap.pop()
                if (d > dist[u]) continue
                for (k in adjStart[u] until adjStart[u + 1]) {
                    val v = adjTo[k]
                    val nd = d + adjLen[k]
                    if (nd < dist[v]) {
                        dist[v] = nd
                        heap.push(nd, v)
                    }
                }
            }
            return dist
        }

        fun solve(previous: Map<String, Point>): Result {
            val placed = BooleanArray(n)
            for (i in 0 until n) previous[bssids[i]]?.let {
                xs[i] = it.x
                ys[i] = it.y
                placed[i] = true
            }
            when {
                placed.any { it } -> placeNew(placed)
                n <= 3 -> circle()
                else -> mds()
            }
            if (!placed.any { it }) rescale()
            iterate()
            val minX = xs.min()
            val minY = ys.min()
            for (i in 0 until n) {
                xs[i] -= minX
                ys[i] -= minY
            }
            return Result(SolvedLayout.Part(members, xs, ys, xs.max(), ys.max()), rawStress, norm, iterations)
        }

        /**
         * Warm start: nodes without a stored position start next to their nearest
         * (shortest edge) already placed neighbour, repeated outwards until all are placed.
         */
        private fun placeNew(placed: BooleanArray) {
            var progress = true
            while (progress) {
                progress = false
                for (i in 0 until n) {
                    if (placed[i]) continue
                    var nb = -1
                    for (k in adjStart[i] until adjStart[i + 1]) {
                        if (placed[adjTo[k]] && (nb < 0 || adjLen[k] < adjLen[nb])) nb = k
                    }
                    if (nb < 0) continue
                    val angle = i * GOLDEN_ANGLE
                    val r = min(NEW_NODE_OFFSET_M, adjLen[nb])
                    xs[i] = xs[adjTo[nb]] + r * cos(angle)
                    ys[i] = ys[adjTo[nb]] + r * sin(angle)
                    placed[i] = true
                    progress = true
                }
            }
        }

        /** Tiny components: a regular polygon with the mean target distance as side. */
        private fun circle() {
            val side = termD.average()
            val radius = if (n == 2) side / 2 else side / sqrt(3.0)
            for (i in 0 until n) {
                val a = 2 * Math.PI * i / n
                xs[i] = radius * cos(a)
                ys[i] = radius * sin(a)
            }
        }

        /**
         * Classical MDS: top two eigenvectors of the double-centred squared distance
         * matrix (power iteration). The sparse fallback uses Pivot MDS (Brandes & Pich):
         * the same on the n × k pivot columns C, via the eigenvectors of C Cᵀ.
         */
        private fun mds() {
            val k = sources.size
            // sq[r][j] = squared distance from source r to node j.
            val sq = Array(k) { r -> DoubleArray(n) { j -> rows[r][j] * rows[r][j] } }
            val colMean = DoubleArray(k) { r -> sq[r].average() } // over nodes, per source
            val rowMean = DoubleArray(n) { j -> (0 until k).sumOf { sq[it][j] } / k } // over sources
            val grand = colMean.average()
            val c = Array(k) { r -> DoubleArray(n) { j -> -0.5 * (sq[r][j] - colMean[r] - rowMean[j] + grand) } }
            // Full: c is the symmetric B, so B x. Sparse: C (Cᵀ x), whose eigenvalues are σ².
            val full = k == n
            val matvec: (DoubleArray) -> DoubleArray = if (full) { x ->
                DoubleArray(n) { i -> var s = 0.0; for (j in 0 until n) s += c[i][j] * x[j]; s }
            } else { x ->
                val t = DoubleArray(k) { r -> var s = 0.0; for (j in 0 until n) s += c[r][j] * x[j]; s }
                DoubleArray(n) { j -> var s = 0.0; for (r in 0 until k) s += c[r][j] * t[r]; s }
            }
            val found = ArrayList<DoubleArray>()
            for (axis in 0 until 2) {
                val (v, lambda) = topEigen(matvec, found)
                found += v
                // Pivot MDS coordinates are u σ = u sqrt(λ(C Cᵀ)), the same form as u sqrt(λ(B)).
                val s = if (lambda > 1e-12) sqrt(lambda) else 0.0
                val target = if (axis == 0) xs else ys
                for (i in 0 until n) target[i] = v[i] * s
            }
        }

        /** Largest positive eigenpair of a symmetric operator, orthogonal to [deflate]. */
        private fun topEigen(op: (DoubleArray) -> DoubleArray, deflate: List<DoubleArray>): Pair<DoubleArray, Double> {
            fun run(shift: Double): Pair<DoubleArray, Double> {
                // Deterministic start that is not orthogonal to anything in particular.
                var v = DoubleArray(n) { i -> ((i * 0.6180339887) % 1.0) - 0.5 + 1e-3 * i }
                orthonormalize(v, deflate)
                for (step in 0 until POWER_STEPS) {
                    val w = op(v)
                    if (shift != 0.0) for (i in 0 until n) w[i] += shift * v[i]
                    orthonormalize(w, deflate)
                    var diff = 0.0
                    for (i in 0 until n) diff += abs(w[i] - v[i])
                    v = w
                    if (diff < 1e-9) break
                }
                val bv = op(v)
                var lambda = 0.0
                for (i in 0 until n) lambda += v[i] * bv[i]
                return v to lambda
            }
            // Shortest-path distances are not Euclidean, so B can have a dominant negative
            // eigenvalue; shifting by it makes the largest positive one dominant instead.
            val first = run(0.0)
            return if (first.second >= 0) first else run(-first.second)
        }

        private fun orthonormalize(v: DoubleArray, basis: List<DoubleArray>) {
            for (b in basis) {
                var dot = 0.0
                for (i in 0 until n) dot += v[i] * b[i]
                for (i in 0 until n) v[i] -= dot * b[i]
            }
            var len = 0.0
            for (x in v) len += x * x
            len = sqrt(len)
            if (len < 1e-300) {
                v.fill(0.0)
                v[0] = 1.0
            } else {
                for (i in 0 until n) v[i] /= len
            }
        }

        /** Scales the initial guess to the factor that minimises stress (MDS scale is only approximate). */
        private fun rescale() {
            var num = 0.0
            var den = 0.0
            forEachTerm { i, j, d, w ->
                val dist = dist(i, j)
                num += w * d * dist
                den += w * dist * dist
            }
            if (den <= 0) return
            val s = num / den
            for (i in 0 until n) {
                xs[i] *= s
                ys[i] *= s
            }
        }

        /**
         * Localized SMACOF sweeps until the relative stress decrease drops below [TOLERANCE].
         *
         * Each sweep also sums the stress of the positions it starts from: when node i is
         * about to move, its partners j > i have not moved yet either, so its terms with them
         * are exactly the stress terms of the previous positions, at no extra distance
         * evaluations. The stress of sweep k's result is therefore known only after sweep
         * k + 1, so the positions before each sweep are kept and restored when they already
         * met the tolerance: same iterations and positions as evaluating stress after every
         * sweep, at about half the cost.
         */
        private fun iterate() {
            val keptX = DoubleArray(n)
            val keptY = DoubleArray(n)
            fun keep() {
                xs.copyInto(keptX)
                ys.copyInto(keptY)
            }
            fun restore() {
                keptX.copyInto(xs)
                keptY.copyInto(ys)
            }
            iterations = 0
            var prev = if (MAX_ITERATIONS > 0) {
                keep()
                sweep()
            } else {
                stress()
            }
            if (prev <= 0 || MAX_ITERATIONS == 0) {
                restore()
            } else {
                iterations = 1
                while (true) {
                    if (iterations == MAX_ITERATIONS) {
                        prev = stress()
                        break
                    }
                    keep()
                    val s = sweep()
                    val change = (prev - s) / prev
                    prev = s
                    if (change < TOLERANCE || s <= 0) {
                        restore()
                        break
                    }
                    iterations++
                }
            }
            rawStress = prev
            norm = 0.0
            forEachTerm { _, _, d, w -> norm += w * d * d }
        }

        /**
         * One localized SMACOF sweep: x_i ← Σ w_ij (x_j + d_ij (x_i − x_j) / |x_i − x_j|) / Σ w_ij,
         * node by node. Returns the stress of the positions before the sweep.
         */
        private fun sweep(): Double {
            var stress = 0.0
            for (i in 0 until n) {
                val xi = xs[i]
                val yi = ys[i]
                var sx = 0.0
                var sy = 0.0
                var sw = 0.0
                for (t in termStart[i] until termStart[i + 1]) {
                    val j = termJ[t]
                    var dx = xi - xs[j]
                    var dy = yi - ys[j]
                    var len = sqrt(dx * dx + dy * dy)
                    val w = termW[t]
                    val d = termD[t]
                    if (j > i) {
                        val e = len - d
                        stress += w * e * e
                    }
                    if (len < 1e-9) {
                        // Coincident nodes: push apart in a fixed direction to stay deterministic.
                        val a = (i * 31 + j * 17) * GOLDEN_ANGLE
                        dx = cos(a)
                        dy = sin(a)
                        len = 1.0
                    }
                    sx += w * (xs[j] + d * dx / len)
                    sy += w * (ys[j] + d * dy / len)
                    sw += w
                }
                if (sw > 0) {
                    xs[i] = sx / sw
                    ys[i] = sy / sw
                }
            }
            return stress
        }

        /** Σ over unordered pairs of w (|xi − xj| − d)². */
        private fun stress(): Double {
            var s = 0.0
            forEachTerm { i, j, d, w ->
                val e = dist(i, j) - d
                s += w * e * e
            }
            return s
        }

        private inline fun forEachTerm(f: (Int, Int, Double, Double) -> Unit) {
            for (i in 0 until n) for (t in termStart[i] until termStart[i + 1]) {
                if (termJ[t] > i) f(i, termJ[t], termD[t], termW[t])
            }
        }

        private fun dist(i: Int, j: Int): Double {
            val dx = xs[i] - xs[j]
            val dy = ys[i] - ys[j]
            return sqrt(dx * dx + dy * dy)
        }
    }
}

