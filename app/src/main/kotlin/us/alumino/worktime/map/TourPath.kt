package us.alumino.worktime.map

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * The benchmark camera tour's path (ui.map.MapTour drives the canvas along it; MapBenchmark replays
 * it on the JVM): fit → zoom to [focus] (the community with the most internal edges, framed as a
 * bubble tap frames it) → orbit → 3× deeper → orbit → back to fit → sweep across at 2× fit.
 * Indexed by frame, not time, so every run draws the same views for a layout and canvas size.
 */
object TourPath {
    /** Phases and their length in frames: about 10.5 s at 60 Hz. */
    val PHASES = listOf(
        "fit" to 60,
        "zoom" to 90,
        "orbit" to 120,
        "deeper" to 60,
        "orbit-deep" to 120,
        "back" to 60,
        "sweep" to 120,
    )
    val FRAMES = PHASES.sumOf { it.second }

    /** A camera: world point ([x], [y], metres) at the canvas centre, [scale] px per metre. */
    class View(val x: Float, val y: Float, val scale: Float)

    private fun ease(t: Float) = t * t * (3 - 2 * t)

    private fun lerp(a: View, b: View, t: Float) =
        View(a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t, a.scale + (b.scale - a.scale) * t)

    /** A circle through [focus]'s centre, a quarter canvas width across, once round over [t]. */
    private fun orbit(focus: View, t: Float, width: Float): View {
        val r = 0.25f * width / focus.scale
        val a = 2 * PI.toFloat() * t
        return View(focus.x + (cos(a) - 1) * r, focus.y + sin(a) * r, focus.scale)
    }

    /** Index into [PHASES] of [frame], and the frame's position within that phase. */
    fun phaseOf(frame: Int): Pair<Int, Int> {
        var f = frame
        var phase = 0
        while (phase < PHASES.size - 1 && f >= PHASES[phase].second) f -= PHASES[phase++].second
        return phase to f
    }

    /**
     * The view a bubble tap gives of the community with the most internal edges in [scene] (circles
     * from [geometry]) on a [width] px canvas, within the gesture limits [minScale] … [maxScale].
     */
    fun focus(scene: MapScene, geometry: FrameGeometry, width: Float, minScale: Float, maxScale: Float): View {
        val c = (0 until scene.communityCount).maxBy { scene.internalEdges(it) }
        return View(geometry.circleX[c], geometry.circleY[c], Bubbles.zoomScale(geometry.circleR[c], width, minScale, maxScale))
    }

    /**
     * Camera at [frame]: [fit] is the fit-to-screen view, [focus] see [TourPath.focus], [maxScale]
     * the gesture limit, [minX] / [maxX] the layout's world extent and [width] the canvas width (px).
     */
    fun view(frame: Int, fit: View, focus: View, maxScale: Float, minX: Float, maxX: Float, width: Float): View {
        val (phase, f) = phaseOf(frame)
        val t = f.toFloat() / PHASES[phase].second
        val deep = View(focus.x, focus.y, min(3 * focus.scale, maxScale))
        return when (PHASES[phase].first) {
            "fit" -> fit
            "zoom" -> lerp(fit, focus, ease(t))
            "orbit" -> orbit(focus, t, width)
            "deeper" -> lerp(focus, deep, ease(t))
            "orbit-deep" -> orbit(deep, t, width)
            "back" -> lerp(deep, fit, ease(t))
            else -> View(minX + (maxX - minX) * t, fit.y, 2 * fit.scale)
        }
    }
}
