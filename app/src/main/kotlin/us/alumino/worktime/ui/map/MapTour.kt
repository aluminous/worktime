package us.alumino.worktime.ui.map

import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import us.alumino.worktime.TAG
import us.alumino.worktime.map.TourPath
import java.util.Locale
import kotlin.math.ceil

/**
 * Benchmark hook: a scripted camera tour of the open map ([TourPath]), requested by the debug
 * build's `DebugTriggerReceiver --ez tour true` (see scripts/map-bench.sh). The map canvas collects
 * [requested], moves its own scale and offset (the state gestures move) along the path one frame
 * at a time and times its draw lambda with a [Recorder], which logs
 * `map: tour frames=…, draw ms p50 … / p90 … / p99 … / max … · lines p50 … / max …` and one line
 * per phase (lines: edge lines drawn). Nothing changes on screen unless a tour is requested.
 */
object MapTour {
    private val requests = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val requested: SharedFlow<Unit> = requests

    /** Starts a tour on the open map; false if no map is open. */
    fun request(): Boolean = requests.subscriptionCount.value > 0 && requests.tryEmit(Unit)

    /** Draw-lambda durations and lines drawn during a tour, by phase. */
    class Recorder {
        /**
         * The tour frame on screen, or -1 outside a tour. A state the draw lambda reads, so
         * that a still view (the "fit" phase) is redrawn, and timed, every frame too.
         */
        var frame by mutableIntStateOf(-1)
        private val nanos = LongArray(TourPath.FRAMES * 4)
        private val lines = IntArray(TourPath.FRAMES * 4)
        private val phases = IntArray(TourPath.FRAMES * 4)
        private var count = 0

        fun start() {
            count = 0
            frame = 0
        }

        fun record(drawNanos: Long, lineCount: Int) {
            if (count == nanos.size) return
            nanos[count] = drawNanos
            lines[count] = lineCount
            phases[count++] = TourPath.phaseOf(frame).first
        }

        private fun summary(frames: List<Int>): String {
            val ms = frames.map { nanos[it] / 1e6 }.sorted()
            val ls = frames.map { lines[it] }.sorted()
            fun <T> List<T>.p(q: Double) = this[(ceil(q * size).toInt() - 1).coerceIn(0, size - 1)]
            return "frames=${ms.size}, draw ms p50 %.1f / p90 %.1f / p99 %.1f / max %.1f · lines p50 %d / max %d"
                .format(Locale.ROOT, ms.p(0.5), ms.p(0.9), ms.p(0.99), ms.last(), ls.p(0.5), ls.last())
        }

        /** Ends the tour and logs it; [elapsedMs] is its wall time. */
        fun finish(elapsedMs: Long) {
            frame = -1
            if (count == 0) return
            Log.i(TAG, "map: tour ${summary((0 until count).toList())} in $elapsedMs ms")
            for ((k, p) in TourPath.PHASES.withIndex()) {
                val frames = (0 until count).filter { phases[it] == k }
                if (frames.isNotEmpty()) Log.i(TAG, "map: tour phase ${p.first} ${summary(frames)}")
            }
        }
    }
}
