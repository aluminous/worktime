package us.alumino.worktime.data

import android.content.Context
import android.util.Log
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import us.alumino.worktime.Prefs
import us.alumino.worktime.TAG
import us.alumino.worktime.scan.Matcher
import us.alumino.worktime.schedule.AlarmScheduler
import us.alumino.worktime.ui.LocationStyle

/**
 * Named locations and their BSSIDs. Every mutation refreshes [Prefs.targetCount]
 * and re-arms (or cancels) the slot alarm. Mutations and [targets] first make sure
 * the one-time v1 -> v2 seeding has run, so callers never race [ensureSeeded].
 */
class LocationRepository(
    context: Context,
    db: AppDatabase,
    private val prefs: Prefs,
) {
    private val appContext = context.applicationContext
    private val dao = db.locationDao()
    private val mutex = Mutex()

    @Volatile
    private var seeded = false

    fun locations(): Flow<List<LocationWithBssids>> = dao.observeAll()

    suspend fun targets(): List<Matcher.Target> {
        ensureSeeded()
        return dao.all().map { l ->
            Matcher.Target(l.location.id, l.bssids.map { it.bssid }.toSet(), l.location.minRssi)
        }
    }

    /** Adds a location at the end of the list, with a random unused palette colour; returns its id. */
    suspend fun add(name: String): Long = mutate {
        dao.insert(
            Location(
                name = name.trim(),
                minRssi = null,
                sortOrder = dao.nextSortOrder(),
                color = LocationStyle.randomColor(dao.colors()),
                icon = LocationStyle.DEFAULT_ICON,
            )
        )
    }

    suspend fun rename(id: Long, name: String) = mutate { dao.rename(id, name.trim()) }

    /** Deletes the location with its BSSIDs and scan matches. */
    suspend fun delete(id: Long) = mutate { dao.delete(id) }

    suspend fun setBssids(id: Long, bssids: Set<String>) = mutate {
        dao.replaceBssids(id, bssids.mapNotNull(::normalize).toSet())
    }

    suspend fun addBssid(id: Long, bssid: String) = mutate {
        normalize(bssid)?.let { dao.insertBssids(listOf(LocationBssid(id, it))) }
        Unit
    }

    suspend fun removeBssid(id: Long, bssid: String) = mutate {
        normalize(bssid)?.let { dao.deleteBssid(id, it) }
        Unit
    }

    /** Minimum RSSI (dBm) for this location; null = no threshold. */
    suspend fun setMinRssi(id: Long, minRssi: Int?) = mutate { dao.setMinRssi(id, minRssi) }

    /** Chip colour (ARGB, from [LocationStyle.PALETTE]). Cosmetic: no alarm refresh. */
    suspend fun setColor(id: Long, argb: Int) = style { dao.setColor(id, argb) }

    /** Chip icon (one symbol from [LocationStyle.ICONS]). */
    suspend fun setIcon(id: Long, symbol: String) = style { dao.setIcon(id, symbol) }

    /** Whether hours here count (Today, History, day cards). Matching is unaffected: no alarm refresh. */
    suspend fun setTracked(id: Long, tracked: Boolean) = style { dao.setTracked(id, tracked) }

    /**
     * One-time v1 -> v2 seeding (idempotent; called from App.onCreate). If no
     * location exists yet, creates "Work" from the legacy BSSID set and threshold,
     * attributes every matched v1 event to it, then drops the legacy prefs.
     * Also styles locations that have no colour / icon yet (v3 -> v4 migration,
     * or the seeded "Work").
     */
    suspend fun ensureSeeded() {
        if (seeded) return
        mutex.withLock { seedLocked() }
    }

    private suspend fun seedLocked() {
        if (seeded) return
        if (!prefs.locationsSeeded) {
            if (dao.count() == 0) {
                val bssids = prefs.legacyBssids()
                val minRssi = prefs.legacyMinRssi()
                val id = dao.seedLegacy("Work", minRssi, bssids)
                Log.i(TAG, "locations: seeded Work (id=$id) with ${bssids.size} BSSIDs, minRssi=$minRssi")
            }
            prefs.locationsSeeded = true
            refreshLocked()
            prefs.clearLegacy()
        }
        styleMissingLocked()
        seeded = true
    }

    /** Random palette colour (unused ones first) and the default icon where missing. */
    private suspend fun styleMissingLocked() {
        val missing = dao.unstyled()
        if (missing.isEmpty()) return
        val used = dao.colors().toMutableList()
        for (l in missing) {
            if (l.color == 0) {
                val c = LocationStyle.randomColor(used)
                dao.setColor(l.id, c)
                used += c
            }
            if (l.icon.isEmpty()) dao.setIcon(l.id, LocationStyle.DEFAULT_ICON)
        }
        Log.i(TAG, "locations: styled ${missing.size} location(s)")
    }

    private suspend fun <T> style(block: suspend () -> T): T = mutex.withLock {
        seedLocked()
        block()
    }

    private suspend fun <T> mutate(block: suspend () -> T): T = mutex.withLock {
        seedLocked()
        val result = block()
        refreshLocked()
        result
    }

    private suspend fun refreshLocked() {
        prefs.targetCount = dao.bssidCount()
        AlarmScheduler.ensureNextAlarm(appContext)
    }

    private fun normalize(bssid: String): String? = bssid.trim().lowercase().takeIf { it.isNotEmpty() }
}
