package us.alumino.worktime.ui.map

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LabelOcclusionTest {

    private fun occlusion() = LabelOcclusion(cell = 10f).apply { reset(60f, 60f) }

    @Test
    fun boxesAcrossCells() {
        val o = occlusion()
        o.addRect(5f, 5f, 35f, 12f)
        assertTrue(o.hits(30f, 0f, 50f, 6f))
        assertTrue(o.hits(-20f, 8f, 6f, 9f))
        assertFalse(o.hits(36f, 5f, 60f, 12f))
        assertFalse(o.hits(5f, 13f, 35f, 20f))
    }

    @Test
    fun circlesExceptOwn() {
        val o = occlusion()
        o.addCircle(0f, 0f, 5f, owner = 3)
        assertTrue(o.hits(4f, -1f, 20f, 1f))
        assertFalse(o.hits(4f, -1f, 20f, 1f, owner = 3))
        // Inside the bounding square but outside the circle.
        assertFalse(o.hits(4f, 4f, 10f, 10f))
        // Beyond the canvas (clamped to the border cells): still exact.
        o.addCircle(100f, 100f, 20f)
        assertTrue(o.hits(85f, 85f, 90f, 90f, owner = 3))
        assertFalse(o.hits(65f, 65f, 70f, 70f))
    }

    @Test
    fun resetForgetsEverythingAndGrows() {
        val o = occlusion()
        // More shapes and entries than the initial buffers hold.
        for (k in 0 until 1000) o.addRect(0f, 0f, 59f, 59f)
        assertTrue(o.hits(30f, 30f, 31f, 31f))
        o.reset(60f, 60f)
        assertFalse(o.hits(30f, 30f, 31f, 31f))
        o.addCircle(30f, 30f, 2f)
        assertTrue(o.hits(29f, 29f, 31f, 31f))
    }
}
