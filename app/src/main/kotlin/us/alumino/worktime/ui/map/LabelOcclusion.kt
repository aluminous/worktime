package us.alumino.worktime.ui.map

import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * What labels drawn so far this frame cover: placed label boxes and node or bubble circles,
 * bucketed in a uniform grid of [cell] px so each test only looks nearby. Callers add obstacles
 * in priority order and draw a label only if [hits] is false.
 *
 * Reused across frames: [reset] empties it for a canvas of the given size. Shapes beyond the canvas
 * go to its border cells (inserts and queries clamp alike, so results stay exact). Backed by
 * primitive arrays (per-cell linked lists), which only grow: no allocation per frame.
 */
internal class LabelOcclusion(private val cell: Float) {
    private var cols = 0
    private var rows = 0
    /** First entry of each cell, or -1. */
    private var head = IntArray(0)
    /** Per entry: the next entry in its cell, and the shape it refers to. */
    private var next = IntArray(256)
    private var shapeOf = IntArray(256)
    private var entries = 0
    /** Per shape: l, t, r, b for a box; x, y, radius, unused for a circle. */
    private var coords = FloatArray(4 * 128)
    /** Per shape: [BOX], or the circle's owner (≥ −1). */
    private var owners = IntArray(128)
    private var shapes = 0

    fun reset(width: Float, height: Float) {
        cols = max(1, floor(width / cell).toInt() + 1)
        rows = max(1, floor(height / cell).toInt() + 1)
        if (head.size < cols * rows) head = IntArray(cols * rows)
        head.fill(-1, 0, cols * rows)
        entries = 0
        shapes = 0
    }

    private fun col(x: Float) = floor(x / cell).toInt().coerceIn(0, cols - 1)
    private fun row(y: Float) = floor(y / cell).toInt().coerceIn(0, rows - 1)

    private fun add(l: Float, t: Float, r: Float, b: Float, owner: Int, bl: Float, bt: Float, br: Float, bb: Float) {
        if (shapes == owners.size) {
            owners = owners.copyOf(2 * shapes)
            coords = coords.copyOf(8 * shapes)
        }
        val s = shapes++
        coords[4 * s] = l
        coords[4 * s + 1] = t
        coords[4 * s + 2] = r
        coords[4 * s + 3] = b
        owners[s] = owner
        for (cx in col(bl)..col(br)) for (cy in row(bt)..row(bb)) {
            if (entries == next.size) {
                next = next.copyOf(2 * entries)
                shapeOf = shapeOf.copyOf(2 * entries)
            }
            val k = cy * cols + cx
            next[entries] = head[k]
            shapeOf[entries] = s
            head[k] = entries++
        }
    }

    fun addRect(l: Float, t: Float, r: Float, b: Float) = add(l, t, r, b, BOX, l, t, r, b)

    /** A circle belonging to node [owner] (its own label may overlap it); -1 for none. */
    fun addCircle(x: Float, y: Float, radius: Float, owner: Int = -1) =
        add(x, y, radius, 0f, owner, x - radius, y - radius, x + radius, y + radius)

    /** True if the box intersects a placed box or a circle not owned by [owner]. */
    fun hits(l: Float, t: Float, r: Float, b: Float, owner: Int = -1): Boolean {
        for (cx in col(l)..col(r)) for (cy in row(t)..row(b)) {
            var e = head[cy * cols + cx]
            while (e >= 0) {
                val s = shapeOf[e]
                e = next[e]
                val o = owners[s]
                val c0 = coords[4 * s]
                val c1 = coords[4 * s + 1]
                val c2 = coords[4 * s + 2]
                if (o == BOX) {
                    if (l < c2 && c0 < r && t < coords[4 * s + 3] && c1 < b) return true
                } else {
                    if (o == owner && owner >= 0) continue
                    // Distance from the centre to the nearest point of the box.
                    val dx = c0 - max(l, min(c0, r))
                    val dy = c1 - max(t, min(c1, b))
                    if (dx * dx + dy * dy < c2 * c2) return true
                }
            }
        }
        return false
    }

    private companion object {
        const val BOX = -2
    }
}
