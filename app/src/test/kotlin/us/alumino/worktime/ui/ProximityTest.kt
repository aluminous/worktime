package us.alumino.worktime.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class ProximityTest {

    @Test
    fun sameRoomAtAndAboveMinus55() {
        assertEquals(Proximity.SAME_ROOM, Proximity.of(-55))
        assertEquals(Proximity.SAME_ROOM, Proximity.of(-30))
    }

    @Test
    fun nearbyFromMinus56ToMinus70() {
        assertEquals(Proximity.NEARBY, Proximity.of(-56))
        assertEquals(Proximity.NEARBY, Proximity.of(-70))
    }

    @Test
    fun weakBelowMinus70() {
        assertEquals(Proximity.WEAK, Proximity.of(-71))
        assertEquals(Proximity.WEAK, Proximity.of(-95))
    }

    @Test
    fun barsAndLabels() {
        assertEquals(listOf(3, 2, 1), Proximity.entries.map { it.bars })
        assertEquals("−50 dBm · same room", Format.dbmProximity(-50))
        assertEquals("Work −71 dBm (weak)", Format.matchProximity("Work", -71))
    }
}
