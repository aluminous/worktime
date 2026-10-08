package us.alumino.worktime.scan

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import us.alumino.worktime.scan.WifiScanner.Network

class MatcherTest {

    private val office = "aa:bb:cc:dd:ee:01"
    private val office2 = "aa:bb:cc:dd:ee:02"
    private val other = "11:22:33:44:55:66"

    private fun net(bssid: String, rssi: Int, ageMs: Long = 1_000) = Network(bssid, "", rssi, ageMs)

    @Test fun memberMatches() {
        val r = Matcher.evaluate(setOf(office), null, null, listOf(net(other, -40), net(office, -70)))
        assertTrue(r.matched)
        assertEquals(-70, r.rssi)
        assertEquals("scan", r.via)
        assertEquals(1_000L, r.ageMs)
    }

    @Test fun nonMemberDoesNotMatch() {
        val r = Matcher.evaluate(setOf(office), null, null, listOf(net(other, -40)))
        assertFalse(r.matched)
        assertNull(r.rssi)
        assertEquals("none", r.via)
    }

    @Test fun caseInsensitive() {
        val r = Matcher.evaluate(setOf(office), null, null, listOf(net(office.uppercase(), -60)))
        assertTrue(r.matched)
        val r2 = Matcher.evaluate(setOf(office.uppercase()), null, null, listOf(net(office, -60)))
        assertTrue(r2.matched)
    }

    @Test fun thresholdOff() =
        assertTrue(Matcher.evaluate(setOf(office), null, null, listOf(net(office, -95))).matched)

    @Test fun thresholdOn() {
        assertFalse(Matcher.evaluate(setOf(office), -80, null, listOf(net(office, -81))).matched)
        assertTrue(Matcher.evaluate(setOf(office), -80, null, listOf(net(office, -80))).matched)
    }

    @Test fun staleRejected() {
        val fiveMin = 5 * 60_000L
        assertFalse(Matcher.evaluate(setOf(office), null, null, listOf(net(office, -50, fiveMin))).matched)
        assertTrue(Matcher.evaluate(setOf(office), null, null, listOf(net(office, -50, fiveMin - 1))).matched)
    }

    @Test fun connectedWins() {
        val r = Matcher.evaluate(setOf(office), null, office.uppercase() to -55, emptyList())
        assertTrue(r.matched)
        assertEquals("connected", r.via)
        assertEquals(-55, r.rssi)
        assertNull(r.ageMs)
    }

    @Test fun connectedRespectsThreshold() {
        val weak = Matcher.evaluate(setOf(office), -60, office to -70, emptyList())
        assertFalse(weak.matched)
        // Falls through to scan results when the connected AP is too weak.
        val viaScan = Matcher.evaluate(setOf(office, office2), -60, office to -70, listOf(net(office2, -50)))
        assertTrue(viaScan.matched)
        assertEquals("scan", viaScan.via)
    }

    @Test fun connectedNonMemberIgnored() {
        val r = Matcher.evaluate(setOf(office), null, other to -40, emptyList())
        assertFalse(r.matched)
    }

    @Test fun strongestChosen() {
        val r = Matcher.evaluate(
            setOf(office, office2),
            null,
            null,
            listOf(net(office, -75), net(office2, -52), net(other, -30)),
        )
        assertEquals(-52, r.rssi)
    }

    @Test fun strongestIgnoresStale() {
        val r = Matcher.evaluate(
            setOf(office, office2),
            null,
            null,
            listOf(net(office, -75), net(office2, -40, ageMs = 10 * 60_000L)),
        )
        assertEquals(-75, r.rssi)
    }

    @Test fun emptyTargets() {
        val r = Matcher.evaluate(emptySet(), null, office to -40, listOf(net(office, -40)))
        assertFalse(r.matched)
        assertEquals("none", r.via)
    }
}
