package us.alumino.worktime.schedule

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.LocationManager
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import us.alumino.worktime.App
import us.alumino.worktime.TAG
import us.alumino.worktime.data.ScanEvent
import us.alumino.worktime.scan.SlotScanService
import java.time.Instant
import java.time.ZoneId

/**
 * Fires at the slot's first scan (slot start + min(offsets)). Preflights everything a background-started
 * location FGS needs; only then starts [SlotScanService]. Otherwise logs a
 * "skipped:<reason>" row. Always re-arms the next alarm.
 */
class SlotAlarmReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val now = System.currentTimeMillis()
        // Use the offsets this alarm was armed with (prefs only as a fallback).
        val offsets = intent.getIntArrayExtra(AlarmScheduler.EXTRA_OFFSETS)
            ?.sorted()?.takeIf { it.isNotEmpty() }
            ?: App.instance.prefs.scanPattern.offsets
        val firstOffsetMs = offsets.first() * 60_000L
        val slotStartMs = intent.getLongExtra(AlarmScheduler.EXTRA_SLOT_START_MS, -1L)
            .takeIf { it > 0 }
            ?: (Math.round(now / 60_000.0) * 60_000L - firstOffsetMs)

        // Re-arm first: strictly after max(now, this alarm) so we never re-arm this same slot.
        AlarmScheduler.ensureNextAlarm(context, maxOf(now, slotStartMs + firstOffsetMs))

        val reason = preflight(context)
        if (reason == null) {
            try {
                context.startForegroundService(SlotScanService.slotIntent(context, slotStartMs, offsets))
                Log.i(TAG, "slot alarm: started scan service for slot ${Instant.ofEpochMilli(slotStartMs)}")
                return
            } catch (e: Exception) {
                // ForegroundServiceStartNotAllowedException / SecurityException.
                Log.e(TAG, "slot alarm: startForegroundService failed", e)
                recordSkip(context, slotStartMs, "fgs_denied:${e.javaClass.simpleName}")
                return
            }
        }
        Log.w(TAG, "slot alarm: skipped ($reason)")
        recordSkip(context, slotStartMs, reason)
    }

    private fun recordSkip(context: Context, slotStartMs: Long, reason: String) {
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                App.instance.db.scanEventDao().insert(
                    ScanEvent(
                        slotStartMs = slotStartMs,
                        offsetMin = 0,
                        scannedAtMs = System.currentTimeMillis(),
                        localDate = Instant.ofEpochMilli(slotStartMs)
                            .atZone(ZoneId.systemDefault()).toLocalDate().toString(),
                        matched = false,
                        rssi = null,
                        source = "skipped:$reason",
                        resultCount = 0,
                        ageMs = null,
                    )
                )
            } catch (e: Exception) {
                Log.e(TAG, "slot alarm: failed to record skip", e)
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        /** Null if a background location FGS can be started; else a short reason. */
        fun preflight(ctx: Context): String? {
            val prefs = App.instance.prefs
            if (!prefs.enabled) return "disabled"
            if (prefs.targetCount == 0) return "no_bssids"
            if (ctx.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) !=
                PackageManager.PERMISSION_GRANTED
            ) return "no_fine_location"
            if (ctx.checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION) !=
                PackageManager.PERMISSION_GRANTED
            ) return "no_background_location"
            val lm = ctx.getSystemService(LocationManager::class.java)
            if (lm == null || !lm.isLocationEnabled) return "location_off"
            return null
        }
    }
}
