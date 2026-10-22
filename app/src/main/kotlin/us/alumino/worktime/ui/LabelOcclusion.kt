package us.alumino.worktime.ui

import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * What labels drawn so far this frame cover: placed label boxes and node or bubble
 * circles, bucketed in a uniform grid of [cell] px so each test only looks nearby.
 * Callers add obstacles in priority order and draw a label only if [hits] is false.
 */
internal class LabelOcclusion(private val cell: Float) {
    private class Rect(val l: Float, val t: Float, val r: Float, val b: Float)
    private class Circle(val x: Float, val y: Float, val radius: Float, val owner: Int)

    private val rects = HashMap<Long, MutableList<Rect>>()
    private val circles = HashMap<Long, MutableList<Circle>>()

    private fun key(ix: Int, iy: Int) = (ix.toLong() shl 32) or (iy.toLong() and 0xffffffffL)

    private inline fun forCells(l: Float, t: Float, r: Float, b: Float, action: (Long) -> Unit) {
        val x0 = floor(l / cell).toInt()
        val x1 = floor(r / cell).toInt()
        val y0 = floor(t / cell).toInt()
        val y1 = floor(b / cell).toInt()
        for (ix in x0..x1) for (iy in y0..y1) action(key(ix, iy))
    }

    fun addRect(l: Float, t: Float, r: Float, b: Float) {
        val rect = Rect(l, t, r, b)
        forCells(l, t, r, b) { rects.getOrPut(it) { ArrayList() }.add(rect) }
    }

    /** A circle belonging to node [owner] (its own label may overlap it); -1 for none. */
    fun addCircle(x: Float, y: Float, radius: Float, owner: Int = -1) {
        val c = Circle(x, y, radius, owner)
        forCells(x - radius, y - radius, x + radius, y + radius) { circles.getOrPut(it) { ArrayList() }.add(c) }
    }

    /** True if the box intersects a placed box or a circle not owned by [owner]. */
    fun hits(l: Float, t: Float, r: Float, b: Float, owner: Int = -1): Boolean {
        forCells(l, t, r, b) { k ->
            rects[k]?.forEach { o -> if (l < o.r && o.l < r && t < o.b && o.t < b) return true }
            circles[k]?.forEach { c ->
                if (c.owner == owner && owner >= 0) return@forEach
                // Distance from the centre to the nearest point of the box.
                val dx = c.x - max(l, min(c.x, r))
                val dy = c.y - max(t, min(c.y, b))
                if (dx * dx + dy * dy < c.radius * c.radius) return true
            }
        }
        return false
    }
}
