package us.alumino.worktime.map

import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Where a [MapScene]'s nodes and communities are in a frame, in world metres: node positions,
 * and per community the bounding circle (what bubble decisions, culling and taps use) and the
 * centroid (where its bubble sits).
 *
 * A new layout moves the nodes from where they were drawn to their new places over a progress
 * t (0 → 1, [update]); nodes that were not on the map before ([isNew]) stay at their new place
 * and grow and fade in instead ([appear]). Outside a move everything is computed once per layout;
 * during one, once per distinct t. No allocation after construction.
 */
class FrameGeometry(private val scene: MapScene) {
    private val n = scene.nodeCount
    private val end = FloatArray(2 * n)
    private val from = FloatArray(2 * n)
    private val xy = FloatArray(2 * n)
    private val isNew = BooleanArray(n)
    /** Per community: has a member that was on the map before the move (its bubble needs no fade-in). */
    private val hasOld = BooleanArray(scene.communityCount)

    val centroidX = FloatArray(scene.communityCount)
    val centroidY = FloatArray(scene.communityCount)
    val circleX = FloatArray(scene.communityCount)
    val circleY = FloatArray(scene.communityCount)
    val circleR = FloatArray(scene.communityCount)

    /** Move progress of the positions computed last; 1 = at rest. */
    var t = 1f
        private set
    private var valid = false

    fun x(i: Int): Float = xy[2 * i]
    fun y(i: Int): Float = xy[2 * i + 1]

    /** Growth / fade-in factor of node [i] this frame: t for a node new in this layout, else 1. */
    fun appear(i: Int): Float = if (t < 1f && isNew[i]) t else 1f

    /** The same for community [c]'s bubble: 1 if any member is not new. */
    fun communityAppear(c: Int): Float = if (t < 1f && !hasOld[c]) t else 1f

    /**
     * A new layout: [points] the final positions (x, y of node i at 2i, 2i + 1); [start] where each
     * node starts the move (same layout; NaN for a node new to the map), or null for no move.
     */
    fun setLayout(points: FloatArray, start: FloatArray?) {
        points.copyInto(end, 0, 0, 2 * n)
        hasOld.fill(start == null)
        for (i in 0 until n) {
            isNew[i] = start != null && start[2 * i].isNaN()
            if (start == null || isNew[i]) {
                from[2 * i] = end[2 * i]
                from[2 * i + 1] = end[2 * i + 1]
            } else {
                from[2 * i] = start[2 * i]
                from[2 * i + 1] = start[2 * i + 1]
                hasOld[scene.communityOf[i]] = true
            }
        }
        valid = false
        update(if (start == null) 1f else 0f)
    }

    /** Positions and circles at move progress [progress] (recomputed only if it changed). */
    fun update(progress: Float) {
        if (valid && progress == t) return
        t = progress
        valid = true
        for (k in 0 until 2 * n) xy[k] = from[k] + (end[k] - from[k]) * progress
        val s = scene
        for (c in 0 until s.communityCount) {
            var minX = Float.MAX_VALUE
            var minY = Float.MAX_VALUE
            var maxX = -Float.MAX_VALUE
            var maxY = -Float.MAX_VALUE
            var sx = 0f
            var sy = 0f
            for (k in s.communityStart[c] until s.communityStart[c + 1]) {
                val i = s.communityNodes[k]
                val x = xy[2 * i]
                val y = xy[2 * i + 1]
                minX = min(minX, x); maxX = max(maxX, x)
                minY = min(minY, y); maxY = max(maxY, y)
                sx += x
                sy += y
            }
            val size = s.communitySize(c)
            centroidX[c] = sx / size
            centroidY[c] = sy / size
            val cx = (minX + maxX) / 2f
            val cy = (minY + maxY) / 2f
            var r2 = 0f
            for (k in s.communityStart[c] until s.communityStart[c + 1]) {
                val i = s.communityNodes[k]
                val dx = xy[2 * i] - cx
                val dy = xy[2 * i + 1] - cy
                r2 = max(r2, dx * dx + dy * dy)
            }
            circleX[c] = cx
            circleY[c] = cy
            circleR[c] = sqrt(r2)
        }
    }

    /** Bounding box of all final positions (minX, minY, maxX, maxY) into [out]. */
    fun bounds(out: FloatArray) {
        var minX = Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        for (i in 0 until n) {
            minX = min(minX, end[2 * i]); maxX = max(maxX, end[2 * i])
            minY = min(minY, end[2 * i + 1]); maxY = max(maxY, end[2 * i + 1])
        }
        out[0] = minX; out[1] = minY; out[2] = maxX; out[3] = maxY
    }
}
