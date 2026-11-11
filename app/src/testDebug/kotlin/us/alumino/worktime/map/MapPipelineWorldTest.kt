package us.alumino.worktime.map

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import us.alumino.worktime.data.MapVersion
import us.alumino.worktime.debug.SyntheticWorld

/** [MapPipeline] and [PairTable] on the `small` [SyntheticWorld]. */
class MapPipelineWorldTest {

    private val world = SyntheticWorld.generate(SyntheticWorld.Preset.SMALL)
    private val aggregates = Aggregates.fromRows(world.rows)
    private val nodes = aggregates.first
    /** As the database returns them: count ≥ 2, in primary-key order. */
    private val pairs = aggregates.second.filter { it.count >= Cooccurrence.MIN_COUNT }
    private val version = MapVersion(nodes.size, nodes.sumOf { it.scans.toLong() }, nodes.maxOf { it.lastSeenMs })

    private fun input(table: PairTable = PairTable.of(nodes, pairs)) =
        MapInput(table, 42, nodes.minOf { it.firstSeenMs }, version)

    @Test
    fun snapshotIsConsistent() {
        for (grouping in listOf(false, true)) {
            val s = MapPipeline.run(input(), grouping, emptyMap(), null)
            val g = s.graph
            assertEquals(grouping, s.grouping)
            assertEquals(version, s.version)
            assertEquals(42, g.scanCount)
            assertEquals(g.components.size, s.solved.parts.size)
            assertEquals(2 * g.nodes.size, s.reference.points.size)
            assertTrue(s.reference.points.all { it.isFinite() })
            g.nodes.forEachIndexed { i, n -> assertEquals(i, s.indexOf(n.bssid)) }
            // Communities partition the nodes, each within one component.
            assertEquals(g.nodes.indices.toList(), s.communities.flatten().sorted())
            val componentOf = IntArray(g.nodes.size).also { a -> g.components.forEachIndexed { k, c -> c.forEach { a[it] = k } } }
            for (c in s.communities) assertEquals(1, c.map { componentOf[it] }.distinct().size)
            assertEquals(Communities.detect(g), s.communities)
        }
    }

    @Test
    fun deterministic() {
        val a = MapPipeline.run(input(), true, emptyMap(), null)
        val b = MapPipeline.run(input(), true, emptyMap(), null)
        assertArrayEquals(a.reference.points, b.reference.points, 0f)
        assertEquals(a.communities, b.communities)
        assertEquals(a.graph, b.graph)
        // Warm start from the first and aligned to it, twice: still the same.
        val stored = a.graph.nodes.indices.associate { a.graph.nodes[it].bssid to Point(a.reference.x(it).toDouble(), a.reference.y(it).toDouble()) }
        val c = MapPipeline.run(input(), true, stored, a)
        val d = MapPipeline.run(input(), true, stored, a)
        assertArrayEquals(c.reference.points, d.reference.points, 0f)
    }

    @Test
    fun chunkedIngestionEqualsWholeList() {
        val whole = PairTable.of(nodes, pairs)
        // Pages as the keyset query returns them, plus pairs it would filter out (count 1).
        val builder = PairTable.Builder(nodes)
        aggregates.second.chunked(97).forEach { builder.add(it) }
        val chunked = builder.build()
        assertEquals(whole.size, chunked.size)
        for (k in 0 until whole.size) {
            assertEquals(whole.a(k), chunked.a(k))
            assertEquals(whole.b(k), chunked.b(k))
            assertEquals(whole.count(k), chunked.count(k))
            assertEquals(whole.bound2(k), chunked.bound2(k), 0.0)
        }
        assertEquals(whole.sameBlock, chunked.sameBlock)
        for (grouping in listOf(false, true)) {
            assertEquals(Cooccurrence.build(whole, grouping), Cooccurrence.build(chunked, grouping))
            val a = MapPipeline.run(input(whole), grouping, emptyMap(), null)
            val b = MapPipeline.run(input(chunked), grouping, emptyMap(), null)
            assertArrayEquals(a.reference.points, b.reference.points, 0f)
        }
    }

    @Test
    fun pairsOfUnknownNodesAreDropped() {
        // A pair whose BSSIDs were not read with the nodes (a scan landed in between).
        val table = PairTable.of(nodes.drop(1), pairs)
        val gone = nodes.first().bssid
        assertEquals(pairs.count { it.a != gone && it.b != gone }, table.size)
    }
}
