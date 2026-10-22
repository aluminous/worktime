package us.alumino.worktime.data

import androidx.room.Dao
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/** Scan events: total, matched, and the oldest scan time (null when empty). */
data class EventStats(val count: Int, val matched: Int, val oldestMs: Long?)

/** Sighting rows and the oldest scan they belong to (null when empty). */
data class SightingStats(val count: Int, val oldestMs: Long?)

/** Map aggregates: access points, pairs and the earliest first sighting (null when empty). */
data class AggregateStats(val nodes: Int, val pairs: Int, val sinceMs: Long?)

/** Locations and distinct designated BSSIDs. */
data class LocationStats(val locations: Int, val bssids: Int)

/** Read-only counts for Settings' "Stored data" section. */
@Dao
interface DataStatsDao {

    @Query(
        "SELECT COUNT(*) AS count, COALESCE(SUM(matched), 0) AS matched, MIN(scannedAtMs) AS oldestMs " +
            "FROM scan_event"
    )
    fun eventStats(): Flow<EventStats>

    @Query(
        "SELECT COUNT(*) AS count, MIN(e.scannedAtMs) AS oldestMs " +
            "FROM bssid_sighting s JOIN scan_event e ON e.id = s.eventId"
    )
    fun sightingStats(): Flow<SightingStats>

    @Query(
        "SELECT (SELECT COUNT(*) FROM bssid_node) AS nodes, (SELECT COUNT(*) FROM bssid_pair) AS pairs, " +
            "(SELECT MIN(firstSeenMs) FROM bssid_node) AS sinceMs"
    )
    fun aggregateStats(): Flow<AggregateStats>

    @Query(
        "SELECT (SELECT COUNT(*) FROM location) AS locations, " +
            "(SELECT COUNT(DISTINCT bssid) FROM location_bssid) AS bssids"
    )
    fun locationStats(): Flow<LocationStats>
}
