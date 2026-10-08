package us.alumino.worktime.schedule

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import us.alumino.worktime.TAG

/** Re-arms the slot alarm after boot, clock/zone changes, and app updates. Never starts the FGS. */
class SystemEventsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
            Intent.ACTION_MY_PACKAGE_REPLACED -> {
                Log.i(TAG, "system event ${intent.action}; re-arming alarm")
                AlarmScheduler.ensureNextAlarm(context)
            }
            else -> Log.w(TAG, "system events: unexpected action ${intent.action}")
        }
    }
}
