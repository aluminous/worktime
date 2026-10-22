package us.alumino.worktime.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.util.Log
import androidx.room.withTransaction
import kotlinx.coroutines.launch
import us.alumino.worktime.App
import us.alumino.worktime.TAG
import us.alumino.worktime.data.Sighting
import us.alumino.worktime.map.Aggregates
import us.alumino.worktime.scan.SlotScanService

/**
 * Debug-only, exported. Compressed slot run:
 *   adb shell am broadcast -n us.alumino.worktime.debug/us.alumino.worktime.debug.DebugTriggerReceiver
 * Single test scan:
 *   adb shell am broadcast -n us.alumino.worktime.debug/us.alumino.worktime.debug.DebugTriggerReceiver --ez test true
 * Aggregate-update benchmark (a synthetic scan of `n` networks, rolled back; nothing is kept):
 *   adb shell am broadcast -n us.alumino.worktime.debug/us.alumino.worktime.debug.DebugTriggerReceiver --ei bench 50
 * Starting the FGS from the background requires the battery-optimization exemption
 * (or the app in the foreground) plus "Allow all the time" location.
 */
class DebugTriggerReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val bench = intent.getIntExtra("bench", 0)
        if (bench >= 2) {
            val pending = goAsync()
            App.instance.appScope.launch {
                try {
                    benchmark(bench)
                } finally {
                    pending.finish()
                }
            }
            return
        }
        val test = intent.getBooleanExtra("test", false)
        val ok = if (test) SlotScanService.startTestScan(context) else SlotScanService.startRunNow(context)
        Log.i(TAG, "debug trigger: ${if (test) "test scan" else "run now"} started=$ok")
    }

    private class Rollback : RuntimeException()

    /** Times recording one synthetic [n]-network scan (n(n−1)/2 pair upserts), then rolls it back. */
    private suspend fun benchmark(n: Int) {
        val now = System.currentTimeMillis()
        val sightings = (0 until n).map {
            Sighting(0, "fe:ed:00:00:%02x:%02x".format(it / 256, it % 256), "", -40 - it % 50, 0, 5180, 80)
        }
        val (nodes, pairs) = Aggregates.scan(now, sightings)
        val db = App.instance.db
        var ms = 0L
        try {
            db.withTransaction {
                val start = SystemClock.elapsedRealtime()
                db.aggregateDao().record(nodes, pairs)
                db.aggregateDao().record(nodes, pairs) // second pass: every row takes the UPDATE branch
                ms = SystemClock.elapsedRealtime() - start
                throw Rollback()
            }
        } catch (_: Rollback) {
        }
        Log.i(TAG, "debug bench: ${nodes.size} nodes, ${pairs.size} pairs, insert + update in $ms ms (rolled back)")
    }
}
