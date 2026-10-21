package us.alumino.worktime.map

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot

class LayoutTest {

    private fun graph(n: Int, vararg edges: Triple<Int, Int, Double>): CoGraph {
        val nodes = (0 until n).map { Node("n$it", "", 10, -50) }
        val es = edges.map { (a, b, d) -> Edge(a, b, 10, 1.0, d, 1.0) }
        // Components the way Cooccurrence builds them.
        val parent = IntArray(n) { it }
        fun find(x: Int): Int = if (parent[x] == x) x else find(parent[x])
        for (e in es) parent[maxOf(find(e.a), find(e.b))] = minOf(find(e.a), find(e.b))
        val comps = (0 until n).groupBy(::find).values
            .sortedWith(compareByDescending<List<Int>> { it.size }.thenBy { it.first() })
        return CoGraph(nodes, es, comps, 0)
    }

    private fun MapLayout.dist(i: Int, j: Int) = hypot((x(i) - x(j)).toDouble(), (y(i) - y(j)).toDouble())

    @Test
    fun triangle() {
        val l = Layout.compute(graph(3, Triple(0, 1, 1.0), Triple(1, 2, 1.0), Triple(0, 2, 1.0)))
        for ((i, j) in listOf(0 to 1, 1 to 2, 0 to 2)) assertEquals(1.0, l.dist(i, j), 0.05)
        assertTrue(l.stress < 1e-3)
    }

    @Test
    fun pathIsStraight() {
        val l = Layout.compute(graph(3, Triple(0, 1, 1.0), Triple(1, 2, 1.0)))
        assertEquals(2.0, l.dist(0, 2), 0.1)
    }

    @Test
    fun mdsComponentMatchesGrid() {
        // 4 × 4 grid with 3 m spacing: neighbours connected, rest by shortest path (Manhattan).
        val edges = ArrayList<Triple<Int, Int, Double>>()
        for (r in 0 until 4) for (c in 0 until 4) {
            val i = r * 4 + c
            if (c < 3) edges += Triple(i, i + 1, 3.0)
            if (r < 3) edges += Triple(i, i + 4, 3.0)
        }
        val l = Layout.compute(graph(16, *edges.toTypedArray()))
        assertEquals(3.0, l.dist(0, 1), 0.6)
        assertEquals(3.0, l.dist(5, 9), 0.6)
        // Corner to corner: between Euclidean (12.7) and Manhattan (18).
        val diag = l.dist(0, 15)
        assertTrue("diag $diag", diag in 12.0..18.5)
        assertTrue(l.iterations in 1..Layout.MAX_ITERATIONS)
    }

    @Test
    fun componentsDoNotOverlap() {
        val g = graph(
            9,
            Triple(0, 1, 5.0), Triple(1, 2, 5.0), Triple(0, 2, 5.0), Triple(2, 3, 5.0),
            Triple(4, 5, 2.0), Triple(5, 6, 2.0),
        )
        for (aspect in listOf(0.3, 1.0, 3.0)) assertNoOverlap(g, Layout.compute(g, aspect = aspect))
    }

    private fun assertNoOverlap(g: CoGraph, l: MapLayout) {
        assertEquals(g.components.size, l.boxes.size)
        for (i in l.boxes.indices) for (j in i + 1 until l.boxes.size) {
            val a = l.boxes[i]
            val b = l.boxes[j]
            val overlap = a.left < b.right && b.left < a.right && a.top < b.bottom && b.top < a.bottom
            assertFalse("boxes $i and $j overlap", overlap)
        }
        // Every node lies inside its own component's box.
        for ((k, comp) in g.components.withIndex()) for (n in comp) {
            val b = l.boxes[k]
            assertTrue(l.x(n) in b.left - 1e-3f..b.right + 1e-3f && l.y(n) in b.top - 1e-3f..b.bottom + 1e-3f)
        }
    }

    @Test
    fun deterministic() {
        val g = graph(6, Triple(0, 1, 2.0), Triple(1, 2, 3.0), Triple(2, 3, 2.0), Triple(3, 4, 4.0), Triple(4, 5, 1.0), Triple(0, 5, 3.0))
        assertArrayEquals(Layout.compute(g, aspect = 0.5).points, Layout.compute(g, aspect = 0.5).points, 0f)
        // Re-packing a cached solve gives the same result as a full compute.
        val solved = Layout.solve(g)
        assertArrayEquals(Layout.compute(g, aspect = 0.5).points, Layout.pack(solved, 0.5).points, 0f)
    }

    /** [count] square 10 × 10 m components (4-cycles of 10 m edges). */
    private fun squares(count: Int): CoGraph {
        val edges = (0 until count).flatMap { k ->
            val b = 4 * k
            listOf(Triple(b, b + 1, 10.0), Triple(b + 1, b + 2, 10.0), Triple(b + 2, b + 3, 10.0), Triple(b + 3, b, 10.0))
        }
        return graph(4 * count, *edges.toTypedArray())
    }

