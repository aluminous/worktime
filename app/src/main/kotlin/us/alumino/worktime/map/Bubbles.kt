package us.alumino.worktime.map

import kotlin.math.sqrt

/**
 * Which communities are drawn as bubbles, and the animation between bubble and nodes: a
 * community narrower on screen than the collapse width becomes a bubble (its labels would be an
 * unreadable pile), and expands again only once wider than the larger expand width, so zooming
 * near the threshold does not flicker. The selected node's community never collapses.
 *
 * [expansion] c is what the renderer reads: 0 = drawn as a bubble, 1 = drawn as its nodes; in
 * between, members move out of (or into) the bubble's centre and its internal edges fade. A
 * change of target eases from the current value over [EXPAND_MS] (restarting if it flips back);
 * a community's first decision snaps. Advanced by [update] from the canvas' frame loop, which
 * runs while [animating]; pure, so it runs on the JVM in tests and MapBenchmark.
 */
class Bubbles(private val scene: MapScene) {
    val expansion = FloatArray(scene.communityCount) { 1f }
    private val collapsed = BooleanArray(scene.communityCount)
    private val decided = BooleanArray(scene.communityCount)
    private val from = FloatArray(scene.communityCount)
    private val startNanos = LongArray(scene.communityCount)
    private val moving = BooleanArray(scene.communityCount)

    /** Some community is mid-transition: keep calling [update] every frame. */
    var animating = false
        private set

    /** Whether every collapsible community has been decided once. */
    var ready = false
        private set

    /** A community is a bubble for taps until it is half-way expanded. */
    fun isBubble(c: Int): Boolean = scene.communitySize(c) > 1 && expansion[c] < 0.5f

    /**
     * Takes over the state of the previous snapshot's communities, so a refresh does not snap
     * bubbles open or shut: [previousOf] c is the community of [previous] that community c
     * descends from (that of its first member, by BSSID), or -1 for a new one (decided afresh).
     */
    fun inherit(previous: Bubbles, previousOf: IntArray) {
        for (c in expansion.indices) {
            val o = previousOf[c]
            if (o < 0 || !previous.decided[o]) continue
            decided[c] = true
            collapsed[c] = previous.collapsed[o]
            expansion[c] = previous.expansion[o]
            from[c] = previous.from[o]
            startNanos[c] = previous.startNanos[o]
            moving[c] = previous.moving[o]
        }
        animating = moving.any { it }
    }

    /**
     * Decides each community's target for camera [scale] (px per metre) with its circle from
     * [geometry], [collapsePx] / [expandPx] the thresholds on its diameter, and advances the
     * transitions to [nowNanos]. [animate] false (reduced motion) snaps. [ease] maps linear time
     * to progress (the canvas passes Compose's FastOutSlowIn). Returns whether anything changed.
     */
    fun update(
        nowNanos: Long,
        scale: Float,
        geometry: FrameGeometry,
        collapsePx: Float,
        expandPx: Float,
        selectedCommunity: Int,
        animate: Boolean,
        ease: Ease,
    ): Boolean {
        var changed = false
        var any = false
        for (c in expansion.indices) {
            if (scene.communitySize(c) < 2) continue
            val diameter = 2 * geometry.circleR[c] * scale
            val was = collapsed[c]
            val now = c != selectedCommunity && if (was) diameter < expandPx else diameter < collapsePx
            collapsed[c] = now
            val target = if (now) 0f else 1f
            if (!decided[c]) {
                decided[c] = true
                if (expansion[c] != target) changed = true
                expansion[c] = target
                continue
            }
            if (now != was) {
                if (animate) {
                    from[c] = expansion[c]
                    startNanos[c] = nowNanos
                    moving[c] = true
                } else {
                    moving[c] = false
                    if (expansion[c] != target) changed = true
                    expansion[c] = target
                }
            }
            if (moving[c]) {
                val f = ((nowNanos - startNanos[c]) / (EXPAND_MS * 1e6f)).coerceIn(0f, 1f)
                val value = if (f >= 1f) target else from[c] + (target - from[c]) * ease.at(f)
                if (value != expansion[c]) changed = true
                expansion[c] = value
                if (f >= 1f) moving[c] = false else any = true
            }
        }
        animating = any
        ready = true
        return changed
    }

    /** An easing curve: linear time fraction → progress (a primitive interface, so calls do not box). */
    fun interface Ease {
        fun at(fraction: Float): Float
    }

    companion object {
        /** A community narrower than this on screen collapses into a bubble. */
        const val COLLAPSE_DP = 96
        /** A bubble expands only once its community is this wide. */
        const val EXPAND_DP = 120
        /** Duration of a community's bubble ↔ nodes transition. */
        const val EXPAND_MS = 350
        /** Share of the canvas width a tapped bubble's community is zoomed to fill (well past [EXPAND_DP]). */
        const val BUBBLE_FILL = 0.6f

        /*
         * Bubble size. Small enough that neighbouring bubbles rarely overlap and the lines between
         * them stay visible; the area still grows with the member count (radius ~ sqrt), compressed
         * into MIN_RADIUS_DP … MAX_RADIUS_DP so a 2-member community stays visible and a 100-member
         * one does not cover its neighbours. The edge planner trims lines to these rims and the
         * renderer draws them, so both read this one definition.
         */
        const val MIN_RADIUS_DP = 6f
        const val MAX_RADIUS_DP = 18f
        /** Space left between a bundled line's end and the rim it points at, so the rim stays a clean circle. */
        const val RIM_GAP_DP = 2f
        /** A bubble's tap target reaches this far past its rim, and is at least [MIN_HIT_DP] in radius (a 6 dp disc is too small to hit). */
        const val HIT_PAD_DP = 4f
        const val MIN_HIT_DP = 20f

        /** Radius in dp of the bubble of a community with [members] members. */
        fun radiusDp(members: Int): Float = (3f + 1.6f * sqrt(members.toFloat())).coerceIn(MIN_RADIUS_DP, MAX_RADIUS_DP)

        /** Tap radius in dp of that bubble, measured from its centre. */
        fun hitRadiusDp(members: Int): Float = maxOf(radiusDp(members) + HIT_PAD_DP, MIN_HIT_DP)

        /** Camera scale at which a community of world radius [radius] fills [BUBBLE_FILL] of [width] px. */
        fun zoomScale(radius: Float, width: Float, minScale: Float, maxScale: Float): Float =
            (BUBBLE_FILL * width / maxOf(2 * radius, 0.01f)).coerceIn(minScale, maxScale)

        /**
         * For each community of [next]: the community of [previous] it descends from (that of its
         * first member's BSSID), or -1. For [Bubbles.inherit].
         */
        fun ancestry(previous: MapSnapshot, next: MapSnapshot): IntArray {
            val prevScene = previous.scene
            return IntArray(next.communities.size) { c ->
                val first = next.communities[c].first()
                val old = previous.indexOf(next.graph.nodes[first].bssid) ?: return@IntArray -1
                prevScene.communityOf[old]
            }
        }
    }
}
