package us.alumino.worktime.map

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import us.alumino.worktime.debug.SyntheticWorld

/**
 * [Layout.solve] gives the same result, to the bit, whether components are solved in
 * parallel or one after another: on the full model, the sparse fallback, tiny components
 * and a simulated world, cold and warm.
 */
class LayoutParallelTest {

    private fun graph(n: Int, edges: List<Triple<Int, Int, Double>>): CoGraph {
        val es = edges.map { (a, b, d) -> Edge(a, b, 10, 0.5, d, 0.4 + 0.5 * ((a * 7 + b) % 5) / 4) }
            .sortedWith(compareBy({ it.a }, { it.b }))
        val parent = IntArray(n) { it }
        fun find(x: Int): Int = if (parent[x] == x) x else find(parent[x])
        for (e in es) parent[maxOf(find(e.a), find(e.b))] = minOf(find(e.a), find(e.b))
        val comps = (0 until n).groupBy(::find).values.sortedWith(compareByDescending<List<Int>> { it.size }.thenBy { it.first() })
        return CoGraph((0 until n).map { Node("n$it", "", 10, -50) }, es, comps, 0)
    }

    /** A rows × cols grid with spacing [m], plus a few diagonals so it is not too regular. */
    private fun grid(rows: Int, cols: Int, m: Double, offset: Int = 0) = buildList {
        for (r in 0 until rows) for (c in 0 until cols) {
            val i = offset + r * cols + c
            if (c < cols - 1) add(Triple(i, i + 1, m))
            if (r < rows - 1) add(Triple(i, i + cols, m))
            if (r < rows - 1 && c < cols - 1 && (r + c) % 3 == 0) add(Triple(i, i + cols + 1, 1.4 * m))
        }
    }

    private fun assertSame(g: CoGraph, previous: Map<String, Point> = emptyMap()) {
        val sequential = Layout.solve(g, previous, parallel = false)
        val parallel = Layout.solve(g, previous, parallel = true)
        assertEquals(sequential.iterations, parallel.iterations)
        assertEquals(sequential.stress, parallel.stress, 0.0)
        assertArrayEquals(Layout.pack(sequential, 1.0).points, Layout.pack(parallel, 1.0).points, 0f)
    }

    @Test
    fun handMadeGraphs() {
        // Full model (≤ MAX_FULL), sparse fallback (450 > MAX_FULL), tiny components, a pair.
        assertSame(graph(16 + 450 + 3 + 2, grid(4, 4, 3.0) + grid(15, 30, 2.0, 16) + listOf(Triple(466, 467, 2.0), Triple(467, 468, 2.0), Triple(469, 470, 5.0))))
        // A near-clique, as one-off places are.
        val clique = buildList { for (a in 0 until 40) for (b in a + 1 until 40) if ((a + b) % 7 != 0) add(Triple(a, b, 5.0 + (a * b) % 11)) }
        assertSame(graph(40, clique))
    }

    @Test
    fun smallWorldColdAndWarm() {
        val world = SyntheticWorld.generate(SyntheticWorld.Preset.SMALL)
        val (nodes, pairs) = Aggregates.fromRows(world.rows)
        val g = Cooccurrence.build(nodes, pairs, grouping = true)
        assertSame(g)
        // Warm start from the first day's layout.
        val firstDay = world.rows.filter { it.scannedAtMs < world.rows.first().scannedAtMs + SyntheticWorld.DAY_MS }
        val (n1, p1) = Aggregates.fromRows(firstDay)
        val g1 = Cooccurrence.build(n1, p1, grouping = true)
        val l1 = Layout.compute(g1)
        assertSame(g, g1.nodes.indices.associate { g1.nodes[it].bssid to Point(l1.x(it).toDouble(), l1.y(it).toDouble()) })
    }
}
