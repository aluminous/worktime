package us.alumino.worktime.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LabelOcclusionTest {

    @Test
    fun boxesAcrossCells() {
        val o = LabelOcclusion(cell = 10f)
        o.addRect(5f, 5f, 35f, 12f)
        assertTrue(o.hits(30f, 0f, 50f, 6f))
        assertTrue(o.hits(-20f, 8f, 6f, 9f))
        assertFalse(o.hits(36f, 5f, 60f, 12f))
        assertFalse(o.hits(5f, 13f, 35f, 20f))
    }

    @Test
    fun circlesExceptOwn() {
        val o = LabelOcclusion(cell = 10f)
        o.addCircle(0f, 0f, 5f, owner = 3)
        assertTrue(o.hits(4f, -1f, 20f, 1f))
        assertFalse(o.hits(4f, -1f, 20f, 1f, owner = 3))
        // Inside the bounding square but outside the circle.
        assertFalse(o.hits(4f, 4f, 10f, 10f))
        o.addCircle(100f, 100f, 20f)
        assertTrue(o.hits(85f, 85f, 90f, 90f, owner = 3))
    }
}
