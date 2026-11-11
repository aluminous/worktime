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

/**
 * Plain SharedPreferences wrapper. Locations and their BSSIDs live in Room;
 * [targetCount] is a synchronous mirror of the number of designated BSSIDs
 * (all locations) so alarm code can check it without touching the database.
 */
class Prefs(context: Context) {

    data class Snapshot(
        val enabled: Boolean,
        val aggressiveMode: Boolean,
        val targetCount: Int,
        val scanHours: Set<Int>,
        val scanPattern: ScanPattern,
    )

    private val sp: SharedPreferences =
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    var enabled: Boolean
        get() = sp.getBoolean(KEY_ENABLED, true)
        set(value) = sp.edit().putBoolean(KEY_ENABLED, value).apply()

    var aggressiveMode: Boolean
        get() = sp.getBoolean(KEY_AGGRESSIVE, false)
        set(value) = sp.edit().putBoolean(KEY_AGGRESSIVE, value).apply()

    /**
     * Number of location_bssid rows. Maintained by LocationRepository. Before the
     * first seeding after the v1 -> v2 upgrade it falls back to the legacy BSSID
     * count so the alarm is not cancelled in that window.
     */
    var targetCount: Int
        get() = if (sp.contains(KEY_TARGET_COUNT)) sp.getInt(KEY_TARGET_COUNT, 0) else legacyBssids().size
        set(value) = sp.edit().putInt(KEY_TARGET_COUNT, value).apply()

    /** True once LocationRepository.ensureSeeded has run (so it never re-seeds). */
    var locationsSeeded: Boolean
        get() = sp.getBoolean(KEY_LOCATIONS_SEEDED, false)
        set(value) = sp.edit().putBoolean(KEY_LOCATIONS_SEEDED, value).apply()

    /** True once the map aggregates have been backfilled from bssid_sighting (after the v6 -> v7 upgrade). */
    var aggregatesSeeded: Boolean
        get() = sp.getBoolean(KEY_AGGREGATES_SEEDED, false)
        set(value) = sp.edit().putBoolean(KEY_AGGREGATES_SEEDED, value).apply()

    /** When the map aggregates were last pruned (0 = never); see [us.alumino.worktime.map.Aggregates.pruneDue]. */
    var aggregatesPrunedAtMs: Long
        get() = sp.getLong(KEY_AGGREGATES_PRUNED_AT, 0L)
        set(value) = sp.edit().putLong(KEY_AGGREGATES_PRUNED_AT, value).apply()

    /** v1 designated BSSIDs (lowercase); only read by the v2 seeding. */
    fun legacyBssids(): Set<String> =
        sp.getStringSet(KEY_LEGACY_BSSIDS, null)
            ?.map { it.trim().lowercase() }?.filter { it.isNotEmpty() }?.toSet()
            ?: emptySet()

    /** v1 global minimum RSSI (dBm), null = none; only read by the v2 seeding. */
    fun legacyMinRssi(): Int? =
        if (sp.contains(KEY_LEGACY_MIN_RSSI)) sp.getInt(KEY_LEGACY_MIN_RSSI, 0) else null

    fun clearLegacy() {
        sp.edit().remove(KEY_LEGACY_BSSIDS).remove(KEY_LEGACY_MIN_RSSI).apply()
    }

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

    /** Map: draw the radios of one physical access point as one node (ApGroups). */
    var mapGroupAps: Boolean
        get() = sp.getBoolean(KEY_MAP_GROUP_APS, true)
        set(value) = sp.edit().putBoolean(KEY_MAP_GROUP_APS, value).apply()

    fun snapshot(): Snapshot = Snapshot(enabled, aggressiveMode, targetCount, scanHours, scanPattern)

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
        const val KEY_LEGACY_BSSIDS = "bssids"
        const val KEY_LEGACY_MIN_RSSI = "min_rssi"
        const val KEY_ENABLED = "enabled"
        const val KEY_AGGRESSIVE = "aggressive_mode"
        const val KEY_TARGET_COUNT = "target_count"
        const val KEY_LOCATIONS_SEEDED = "locations_seeded"
        const val KEY_AGGREGATES_SEEDED = "aggregates_seeded"
        const val KEY_AGGREGATES_PRUNED_AT = "aggregates_pruned_at_ms"
        const val KEY_SCAN_HOURS = "scan_hours"
        const val KEY_SCAN_PATTERN = "scan_pattern"
        const val KEY_MAP_GROUP_APS = "map_group_aps"
    }
}