    private fun MapLayout.extent(): Pair<Float, Float> =
        (boxes.maxOf { it.right } - boxes.minOf { it.left }) to (boxes.maxOf { it.bottom } - boxes.minOf { it.top })

    @Test
    fun packingFollowsViewportAspect() {
        val g = squares(6)
        val (tw, th) = Layout.compute(g, aspect = 0.5).extent()
        assertTrue("portrait packing $tw × $th", th > tw)
        val (ww, wh) = Layout.compute(g, aspect = 2.0).extent()
        assertTrue("landscape packing $ww × $wh", ww > wh)
    }

    @Test
    fun warmStartKeepsPositionsAndPlacesNewNodesNearby() {
        val g = graph(4, Triple(0, 1, 2.0), Triple(1, 2, 2.0), Triple(0, 2, 2.0), Triple(2, 3, 2.0))
        val first = Layout.compute(g)
        // Forget node 3: it must start next to node 2 and end up ~2 m from it.
        val stored = (0 until 3).associate { g.nodes[it].bssid to Point(first.x(it).toDouble(), first.y(it).toDouble()) }
        val second = Layout.compute(g, stored)
        assertEquals(2.0, second.dist(2, 3), 0.2)
        // Already converged nodes keep their shape.
        for ((i, j) in listOf(0 to 1, 1 to 2, 0 to 2)) assertEquals(first.dist(i, j), second.dist(i, j), 0.1)
    }

    @Test
    fun singletonsInLastRow() {
        val g = graph(4, Triple(0, 1, 10.0))
        val l = Layout.compute(g)
        val compBottom = l.boxes[0].bottom
        assertTrue(l.y(2) > compBottom && l.y(3) > compBottom)
        assertEquals(l.y(2), l.y(3), 0f)
    }

    @Test
    fun sparseFallbackAboveMaxFull() {
        // 15 × 30 grid (450 nodes > MAX_FULL) with 2 m spacing: pivot rows + edges only.
        val cols = 30
        val edges = ArrayList<Triple<Int, Int, Double>>()
        for (r in 0 until 15) for (c in 0 until cols) {
            val i = r * cols + c
            if (c < cols - 1) edges += Triple(i, i + 1, 2.0)
            if (r < 14) edges += Triple(i, i + cols, 2.0)
        }
        val g = graph(450, *edges.toTypedArray())
        val l = Layout.compute(g)
        val mean = g.edges.map { l.dist(it.a, it.b) }.average()
        // Grid shortest paths are Manhattan, not Euclidean, so edges stretch ~25 % (the
        // full model does the same on a 390-node grid).
        assertTrue("mean edge $mean", mean in 1.8..3.0)
        // Long side stays the long side: corner to corner along the 58 m row.
        assertEquals(58.0, l.dist(0, cols - 1), 12.0)
    }

    /** Every component of [solved] mirrored (x → −x), then turned by 90°: (x, y) → (−y, −x). */
    private fun mirroredAndTurned(solved: SolvedLayout) = SolvedLayout(
        solved.graph,
        solved.parts.map { p ->
            p?.let { SolvedLayout.Part(it.members, DoubleArray(it.xs.size) { i -> -it.ys[i] }, DoubleArray(it.xs.size) { i -> -it.xs[i] }, it.height, it.width) }
        },
        solved.stress,
        solved.iterations,
    )

    private fun MapLayout.positions(g: CoGraph) =
        g.nodes.indices.associate { g.nodes[it].bssid to (x(it) to y(it)) }

    @Test
    fun alignUndoesRotationAndReflection() {
        // Two asymmetric components, so a wrong rotation or mirror would show.
        val g = graph(
            9,
            Triple(0, 1, 2.0), Triple(1, 2, 5.0), Triple(0, 2, 6.0), Triple(2, 3, 3.0),
            Triple(4, 5, 4.0), Triple(5, 6, 2.0), Triple(4, 6, 5.0), Triple(6, 7, 1.0),
        )
        val solved = Layout.solve(g)
        val before = Layout.pack(solved, 1.0)
        val aligned = Layout.align(before.positions(g), mirroredAndTurned(solved))
        assertArrayEquals(before.points, Layout.pack(aligned, 1.0).points, 1e-3f)
    }

    @Test
    fun alignLeavesComponentsWithFewerThanTwoSharedNodes() {
        val g = graph(4, Triple(0, 1, 2.0), Triple(1, 2, 3.0), Triple(0, 2, 4.0))
        val turned = mirroredAndTurned(Layout.solve(g))
        // Only one node of the component is known (plus the singleton): nothing to fit.
        val previous = mapOf("n0" to (100f to 100f), "n3" to (5f to 5f))
        val aligned = Layout.align(previous, turned)
        assertArrayEquals(Layout.pack(turned, 1.0).points, Layout.pack(aligned, 1.0).points, 0f)
    }
}
