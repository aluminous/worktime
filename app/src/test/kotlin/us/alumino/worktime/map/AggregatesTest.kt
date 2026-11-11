package us.alumino.worktime.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import us.alumino.worktime.data.NodeAgg
import us.alumino.worktime.data.Sighting
import us.alumino.worktime.data.SightingRow
import kotlin.random.Random

class AggregatesTest {

    private fun s(bssid: String, rssi: Int, freq: Int = 0, ageMs: Long = 0, ssid: String = "") =
        Sighting(0, bssid, ssid, rssi, ageMs, freq, 0)

    /** Pair a–b after recording scans heard at the given (rssi_a, rssi_b), in order. */
    private fun pairAfter(vararg scans: Pair<Int, Int>) = scans.fold(null as us.alumino.worktime.data.PairAgg?) { acc, (ra, rb) ->
        val (_, pairs) = Aggregates.scan(1000, listOf(s("a", ra), s("b", rb)))
        Aggregates.merge(acc, pairs.single())
    }!!

    @Test
    fun boundsKeepTheTwoSmallestInAnyOrder() {
        // r(-40) = 1 m, r(-67) = 10 m: bounds 2, 11, 20.
        val orders = listOf(
            listOf(-40 to -40, -40 to -67, -67 to -67),
            listOf(-67 to -67, -40 to -67, -40 to -40),
            listOf(-40 to -67, -67 to -67, -40 to -40),
            listOf(-67 to -67, -40 to -40, -40 to -67),
        )
        for (order in orders) {
            val p = pairAfter(*order.toTypedArray())
            assertEquals(3, p.count)
            assertEquals(2.0, p.bound1, 1e-6)
            assertEquals(11.0, p.bound2, 1e-6)
        }
    }

    @Test
    fun firstScanHasNoSecondBound() {
        val p = pairAfter(-40 to -40)
        assertEquals(1, p.count)
        assertEquals(2.0, p.bound1, 1e-6)
        assertEquals(Double.POSITIVE_INFINITY, p.bound2, 0.0)
        // A larger bound becomes the second; an equal one too.
        assertEquals(11.0, Aggregates.merge(p, Aggregates.scan(0, listOf(s("a", -40), s("b", -67))).second.single()).bound2, 1e-6)
        assertEquals(2.0, Aggregates.merge(p, Aggregates.scan(0, listOf(s("a", -40), s("b", -40))).second.single()).bound2, 1e-6)
    }

    @Test
    fun deltaOnlyOnTheSameBand() {
        fun pair(fa: Int, fb: Int) = Aggregates.scan(0, listOf(s("a", -50, fa), s("b", -70, fb))).second.single()
        // 2.4 vs 5 GHz: not compared.
        pair(2412, 5180).let { assertEquals(0, it.sameBandCount); assertEquals(0.0, it.deltaSumDb, 0.0) }
        // Same band, or either unknown: compared.
        for ((fa, fb) in listOf(5180 to 5500, 0 to 5180, 2412 to 0, 0 to 0)) {
            pair(fa, fb).let { assertEquals(1, it.sameBandCount); assertEquals(20.0, it.deltaSumDb, 0.0) }
        }
        val merged = Aggregates.merge(Aggregates.merge(pair(5180, 5180), pair(2412, 5180)), pair(0, 5180))
        assertEquals(3, merged.count)
        assertEquals(2, merged.sameBandCount)
        assertEquals(40.0, merged.deltaSumDb, 0.0)
    }

    @Test
    fun scanFiltersLikeCooccurrence() {
        // Stale entries dropped, duplicates keep the strongest, sorted a < b.
        val (nodes, pairs) = Aggregates.scan(5, listOf(s("b", -70), s("a", -60), s("b", -50), s("c", -40, ageMs = 31_000)))
        assertEquals(listOf("a", "b"), nodes.map { it.bssid })
        assertEquals(-50, nodes[1].bestRssi)
        assertEquals("a" to "b", pairs.single().let { it.a to it.b })
        // A lone network updates the node but counts no scan and makes no pair.
        val (lone, none) = Aggregates.scan(9, listOf(s("a", -30, ssid = "X")))
        assertEquals(0, lone.single().scans)
        assertTrue(none.isEmpty())
        val a = Aggregates.merge(nodes[0], lone.single())
        assertEquals(1, a.scans)
        assertEquals(-60, a.bestRssi)
        assertEquals("X", a.ssid)
        assertEquals(5L to 9L, a.firstSeenMs to a.lastSeenMs)
        assertEquals(NodeAgg.NO_RSSI, lone.single().bestRssi)
    }

    /** Random scans over three places with some shared, stale and lone-network scans. */
    private fun simulate(seed: Int): List<SightingRow> {
        val rnd = Random(seed)
        val places = listOf(
            (0 until 12).map { "aa:00:00:00:00:%02x".format(it) },
            (0 until 8).map { "bb:00:00:00:00:%02x".format(it) },
            listOf("cc:00:00:00:00:01", "aa:00:00:00:00:00", "dd:00:00:00:00:01"),
        )
        val rows = ArrayList<SightingRow>()
        for (id in 1L..400L) {
            val place = places[rnd.nextInt(places.size)]
            val n = if (rnd.nextInt(20) == 0) 1 else rnd.nextInt(2, place.size + 1)
            for (b in place.shuffled(rnd).take(n)) {
                val age = if (rnd.nextInt(15) == 0) 60_000L else 0L
                rows += SightingRow(id, 0, id * 60_000, "scan", b, if (rnd.nextBoolean()) "Net" else "", rnd.nextInt(-90, -35), age, 0, 0)
            }
        }
        return rows
    }

