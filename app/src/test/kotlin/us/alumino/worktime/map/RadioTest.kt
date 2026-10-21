package us.alumino.worktime.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RadioTest {

    @Test
    fun oneMetreAtReferencePower() {
        assertEquals(1.0, Radio.distanceM(-40), 1e-9)
    }

    @Test
    fun logDistanceModel() {
        // 27 dB more loss with n = 2.7 is one decade.
        assertEquals(10.0, Radio.distanceM(-67), 1e-9)
        assertTrue(Radio.distanceM(-70) > Radio.distanceM(-60))
    }

    @Test
    fun clamped() {
        assertEquals(Radio.MIN_DISTANCE_M, Radio.distanceM(-20), 0.0)
        assertEquals(Radio.MAX_DISTANCE_M, Radio.distanceM(-100), 0.0)
    }
}
