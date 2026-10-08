package us.alumino.worktime.scan

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import us.alumino.worktime.scan.Matcher.Target
import us.alumino.worktime.scan.WifiScanner.Network

class MatcherTest {

    private val office = "aa:bb:cc:dd:ee:01"
    private val office2 = "aa:bb:cc:dd:ee:02"
    private val other = "11:22:33:44:55:66"
    private val home = "99:88:77:66:55:44"

    private fun net(bssid: String, rssi: Int, ageMs: Long = 1_000) = Network(bssid, "", rssi, ageMs)

    /** Old single-set API on top of the multi-target one: one target, id 1. */
    private fun single(
        bssids: Set<String>,
        minRssi: Int?,
        connected: Pair<String, Int>?,
        networks: List<Network>,
    ): Matcher.Match? {
        val matches = Matcher.evaluate(listOf(Target(1, bssids, minRssi)), connected, networks)
        assertTrue("at most one match per target", matches.size <= 1)
        return matches.firstOrNull()?.also { assertEquals(1L, it.locationId) }
    }

    @Test fun memberMatches() {
        val r = single(setOf(office), null, null, listOf(net(other, -40), net(office, -70)))!!
        assertEquals(-70, r.rssi)
        assertEquals("scan", r.via)
        assertEquals(1_000L, r.ageMs)
        assertEquals(office, r.bssid)
    }

    @Test fun nonMemberDoesNotMatch() {
        assertNull(single(setOf(office), null, null, listOf(net(other, -40))))
    }

    @Test fun caseInsensitive() {
        val r = single(setOf(office), null, null, listOf(net(office.uppercase(), -60)))
        assertTrue(r != null)
        assertEquals(office, r!!.bssid)
        assertTrue(single(setOf(office.uppercase()), null, null, listOf(net(office, -60))) != null)
    }

    @Test fun thresholdOff() =
        assertTrue(single(setOf(office), null, null, listOf(net(office, -95))) != null)

    @Test fun thresholdOn() {
        assertNull(single(setOf(office), -80, null, listOf(net(office, -81))))
        assertTrue(single(setOf(office), -80, null, listOf(net(office, -80))) != null)
    }

    @Test fun staleRejected() {
        val fiveMin = 5 * 60_000L
        assertNull(single(setOf(office), null, null, listOf(net(office, -50, fiveMin))))
        assertTrue(single(setOf(office), null, null, listOf(net(office, -50, fiveMin - 1))) != null)
    }

    @Test fun connectedWins() {
        val r = single(setOf(office), null, office.uppercase() to -55, emptyList())!!
        assertEquals("connected", r.via)
        assertEquals(-55, r.rssi)
        assertEquals(office, r.bssid)
        assertNull(r.ageMs)
    }

    @Test fun connectedRespectsThreshold() {
        assertNull(single(setOf(office), -60, office to -70, emptyList()))
        // Falls through to scan results when the connected AP is too weak.
        val viaScan = single(setOf(office, office2), -60, office to -70, listOf(net(office2, -50)))!!
        assertEquals("scan", viaScan.via)
        assertEquals(office2, viaScan.bssid)
    }

    @Test fun connectedNonMemberIgnored() {
        assertNull(single(setOf(office), null, other to -40, emptyList()))
    }

    @Test fun strongestChosen() {
        val r = single(
            setOf(office, office2),
            null,
            null,
            listOf(net(office, -75), net(office2, -52), net(other, -30)),
        )!!
        assertEquals(-52, r.rssi)
        assertEquals(office2, r.bssid)
    }

    @Test fun strongestIgnoresStale() {
        val r = single(
            setOf(office, office2),
            null,
            null,
            listOf(net(office, -75), net(office2, -40, ageMs = 10 * 60_000L)),
        )!!
        assertEquals(-75, r.rssi)
    }

    @Test fun emptyTargets() {
        assertNull(single(emptySet(), null, office to -40, listOf(net(office, -40))))
    }

    // --- multiple targets ---

    @Test fun emptyTargetList() {
        assertEquals(
            emptyList<Matcher.Match>(),
            Matcher.evaluate(emptyList(), office to -40, listOf(net(office, -40))),
        )
    }

    @Test fun twoTargetsBothMatchOneScan() {
        val matches = Matcher.evaluate(
            listOf(Target(1, setOf(office), null), Target(2, setOf(home), null)),
            office to -45,
            listOf(net(office, -45), net(home, -70, ageMs = 2_000), net(other, -30)),
        )
        assertEquals(listOf(1L, 2L), matches.map { it.locationId })
        assertEquals("connected", matches[0].via)
        assertEquals(-45, matches[0].rssi)
        assertEquals("scan", matches[1].via)
        assertEquals(home, matches[1].bssid)
        assertEquals(-70, matches[1].rssi)
        assertEquals(2_000L, matches[1].ageMs)
    }

    @Test fun sharedBssidMatchesBothTargets() {
        val matches = Matcher.evaluate(
            listOf(Target(1, setOf(office), null), Target(2, setOf(office, home), null)),
            null,
            listOf(net(office, -60)),
        )
        assertEquals(listOf(1L, 2L), matches.map { it.locationId })
        assertTrue(matches.all { it.bssid == office && it.rssi == -60 })
    }

    @Test fun perTargetThresholds() {
        val networks = listOf(net(office, -70), net(home, -70))
        val matches = Matcher.evaluate(
            listOf(Target(1, setOf(office), -75), Target(2, setOf(home), -65)),
            null,
            networks,
        )
        assertEquals(listOf(1L), matches.map { it.locationId })
        assertFalse(matches.any { it.locationId == 2L })
    }

    @Test fun targetWithoutBssidsIgnored() {
        val matches = Matcher.evaluate(
            listOf(Target(1, emptySet(), null), Target(2, setOf(office), null)),
            null,
            listOf(net(office, -60)),
        )
        assertEquals(listOf(2L), matches.map { it.locationId })
    }
}
