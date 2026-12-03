package us.alumino.worktime.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import us.alumino.worktime.data.MapVersion
import us.alumino.worktime.data.NodeAgg
import us.alumino.worktime.data.PairAgg

/** [MapSnapshot.component]: the map filtered to one connected component. */
class MapFocusTest {

    private fun node(bssid: String, lastSeenMs: Long = 2_000) = NodeAgg(bssid, "", 10, 1_000, lastSeenMs, -50, 0, 0)
    private fun pair(a: String, b: String, bound: Double = 12.0) = PairAgg(a, b, 8, bound - 2, bound, 0, 0.0, 2_000)

    /**
     * Three components with interleaved node indices: a 7-node one (a triangle and a 4-clique-ish
     * cluster joined by a long bridge, so it can split into communities), a triangle, and the
     * singleton n08 (no pairs).
     */
    private fun snapshot(): MapSnapshot {
        val names = (1..11).map { "n%02d".format(it) }
        // Spread over the fade window, so the scene's fades differ per node.
        val nodes = names.mapIndexed { i, n -> node(n, lastSeenMs = 1_000L + i * 4 * 86_400_000L) }
        val big = listOf("n01", "n03", "n05", "n07", "n09", "n10", "n11")
        val pairs = listOf(
            pair("n01", "n03"), pair("n01", "n05"), pair("n03", "n05"), pair("n05", "n07", 30.0),
            pair("n07", "n09"), pair("n07", "n10"), pair("n09", "n10"), pair("n09", "n11"), pair("n10", "n11"),
            pair("n02", "n04"), pair("n02", "n06"), pair("n04", "n06"),
        )
        check(pairs.all { it.a in big == it.b in big })
        val input = MapInput(PairTable.of(nodes, pairs), 7, 1_000, MapVersion(nodes.size, 40, 2_000))
        return MapPipeline.run(input, grouping = false, stored = emptyMap(), previous = null, nowMs = 40L * 86_400_000L)
    }

    private fun bssids(s: MapSnapshot) = s.graph.nodes.map { it.bssid }

    @Test
    fun keepsOnlyTheComponentReindexed() {
        val full = snapshot()
        assertTrue("components ${full.graph.components}", full.graph.components.size >= 3)
        val start = full.indexOf("n10")!!
        val sub = full.component(start)

        // Nodes: the component's, in the full map's relative order.
        assertEquals(listOf("n01", "n03", "n05", "n07", "n09", "n10", "n11"), bssids(sub))
        assertEquals(listOf(sub.graph.nodes.indices.toList()), sub.graph.components)
        assertEquals(full.graph.scanCount, sub.graph.scanCount)

        // Edges: the component's, endpoints re-indexed to the same BSSID pairs, still in (a, b) order.
        fun pairs(s: MapSnapshot) = s.graph.edges.map { s.graph.nodes[it.a].bssid to s.graph.nodes[it.b].bssid }
        val expected = pairs(full).filter { it.first in bssids(sub) }
        assertEquals(9, expected.size)
        assertEquals(expected, pairs(sub))
        assertEquals(sub.graph.edges.sortedWith(compareBy({ it.a }, { it.b })), sub.graph.edges)
        assertTrue(sub.graph.edges.all { it.a < it.b })
        val fullEdges = full.graph.edges.associateBy { full.graph.nodes[it.a].bssid to full.graph.nodes[it.b].bssid }
        for (e in sub.graph.edges) {
            val f = fullEdges.getValue(sub.graph.nodes[e.a].bssid to sub.graph.nodes[e.b].bssid)
            assertEquals(f.copy(a = e.a, b = e.b), e)
        }

        // Communities: cover the nodes exactly once, each sorted, same membership as on the full map.
        val covered = sub.communities.flatten()
        assertEquals(sub.graph.nodes.indices.toList(), covered.sorted())
        assertTrue(sub.communities.all { it == it.sorted() })
        fun named(s: MapSnapshot) = s.communities.map { c -> c.map { s.graph.nodes[it].bssid } }
        assertEquals(named(full).filter { it.first() in bssids(sub) }, named(sub))

        // Scene: built for the component, faded as on the full map.
        assertEquals(7, sub.scene.nodeCount)
        assertEquals(9, sub.scene.edgeCount)
        assertEquals(sub.communities.size, sub.scene.communityCount)
        for (i in sub.graph.nodes.indices) {
            assertEquals(full.scene.nodeFade[full.indexOf(sub.graph.nodes[i].bssid)!!], sub.scene.nodeFade[i], 0f)
        }

        // Lookups by BSSID work on the sub-snapshot; other components' nodes are gone.
        sub.graph.nodes.forEachIndexed { i, n ->
            assertEquals(i, sub.indexOf(n.bssid))
            assertEquals(i, sub.nodeOf(n.bssid))
        }
        assertEquals(null, sub.indexOf("n02"))
        assertEquals(null, sub.nodeOf("n08"))
    }

    @Test
    fun keepsTheSolvedShape() {
        val full = snapshot()
        val sub = full.component(full.indexOf("n03")!!)
        val packed = Layout.pack(full.solved, 1.0)
        val small = Layout.pack(sub.solved, 1.0)
        // Up to the packing's translation, every node is where the full map's solved part has it.
        val i0 = full.indexOf("n01")!!
        val j0 = sub.indexOf("n01")!!
        val dx = small.x(j0) - packed.x(i0)
        val dy = small.y(j0) - packed.y(i0)
        for ((j, n) in sub.graph.nodes.withIndex()) {
            val i = full.indexOf(n.bssid)!!
            assertEquals(packed.x(i) + dx, small.x(j), 1e-3f)
            assertEquals(packed.y(i) + dy, small.y(j), 1e-3f)
        }
        // The reference is the single part packed at aspect 1.
        assertEquals(small.points.toList(), sub.reference.points.toList())
        assertEquals(1, sub.reference.boxes.size)
    }

    @Test
    fun smallComponentAndSingleton() {
        val full = snapshot()
        val tri = full.component(full.indexOf("n04")!!)
        assertEquals(listOf("n02", "n04", "n06"), bssids(tri))
        assertEquals(3, tri.graph.edges.size)
        assertEquals(3, tri.scene.edgeCount)

        val single = full.component(full.indexOf("n08")!!)
        assertEquals(listOf("n08"), bssids(single))
        assertEquals(0, single.graph.edges.size)
        assertEquals(listOf(listOf(0)), single.communities)
        assertEquals(1, single.scene.nodeCount)
        assertEquals(0, single.scene.edgeCount)
        assertEquals(1, single.reference.points.size / 2)
        assertEquals(listOf("n08"), full.graph.componentOf(full.indexOf("n08")!!).map { full.graph.nodes[it].bssid })
    }

    @Test
    fun wholeGraphIsTheSameSnapshot() {
        val nodes = listOf("a", "b", "c").map { node(it) }
        val input = MapInput(PairTable.of(nodes, listOf(pair("a", "b"), pair("b", "c"))), 7, 1_000, MapVersion(3, 40, 2_000))
        val full = MapPipeline.run(input, grouping = false, stored = emptyMap(), previous = null)
        assertEquals(1, full.graph.components.size)
        assertSame(full, full.component(1))
        val other = snapshot()
        assertNotSame(other, other.component(0))
    }
}
