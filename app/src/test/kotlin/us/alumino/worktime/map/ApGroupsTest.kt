package us.alumino.worktime.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import us.alumino.worktime.data.SightingRow

class ApGroupsTest {

    private fun row(eventId: Long, bssid: String, rssi: Int, freq: Int = 0) =
        SightingRow(eventId, slotStartMs = 0, scannedAtMs = eventId * 1000, source = "scan", bssid, "", rssi, 0, freq, 0)

    /** Builds scans from (eventId, bssid, rssi, freq) sightings. */
    private fun scans(rows: List<SightingRow>) = rows.groupBy { it.eventId }.values.toList()

    private fun bssid(last: Char) = "00:11:22:33:44:5$last"

    @Test
    fun alwaysCoSeenWithSimilarRssiMerges() {
        val rows = (1L..10L).flatMap { e ->
            listOf(row(e, bssid('0'), -50 - e.toInt()), row(e, bssid('1'), -53 - e.toInt()), row(e, "aa:aa:aa:aa:aa:aa", -70))
        }
        val g = ApGroups.find(scans(rows))
        assertEquals(mapOf(bssid('0') to bssid('0'), bssid('1') to bssid('0')), g.keyOf)
        assertEquals(mapOf(bssid('0') to listOf(bssid('0'), bssid('1'))), g.members)
    }

    @Test
    fun sameBlockNeverCoSeenStaysApart() {
        val rows = (1L..10L).map { row(it, bssid('0'), -50) } + (11L..20L).map { row(it, bssid('1'), -50) }
        assertTrue(ApGroups.find(scans(rows)).keyOf.isEmpty())
    }

    @Test
    fun sameBandTwentyDbApartStaysApart() {
        val rows = (1L..10L).flatMap { e ->
            listOf(row(e, bssid('0'), -45, 5180), row(e, bssid('1'), -65, 5200))
        }
        assertTrue(ApGroups.find(scans(rows)).keyOf.isEmpty())
        // Unknown bands get the same test.
        val unknown = (1L..10L).flatMap { e -> listOf(row(e, bssid('0'), -45), row(e, bssid('1'), -65)) }
        assertTrue(ApGroups.find(scans(unknown)).keyOf.isEmpty())
    }

    @Test
    fun differentBandsNeedOnlyJaccard() {
        // 2.4 GHz is 20 dB stronger than 6 GHz: different radios, still one AP.
        val rows = (1L..10L).flatMap { e ->
            listOf(row(e, bssid('0'), -45, 2412), row(e, bssid('1'), -65, 5180), row(e, bssid('2'), -70, 5955))
        }
        val g = ApGroups.find(scans(rows))
        assertEquals(listOf(bssid('0'), bssid('1'), bssid('2')), g.members[bssid('0')])
    }

    @Test
    fun tooFewSharedScansOrLowJaccardStayApart() {
        val few = (1L..4L).flatMap { e -> listOf(row(e, bssid('0'), -50), row(e, bssid('1'), -50)) }
        assertTrue(ApGroups.find(scans(few)).keyOf.isEmpty())
        // 10 shared of 15: Jaccard 0.67.
        val low = (1L..10L).flatMap { e -> listOf(row(e, bssid('0'), -50), row(e, bssid('1'), -50)) } +
            (11L..15L).map { row(it, bssid('0'), -50) }
        assertTrue(ApGroups.find(scans(low)).keyOf.isEmpty())
    }

    @Test
    fun twoApsInOneBlockMakeTwoGroups() {
        // x0–x3 near the phone in scans 1–10, x8–xb in scans 11–20; a few scans hear both,
        // at very different strengths, which must not bridge them.
        val a = listOf('0', '1', '2', '3').map(::bssid)
        val b = listOf('8', '9', 'a', 'b').map(::bssid)
        val rows = (1L..10L).flatMap { e -> a.map { row(e, it, -50) } } +
            (11L..20L).flatMap { e -> b.map { row(e, it, -60) } } +
            (21L..22L).flatMap { e -> a.map { row(e, it, -45) } + b.map { row(e, it, -80) } }
        val g = ApGroups.find(scans(rows))
        assertEquals(mapOf(a.first() to a, b.first() to b), g.members)
        assertEquals(b.first(), g.key(b.last()))
        assertEquals("other", g.key("other"))
    }

    @Test
    fun chainOfNeighboursIsNotOneGroup() {
        // RSSI steps of 6 dB: a–b and b–c pass (6 ≤ 8), a–c does not (12).
        val a = bssid('0')
        val b = bssid('1')
        val c = bssid('2')
        val rows = (1L..10L).flatMap { e -> listOf(row(e, a, -50), row(e, b, -56), row(e, c, -62)) }
        val g = ApGroups.find(scans(rows))
        assertEquals(mapOf(a to listOf(a, b)), g.members)
        assertEquals(c, g.key(c))
    }

    @Test
    fun cooccurrenceCollapsesGroups() {
        val ap = listOf('0', '1', '2').map(::bssid)
        val rows = (1L..6L).flatMap { e ->
            listOf(
                row(e, ap[0], -60, 2412).copy(ssid = if (e == 6L) "Corp" else ""),
                row(e, ap[1], -55, 5180).copy(ssid = "Guest"),
                row(e, ap[2], -70, 5955),
                row(e, "aa:aa:aa:aa:aa:aa", -70),
            )
        }
        val g = Cooccurrence.build(rows, grouping = true)
        assertEquals(2, g.nodes.size)
        val n = g.nodes.first { it.grouped }
        assertEquals(ap, n.members)
        assertEquals(ap[0], n.bssid)
        assertEquals(6, n.scans)
        assertEquals(-55, n.bestRssi)
        assertEquals(listOf("Corp", "Guest"), n.ssids)
        assertEquals(listOf(2412, 5180, 5955), n.memberFrequencies)
        assertEquals("33:44:5* ·3", n.shortLabel)
        assertEquals(6, g.edges.single().count)

        val flat = Cooccurrence.build(rows, grouping = false)
        assertEquals(4, flat.nodes.size)
        assertEquals("33:44:50", flat.nodes.first().shortLabel)
    }
}
