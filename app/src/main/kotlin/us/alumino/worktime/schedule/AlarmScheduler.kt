package us.alumino.worktime.schedule

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.util.Log
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import us.alumino.worktime.App
import us.alumino.worktime.TAG
import us.alumino.worktime.ui.MainActivity
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * Keeps exactly one exact alarm armed for the next slot, at its first scan
 * (slot start + min(offsets)). The alarm intent carries the slot start and the
 * offsets it was armed with, so a firing alarm never has to re-derive them.
 */
object AlarmScheduler {

    const val EXTRA_SLOT_START_MS = "us.alumino.worktime.extra.SLOT_START_MS"
    /** IntArray of scan offsets (minutes, ascending) the slot was armed with. */
    const val EXTRA_OFFSETS = "us.alumino.worktime.extra.OFFSETS"

    private const val REQUEST_CODE = 1001
    private const val SHOW_REQUEST_CODE = 1002
    private const val STATE_FILE = "worktime_alarm"
    private const val KEY_NEXT_MS = "next_ms"

    /** Arms (or replaces) the alarm for the next slot after now; cancels if disabled. */
    fun ensureNextAlarm(ctx: Context) = ensureNextAlarm(ctx, System.currentTimeMillis())

    /**
     * Arms the alarm for the first alarm time strictly after [afterMs]. The alarm
     * receiver passes max(now, firedAlarmMs) so an alarm that fires a hair early
     * can never re-arm itself.
     */
    fun ensureNextAlarm(ctx: Context, afterMs: Long) {
        val app = ctx.applicationContext
        val prefs = App.instance.prefs
        if (!prefs.enabled || prefs.targetCount == 0) {
            Log.i(TAG, "alarm: disabled or no BSSIDs; cancelling")
            cancel(app)
            return
        }
        val offsets = prefs.scanPattern.offsets
        val zone = ZoneId.systemDefault()
        val from = ZonedDateTime.ofInstant(Instant.ofEpochMilli(afterMs), zone)
        val slotStart = SlotSchedule.nextSlotStart(from, prefs.scanHours, offsets)
        if (slotStart == null) {
            Log.i(TAG, "alarm: no scan hours selected; cancelling")
            cancel(app)
            return
        }
        val alarm = SlotSchedule.alarmTimeFor(slotStart, offsets)
        val alarmMs = alarm.toInstant().toEpochMilli()
        val slotStartMs = slotStart.toInstant().toEpochMilli()

        val am = app.getSystemService(AlarmManager::class.java)
        if (!am.canScheduleExactAlarms()) {
            // USE_EXACT_ALARM is auto-granted on 33+, so this should never happen.
            Log.w(TAG, "alarm: canScheduleExactAlarms() == false; trying anyway")
        }
        val pi = alarmPendingIntent(app, slotStartMs, offsets)
        try {
            if (prefs.aggressiveMode) {
                val show = PendingIntent.getActivity(
                    app,
                    SHOW_REQUEST_CODE,
                    Intent(app, MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                )
                am.setAlarmClock(AlarmManager.AlarmClockInfo(alarmMs, show), pi)
            } else {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, alarmMs, pi)
            }
            state(app).edit().putLong(KEY_NEXT_MS, alarmMs).apply()
            Log.i(
                TAG,
                "alarm: armed for $alarm (slot ${slotStart.toLocalTime()}, offsets $offsets" +
                    ", ${if (prefs.aggressiveMode) "alarmClock" else "exactAllowWhileIdle"})",
            )
        } catch (e: SecurityException) {
            Log.e(TAG, "alarm: cannot schedule exact alarm", e)
            state(app).edit().remove(KEY_NEXT_MS).apply()
        }
    }

    fun cancel(ctx: Context) {
        val app = ctx.applicationContext
        val existing = PendingIntent.getBroadcast(
            app,
            REQUEST_CODE,
            baseIntent(app),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_NO_CREATE,
        )
        if (existing != null) {
            app.getSystemService(AlarmManager::class.java).cancel(existing)
            existing.cancel()
        }
        state(app).edit().remove(KEY_NEXT_MS).apply()
    }

    /** Epoch ms of the armed alarm (the slot's first scan), or null if none is armed. */
    fun nextScheduled(ctx: Context): Long? {
        val app = ctx.applicationContext
        val sp = state(app)
        if (!sp.contains(KEY_NEXT_MS)) return null
        // After a reboot the PendingIntent (and alarm) is gone until BOOT_COMPLETED re-arms.
        val exists = PendingIntent.getBroadcast(
            app,
            REQUEST_CODE,
            baseIntent(app),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_NO_CREATE,
        ) != null
        return if (exists) sp.getLong(KEY_NEXT_MS, 0L) else null
    }

    /** [nextScheduled] as a Flow that re-emits whenever the alarm is re-armed or cancelled. */
    fun nextScheduledFlow(ctx: Context): Flow<Long?> = callbackFlow {
        val app = ctx.applicationContext
        val sp = state(app)
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
            trySend(nextScheduled(app))
        }
        sp.registerOnSharedPreferenceChangeListener(listener)
        trySend(nextScheduled(app))
        awaitClose { sp.unregisterOnSharedPreferenceChangeListener(listener) }
    }.conflate().distinctUntilChanged()

    private fun baseIntent(ctx: Context): Intent = Intent(ctx, SlotAlarmReceiver::class.java)

    private fun alarmPendingIntent(ctx: Context, slotStartMs: Long, offsets: List<Int>): PendingIntent =
        PendingIntent.getBroadcast(
            ctx,
            REQUEST_CODE,
            baseIntent(ctx)
                .putExtra(EXTRA_SLOT_START_MS, slotStartMs)
                .putExtra(EXTRA_OFFSETS, offsets.toIntArray()),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

    private fun state(ctx: Context): SharedPreferences =
        ctx.getSharedPreferences(STATE_FILE, Context.MODE_PRIVATE)
}
