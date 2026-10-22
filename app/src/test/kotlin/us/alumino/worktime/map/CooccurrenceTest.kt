package us.alumino.worktime.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import us.alumino.worktime.data.SightingRow

class CooccurrenceTest {

    private fun row(
        eventId: Long,
        bssid: String,
        rssi: Int = -60,
        ageMs: Long = 0,
        ssid: String = "",
        freq: Int = 0,
        width: Int = 0,
    ) = SightingRow(eventId, slotStartMs = 0, scannedAtMs = eventId * 1000, source = "scan", bssid, ssid, rssi, ageMs, freq, width)

    private fun scan(eventId: Long, vararg bssids: String) = bssids.map { row(eventId, it) }

    private fun CoGraph.names(): List<Set<String>> = components.map { c -> c.map { nodes[it].bssid }.toSet() }

    private fun CoGraph.edge(a: String, b: String): Edge? {
        val ia = nodes.indexOfFirst { it.bssid == a }
        val ib = nodes.indexOfFirst { it.bssid == b }
        return edges.find { (it.a == ia && it.b == ib) || (it.a == ib && it.b == ia) }
    }

    @Test
    fun separateComponents() {
        val g = Cooccurrence.build(scan(1, "a", "b", "c") + scan(2, "a", "b", "c") + scan(3, "d", "e") + scan(4, "d", "e"))
        assertEquals(listOf(setOf("a", "b", "c"), setOf("d", "e")), g.names())
        assertEquals(4, g.edges.size)
        assertEquals(4, g.scanCount)
    }

    @Test
    fun singleSharedScanIsNoEdge() {
        // a and c are seen together 10 times, a and b only once.
        val rows = (1L..10L).flatMap { scan(it, "a", "c") } + scan(11, "a", "b") + scan(12, "b", "x") + scan(13, "b", "x")
        val g = Cooccurrence.build(rows)
        assertNull(g.edge("a", "b"))
        assertEquals(listOf(setOf("a", "c"), setOf("b", "x")), g.names())
    }

    @Test
    fun staleSightingsAndLoneNetworksAreDropped() {
        val rows = scan(1, "a", "b") + scan(2, "a", "b") +
            row(1, "c", ageMs = 31_000) + row(2, "c", ageMs = 31_000) +
            row(3, "a") + row(4, "a") // single-network scans
        val g = Cooccurrence.build(rows)
        assertEquals(listOf("a", "b"), g.nodes.map { it.bssid })
        assertEquals(2, g.nodes[0].scans)
        assertEquals(2, g.scanCount)
    }

    @Test
    fun boundUsesSecondSmallest() {
        // r(-40) = 1 m, r(-67) = 10 m. Bounds: 2 (spurious), 11, 20.
        val rows = listOf(
            row(1, "a", -40), row(1, "b", -40),
            row(2, "a", -40), row(2, "b", -67),
            row(3, "a", -67), row(3, "b", -67),
        )
        val e = Cooccurrence.build(rows).edges.single()
        assertEquals(3, e.count)
        assertEquals(1.0, e.jaccard, 1e-9)
        assertEquals(11.0 * 0.5, e.distance, 1e-6)
        assertEquals(3.0 / Cooccurrence.CONFIDENT_COUNT, e.weight, 1e-9)
    }

    @Test
    fun jaccardAndNodeStats() {
        val rows = scan(1, "a", "b") + scan(2, "a", "b") + scan(3, "a", "c") + scan(4, "a", "c") +
            listOf(row(5, "a", -50, ssid = "Office"), row(5, "c"))
        val g = Cooccurrence.build(rows)
        val ab = g.edge("a", "b")!!
        assertEquals(2.0 / (5 + 2 - 2), ab.jaccard, 1e-9)
        val a = g.nodes.first { it.bssid == "a" }
        assertEquals(Node("a", "Office", 5, -50, 0, 0, firstSeenMs = 1000, lastSeenMs = 5000), a)
    }

    @Test
    fun bandIsMostCommonNonZeroFrequency() {
        val rows = listOf(
            row(1, "a", freq = 5180, width = 80), row(1, "b", freq = 2412, width = 20),
            row(2, "a", freq = 5180, width = 80), row(2, "b"),
            row(3, "a", freq = 2437, width = 20), row(3, "b"),
            row(4, "a"), row(4, "b"),
        )
        val g = Cooccurrence.build(rows)
        val a = g.nodes.first { it.bssid == "a" }
        assertEquals(5180 to 80, a.frequencyMhz to a.channelWidthMhz)
        val b = g.nodes.first { it.bssid == "b" }
        assertEquals(2412 to 20, b.frequencyMhz to b.channelWidthMhz)
    }
}