    @Test
    fun aggregatesBuildTheSameGraphAsRawRows() {
        for (seed in 1..5) {
            val rows = simulate(seed)
            val raw = Cooccurrence.build(rows)
            val (nodes, pairs) = Aggregates.fromRows(rows)
            val agg = Cooccurrence.build(nodes, pairs.filter { it.count >= Cooccurrence.MIN_COUNT })
            assertEquals(raw.nodes.map { it.bssid }, agg.nodes.map { it.bssid })
            assertEquals(raw.nodes.map { it.scans }, agg.nodes.map { it.scans })
            assertEquals(raw.nodes.map { it.bestRssi }, agg.nodes.map { it.bestRssi })
            assertEquals(raw.edges.size, agg.edges.size)
            assertTrue(raw.edges.isNotEmpty())
            for ((e, f) in raw.edges.zip(agg.edges)) {
                assertEquals(e.a to e.b, f.a to f.b)
                assertEquals(e.count, f.count)
                assertEquals(e.jaccard, f.jaccard, 1e-6)
                assertEquals(e.distance, f.distance, 1e-6)
                assertEquals(e.weight, f.weight, 1e-6)
            }
            assertEquals(raw.components, agg.components)
        }
    }

    @Test
    fun aggregatesFindTheSameGroups() {
        // Two radios of one AP (always together, ~same strength) and a neighbour in the same block.
        val rnd = Random(7)
        val rows = ArrayList<SightingRow>()
        for (id in 1L..40L) {
            val base = rnd.nextInt(-75, -45)
            fun add(b: String, rssi: Int) = rows.add(SightingRow(id, 0, id, "scan", b, "", rssi, 0, 5180, 80))
            add("00:11:22:33:44:50", base)
            add("00:11:22:33:44:51", base + rnd.nextInt(-3, 4))
            if (id % 3 == 0L) add("00:11:22:33:44:52", base - 25)
            add("99:00:00:00:00:01", -60)
        }
        val scans = rows.groupBy { it.eventId }.values.toList()
        val (nodes, pairs) = Aggregates.fromRows(rows)
        val raw = ApGroups.find(scans)
        val agg = ApGroups.find(nodes, pairs)
        assertEquals(mapOf("00:11:22:33:44:50" to listOf("00:11:22:33:44:50", "00:11:22:33:44:51")), raw.members)
        assertEquals(raw.members, agg.members)
        // Grouped graphs agree on the nodes.
        val g = Cooccurrence.build(nodes, pairs, grouping = true)
        assertEquals(Cooccurrence.build(rows, grouping = true).nodes.map { it.bssid to it.members }, g.nodes.map { it.bssid to it.members })
    }

    @Test
    fun pruneRunsAtMostDaily() {
        val day = Aggregates.PRUNE_INTERVAL_MS
        assertTrue(Aggregates.pruneDue(0, 1_800_000_000_000)) // never pruned
        assertTrue(!Aggregates.pruneDue(1_000 * day, 1_000 * day))
        assertTrue(!Aggregates.pruneDue(1_000 * day, 1_001 * day - 1))
        assertTrue(Aggregates.pruneDue(1_000 * day, 1_001 * day))
        assertTrue(Aggregates.pruneDue(1_000 * day, 999 * day)) // clock went back
    }

    @Test
    fun onlyOldPairsSeenOnceArePruned() {
        val cutoff = 10_000L
        fun p(count: Int, lastSeenMs: Long) = us.alumino.worktime.data.PairAgg("a", "b", count, 1.0, 2.0, 0, 0.0, lastSeenMs)
        assertTrue(!Aggregates.keepPair(p(1, cutoff - 1), cutoff))
        assertTrue(Aggregates.keepPair(p(1, cutoff), cutoff))
        assertTrue(Aggregates.keepPair(p(2, 0), cutoff))
        assertTrue(Aggregates.keepPair(p(Cooccurrence.MIN_COUNT, 0), cutoff))
        assertEquals(30, Aggregates.PAIR_ONCE_TTL_DAYS)
    }

    @Test
    fun pruningARebuildRemovesNothing() {
        // Rebuild input: sightings still in the raw window at "now". Every pair it produces
        // (once-seen ones included) survives the once-seen prune at the same moment.
        val now = 100L * 86_400_000L
        val windowStart = us.alumino.worktime.data.Sightings.windowStartMs(now)
        assertEquals(windowStart, Aggregates.pairOnceTtlStartMs(now))
        val rnd = Random(7)
        val rows = ArrayList<SightingRow>()
        for (id in 1L..200L) {
            val at = rnd.nextLong(windowStart, now + 1)
            for (b in (0 until 30).shuffled(rnd).take(rnd.nextInt(2, 8))) {
                rows += SightingRow(id, 0, at, "scan", "b%02d".format(b), "", rnd.nextInt(-90, -35), 0, 0, 0)
            }
        }
        val (_, pairs) = Aggregates.fromRows(rows.sortedBy { it.eventId })
        assertTrue(pairs.any { it.count == 1 })
        assertTrue(pairs.all { Aggregates.keepPair(it, Aggregates.pairOnceTtlStartMs(now)) })
    }
}
