package us.alumino.worktime.debug

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import us.alumino.worktime.map.Aggregates
import us.alumino.worktime.map.Cooccurrence
import us.alumino.worktime.debug.SyntheticWorld.Preset

class SyntheticWorldTest {

    @Test
    fun sameSeedSameWorld() {
        val a = SyntheticWorld.generate(Preset.SMALL, seed = 7)
        val b = SyntheticWorld.generate(Preset.SMALL, seed = 7)
        assertEquals(a.rows, b.rows)
        assertEquals(a.work, b.work)
        assertNotEquals(a.rows, SyntheticWorld.generate(Preset.SMALL, seed = 8).rows)
    }

    @Test
    fun smallWorldHasTheIntendedShape() {
        val world = SyntheticWorld.generate(Preset.SMALL)
        val scans = world.rows.groupBy { it.eventId }.values
        assertEquals(Preset.SMALL.days * SyntheticWorld.SLOTS_PER_DAY * 3, scans.size)
        assertTrue(scans.all { s -> s.count { it.ageMs == 0L } <= SyntheticWorld.MAX_RESULTS })
        // Three scans per slot, about a minute apart.
        for (slot in world.rows.groupBy { it.slotStartMs }.values) {
            val times = slot.map { it.scannedAtMs }.distinct().sorted()
            assertEquals(3, times.size)
            assertTrue(times.zipWithNext { x, y -> y - x }.all { it in 55_000L..65_000L })
        }

        val (nodes, pairs) = Aggregates.fromRows(world.rows)
        val g = Cooccurrence.build(nodes, pairs, scanCount = scans.size)
        val index = g.nodes.withIndex().associate { (i, n) -> n.bssid to i }
        fun componentOf(bssid: String) = g.components.indexOfFirst { index.getValue(bssid) in it }
        val home = componentOf(world.home[0])
        val work = componentOf(world.work[0])
        assertTrue(world.work.all { componentOf(it) == work })
        assertNotEquals(home, work)
        assertTrue("home ${g.components[home].size}", g.components[home].size >= 100)
        assertTrue("office ${g.components[work].size}", g.components[work].size >= 200)
        // One-off places come out as near-cliques of 20–90 APs.
        val edges = g.edges.groupingBy { e -> g.components.indexOfFirst { e.a in it } }.eachCount()
        assertTrue(g.components.indices.any { c ->
            val n = g.components[c].size
            n in 15..90 && (edges[c] ?: 0) >= 0.8 * n * (n - 1) / 2
        })

        // Grouping finds the virtual BSSIDs (2–4 per radio) of the AP next to the desk, the
        // first in [World.work]; APs at the edge of hearing can stay apart.
        val grouped = Cooccurrence.build(nodes, pairs, grouping = true, scanCount = scans.size)
        assertTrue(grouped.nodes.size < g.nodes.size)
        for (b in world.work.take(2)) assertTrue(grouped.nodes.single { b in it.members }.members.size >= 2)
    }
}
