package us.alumino.worktime.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import us.alumino.worktime.TAG
import us.alumino.worktime.scan.SlotScanService

/**
 * Debug-only, exported. Compressed slot run:
 *   adb shell am broadcast -n us.alumino.worktime.debug/us.alumino.worktime.debug.DebugTriggerReceiver
 * Single test scan:
 *   adb shell am broadcast -n us.alumino.worktime.debug/us.alumino.worktime.debug.DebugTriggerReceiver --ez test true
 * Starting the FGS from the background requires the battery-optimization exemption
 * (or the app in the foreground) plus "Allow all the time" location.
 */
class DebugTriggerReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val test = intent.getBooleanExtra("test", false)
        val ok = if (test) SlotScanService.startTestScan(context) else SlotScanService.startRunNow(context)
        Log.i(TAG, "debug trigger: ${if (test) "test scan" else "run now"} started=$ok")
    }
}
