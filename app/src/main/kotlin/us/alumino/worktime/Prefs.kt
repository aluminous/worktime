package us.alumino.worktime

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import us.alumino.worktime.schedule.ScanPattern
import us.alumino.worktime.schedule.SlotSchedule

/** Plain SharedPreferences wrapper. BSSIDs are always stored lowercase. */
class Prefs(context: Context) {

    data class Snapshot(
        val bssids: Set<String>,
        val minRssi: Int?,
        val enabled: Boolean,
        val aggressiveMode: Boolean,
        val scanHours: Set<Int>,
        val scanPattern: ScanPattern,
    )

    private val sp: SharedPreferences =
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    var bssids: Set<String>
        get() = sp.getStringSet(KEY_BSSIDS, null)?.toSet() ?: emptySet()
        set(value) {
            val normalized = value.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()
            sp.edit().putStringSet(KEY_BSSIDS, normalized).apply()
        }

    /** Minimum RSSI (dBm) for a match; null = no threshold. */
    var minRssi: Int?
        get() = if (sp.contains(KEY_MIN_RSSI)) sp.getInt(KEY_MIN_RSSI, 0) else null
        set(value) {
            sp.edit().apply {
                if (value == null) remove(KEY_MIN_RSSI) else putInt(KEY_MIN_RSSI, value)
            }.apply()
        }

    var enabled: Boolean
        get() = sp.getBoolean(KEY_ENABLED, true)
        set(value) = sp.edit().putBoolean(KEY_ENABLED, value).apply()

    var aggressiveMode: Boolean
        get() = sp.getBoolean(KEY_AGGRESSIVE, false)
        set(value) = sp.edit().putBoolean(KEY_AGGRESSIVE, value).apply()

    /** Hours (0-23) whose :00 and :30 slots are scanned; may be empty (nothing scheduled). */
    var scanHours: Set<Int>
        get() = sp.getStringSet(KEY_SCAN_HOURS, null)
            ?.mapNotNull { it.toIntOrNull() }?.filter { it in 0..23 }?.toSet()
            ?: SlotSchedule.DEFAULT_HOURS
        set(value) = sp.edit()
            .putStringSet(KEY_SCAN_HOURS, value.filter { it in 0..23 }.map { it.toString() }.toSet())
            .apply()

    var scanPattern: ScanPattern
        get() = ScanPattern.fromKey(sp.getString(KEY_SCAN_PATTERN, null))
        set(value) = sp.edit().putString(KEY_SCAN_PATTERN, value.key).apply()

    fun snapshot(): Snapshot = Snapshot(bssids, minRssi, enabled, aggressiveMode, scanHours, scanPattern)

    /** Emits the current snapshot, then a new one after every preference change. */
    fun flow(): Flow<Snapshot> = callbackFlow {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
            trySend(snapshot())
        }
        sp.registerOnSharedPreferenceChangeListener(listener)
        trySend(snapshot())
        awaitClose { sp.unregisterOnSharedPreferenceChangeListener(listener) }
    }.conflate().distinctUntilChanged()

    private companion object {
        const val FILE = "worktime"
        const val KEY_BSSIDS = "bssids"
        const val KEY_MIN_RSSI = "min_rssi"
        const val KEY_ENABLED = "enabled"
        const val KEY_AGGRESSIVE = "aggressive_mode"
        const val KEY_SCAN_HOURS = "scan_hours"
        const val KEY_SCAN_PATTERN = "scan_pattern"
    }
}
