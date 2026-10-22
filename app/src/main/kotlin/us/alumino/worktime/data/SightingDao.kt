package us.alumino.worktime.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface SightingDao {

    @Insert
    suspend fun insertAll(rows: List<Sighting>)

    /** Deletes sightings of events scanned before [cutoffMs]. */
    @Query("DELETE FROM bssid_sighting WHERE eventId IN (SELECT id FROM scan_event WHERE scannedAtMs < :cutoffMs)")
    suspend fun pruneBefore(cutoffMs: Long): Int

    /** Per-BSSID stats over events scanned at/after [sinceMs]. */
    @Query(
        """
        SELECT s.bssid AS bssid, MAX(s.ssid) AS ssid, COUNT(DISTINCT e.slotStartMs) AS slotCount,
               COUNT(*) AS scanCount, MAX(e.scannedAtMs) AS lastSeenMs, MAX(s.rssi) AS bestRssi,
               AVG(s.rssi) AS meanRssi, MAX(s.frequencyMhz) AS frequencyMhz
        FROM bssid_sighting s
        JOIN scan_event e ON e.id = s.eventId
        WHERE e.scannedAtMs >= :sinceMs
        GROUP BY s.bssid
        """
    )
    fun stats(sinceMs: Long): Flow<List<BssidStats>>

    /** Number of distinct slots with at least one sighting since [sinceMs] (denominator for "seen in x of y slots"). */
    @Query(
        """
        SELECT COUNT(DISTINCT e.slotStartMs) FROM scan_event e
        WHERE e.scannedAtMs >= :sinceMs
          AND EXISTS (SELECT 1 FROM bssid_sighting s WHERE s.eventId = e.id)
        """
    )
    fun slotCount(sinceMs: Long): Flow<Int>

    /** Every sighting since [sinceMs] joined with its event, for the map (WP-C). Ordered by eventId. */
    @Query(
        """
        SELECT s.eventId AS eventId, e.slotStartMs AS slotStartMs, e.scannedAtMs AS scannedAtMs,
               e.source AS source, s.bssid AS bssid, s.ssid AS ssid, s.rssi AS rssi, s.ageMs AS ageMs,
               s.frequencyMhz AS frequencyMhz, s.channelWidthMhz AS channelWidthMhz
        FROM bssid_sighting s
        JOIN scan_event e ON e.id = s.eventId
        WHERE e.scannedAtMs >= :sinceMs
        ORDER BY s.eventId
        """
    )
    suspend fun sightingsSince(sinceMs: Long): List<SightingRow>

    /**
     * The sightings of the most recent event that has any (the last scan that saw
     * something), with that event's time; empty if there are none. Re-emits when a scan lands.
     */
    @Query(
        """
        SELECT s.bssid AS bssid, s.rssi AS rssi, e.scannedAtMs AS scannedAtMs
        FROM bssid_sighting s
        JOIN scan_event e ON e.id = s.eventId
        WHERE s.eventId = (SELECT MAX(eventId) FROM bssid_sighting)
        """
    )
    fun lastScan(): Flow<List<LastScanSighting>>

    /**
     * The sightings of every event of the slot starting at [slotStartMs], one row per
     * BSSID with its best rssi and latest scan time; empty if none are stored.
     */
    @Query(
        """
        SELECT s.bssid AS bssid, MAX(s.rssi) AS rssi, MAX(e.scannedAtMs) AS scannedAtMs
        FROM bssid_sighting s
        JOIN scan_event e ON e.id = s.eventId
        WHERE e.slotStartMs = :slotStartMs
        GROUP BY s.bssid
        """
    )
    fun slotScan(slotStartMs: Long): Flow<List<LastScanSighting>>
}

/** One network of the last scan with sightings ([SightingDao.lastScan]) or of a slot ([SightingDao.slotScan]). */
data class LastScanSighting(
    val bssid: String,
    val rssi: Int,
    val scannedAtMs: Long,
)

/**
 * Per-BSSID aggregate over the sightings window. [ssid] is MAX(ssid), i.e. any
 * non-empty name seen for it ("" if always hidden). [frequencyMhz] is
 * MAX(frequencyMhz) (0 if never recorded).
 */
data class BssidStats(
    val bssid: String,
    val ssid: String,
    val slotCount: Int,
    val scanCount: Int,
    val lastSeenMs: Long,
    val bestRssi: Int,
    val meanRssi: Double,
    val frequencyMhz: Int,
)

/** One sighting with its event's slot, time and source. */
data class SightingRow(
    val eventId: Long,
    val slotStartMs: Long,
    val scannedAtMs: Long,
    val source: String,
    val bssid: String,
    val ssid: String,
    val rssi: Int,
    val ageMs: Long,
    /** 0 = unknown. */
    val frequencyMhz: Int = 0,
    /** 0 = unknown. */
    val channelWidthMhz: Int = 0,
)
