package us.alumino.worktime.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BubblesTest {

    /** Community 0: nodes 0..3 on a 10 m wide square; community 1: node 4 alone. */
    private val graph = CoGraph(
        nodes = (0..4).map { Node("00:00:00:00:00:0$it", "", 5, -50) },
        edges = listOf(Edge(0, 1, 5, 1.0, 1.0, 1.0), Edge(2, 3, 5, 1.0, 1.0, 1.0), Edge(0, 2, 5, 1.0, 1.0, 1.0)),
        components = listOf(listOf(0, 1, 2, 3), listOf(4)),
        scanCount = 10,
    )
    private val scene = MapScene.build(graph, listOf(listOf(0, 1, 2, 3), listOf(4)), nowMs = 0)
    private val geometry = FrameGeometry(scene).apply { setLayout(floatArrayOf(0f, 0f, 10f, 0f, 0f, 10f, 10f, 10f, 50f, 50f), null) }
    // Diameter of community 0: 2 × √50 ≈ 14.14 m.
    private val diameter = 2 * geometry.circleR[0]
    private val linear = Bubbles.Ease { it }
    private val ms = 1_000_000L

    private fun Bubbles.at(nanos: Long, px: Float, selected: Int = -1, animate: Boolean = true) =
        update(nanos, px / diameter, geometry, collapsePx = 96f, expandPx = 120f, selectedCommunity = selected, animate = animate, ease = linear)

    @Test
    fun firstDecisionSnapsThenHysteresisAndEasing() {
        val b = Bubbles(scene)
        assertFalse(b.ready)
        b.at(0, px = 50f)
        assertTrue(b.ready)
        assertEquals(0f, b.expansion[0])
        assertEquals(1f, b.expansion[1]) // a single node never collapses
        assertFalse(b.animating)
        // Between the thresholds: stays a bubble.
        b.at(1 * ms, px = 110f)
        assertEquals(0f, b.expansion[0])
        // Past the expand width: eases open over EXPAND_MS.
        b.at(10 * ms, px = 130f)
        assertTrue(b.animating)
        assertEquals(0f, b.expansion[0])
        b.at(10 * ms + Bubbles.EXPAND_MS * ms / 2, px = 130f)
        assertEquals(0.5f, b.expansion[0], 1e-4f)
        // Between the thresholds again: keeps expanding.
        b.at(10 * ms + Bubbles.EXPAND_MS * ms, px = 100f)
        assertEquals(1f, b.expansion[0])
        assertFalse(b.animating)
        assertFalse(b.isBubble(0))
    }

    @Test
    fun flippingMidwayEasesBackFromWhereItIs() {
        val b = Bubbles(scene)
        b.at(0, px = 50f)
        b.at(0, px = 130f)
        b.at(Bubbles.EXPAND_MS * ms / 4, px = 130f)
        assertEquals(0.25f, b.expansion[0], 1e-4f)
        b.at(Bubbles.EXPAND_MS * ms / 4, px = 50f) // collapses again from 0.25
        b.at(Bubbles.EXPAND_MS * ms / 4 + Bubbles.EXPAND_MS * ms / 2, px = 50f)
        assertEquals(0.125f, b.expansion[0], 1e-4f)
        assertTrue(b.isBubble(0))
    }

    @Test
    fun selectedNeverCollapsesAndReducedMotionSnaps() {
        val b = Bubbles(scene)
        b.at(0, px = 50f, selected = 0)
        assertEquals(1f, b.expansion[0])
        b.at(1 * ms, px = 50f, selected = -1, animate = false)
        assertEquals(0f, b.expansion[0])
        assertFalse(b.animating)
    }

    @Test
    fun inheritsStateAcrossSnapshots() {
        val old = Bubbles(scene)
        old.at(0, px = 50f)
        old.at(0, px = 130f)
        old.at(Bubbles.EXPAND_MS * ms / 2, px = 130f)
        val next = Bubbles(scene)
        next.inherit(old, intArrayOf(0, -1))
        assertEquals(0.5f, next.expansion[0], 1e-4f)
        assertTrue(next.animating)
        // The transition carries on where it was; nothing snaps.
        next.at(Bubbles.EXPAND_MS * ms, px = 130f)
        assertEquals(1f, next.expansion[0])
    }

    @Test
    fun radiusGrowsWithTheSquareRootOfTheMembersWithinClamps() {
        // (3 + 1.6 · √members) dp, clamped to 6 … 18 dp.
        assertEquals(6f, Bubbles.radiusDp(2), 1e-6f) // 5.26 → 6
        assertEquals(6.2f, Bubbles.radiusDp(4), 1e-5f)
        assertEquals(11f, Bubbles.radiusDp(25), 1e-5f)
        assertEquals(17.4f, Bubbles.radiusDp(81), 1e-5f)
        assertEquals(18f, Bubbles.radiusDp(100), 1e-6f) // 19 → 18
        assertEquals(18f, Bubbles.radiusDp(5_000), 1e-6f)
        val radii = (2..200).map { Bubbles.radiusDp(it) }
        assertEquals(radii.sorted(), radii)
    }

    @Test
    fun tapTargetIsAtLeastTwentyDp() {
        assertEquals(20f, Bubbles.hitRadiusDp(2), 1e-6f) // 6 + 4 < 20
        assertEquals(20f, Bubbles.hitRadiusDp(36), 1e-5f) // 12.6 + 4 < 20
        assertEquals(21.4f, Bubbles.hitRadiusDp(81), 1e-5f) // past 16 dp: radius + 4
        assertEquals(22f, Bubbles.hitRadiusDp(1_000), 1e-6f)
    }
}
