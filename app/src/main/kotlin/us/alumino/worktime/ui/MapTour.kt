package us.alumino.worktime.ui

import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import us.alumino.worktime.TAG
import java.util.Locale
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Benchmark hook: a scripted camera tour of the open map, requested by the debug build's
 * `DebugTriggerReceiver --ez tour true` (see scripts/map-bench.sh). The map canvas collects
 * [requested], moves its own scale and offset (the state gestures move) along [view] one
 * frame at a time and times its draw lambda with a [Recorder], which logs
 * `map: tour frames=…, draw ms p50 … / p90 … / p99 … / max …` and one line per phase.
 * Nothing changes on screen unless a tour is requested.
 *
 * The path is indexed by frame rather than time, so every run draws the same views for a
 * given layout and canvas size, however slow the frames are.
 */
object MapTour {
    private val requests = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val requested: SharedFlow<Unit> = requests

    /** Starts a tour on the open map; false if no map is open. */
    fun request(): Boolean = requests.subscriptionCount.value > 0 && requests.tryEmit(Unit)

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

    /** A camera: world point [centre] (metres) at the canvas centre, [scale] px per metre. */
    class View(val centre: Offset, val scale: Float)

    private fun ease(t: Float) = t * t * (3 - 2 * t)

    private fun lerp(a: View, b: View, t: Float) =
        View(a.centre + (b.centre - a.centre) * t, a.scale + (b.scale - a.scale) * t)

    /** A circle through [focus]'s centre, a quarter canvas width across, once round over [t]. */
    private fun orbit(focus: View, t: Float, width: Float): View {
        val r = 0.25f * width / focus.scale
        val a = 2 * PI.toFloat() * t
        return View(focus.centre + Offset(cos(a) - 1, sin(a)) * r, focus.scale)
    }

    /** Index into [PHASES] of [frame], and the frame's position within that phase. */
    fun phaseOf(frame: Int): Pair<Int, Int> {
        var f = frame
        var phase = 0
        while (phase < PHASES.size - 1 && f >= PHASES[phase].second) f -= PHASES[phase++].second
        return phase to f
    }

    /**
     * Camera at [frame]: [fit] is the fit-to-screen view, [focus] the view
     * a bubble tap gives of the community with the most internal edges, [maxScale] the
     * gesture limit, [minX] / [maxX] the layout's world extent and [width] the canvas width (px).
     * Fit → zoom to [focus] → orbit → zoom 3× further → orbit → back to fit → sweep across at 2× fit.
     */
    fun view(frame: Int, fit: View, focus: View, maxScale: Float, minX: Float, maxX: Float, width: Float): View {
        val (phase, f) = phaseOf(frame)
        val t = f.toFloat() / PHASES[phase].second
        val deep = View(focus.centre, min(3 * focus.scale, maxScale))
        return when (PHASES[phase].first) {
            "fit" -> fit
            "zoom" -> lerp(fit, focus, ease(t))
            "orbit" -> orbit(focus, t, width)
            "deeper" -> lerp(focus, deep, ease(t))
            "orbit-deep" -> orbit(deep, t, width)
            "back" -> lerp(deep, fit, ease(t))
            else -> View(Offset(minX + (maxX - minX) * t, fit.centre.y), 2 * fit.scale)
        }
    }

    /** Draw-lambda durations during a tour, by phase. */
    class Recorder {
        /**
         * The tour frame on screen, or -1 outside a tour. A state the draw lambda reads, so
         * that a still view (the "fit" phase) is redrawn, and timed, every frame too.
         */
        var frame by mutableIntStateOf(-1)
        private val nanos = LongArray(FRAMES * 4)
        private val phases = IntArray(FRAMES * 4)
        private var count = 0

        fun start() {
            count = 0
            frame = 0
        }

        fun record(drawNanos: Long) {
            if (count == nanos.size) return
            nanos[count] = drawNanos
            phases[count++] = phaseOf(frame).first
        }

        private fun summary(ns: List<Long>): String {
            val ms = ns.map { it / 1e6 }.sorted()
            fun p(q: Double) = ms[(ceil(q * ms.size).toInt() - 1).coerceIn(0, ms.size - 1)]
            return "frames=${ms.size}, draw ms p50 %.1f / p90 %.1f / p99 %.1f / max %.1f"
                .format(Locale.ROOT, p(0.5), p(0.9), p(0.99), ms.last())
        }

        /** Ends the tour and logs it; [elapsedMs] is its wall time. */
        fun finish(elapsedMs: Long) {
            frame = -1
            if (count == 0) return
            Log.i(TAG, "map: tour ${summary(nanos.take(count))} in $elapsedMs ms")
            for ((k, p) in PHASES.withIndex()) {
                val ns = (0 until count).filter { phases[it] == k }.map { nanos[it] }
                if (ns.isNotEmpty()) Log.i(TAG, "map: tour phase ${p.first} ${summary(ns)}")
            }
        }
    }
}
