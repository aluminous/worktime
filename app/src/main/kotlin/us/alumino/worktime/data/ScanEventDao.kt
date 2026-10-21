package us.alumino.worktime.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Dao
interface ScanEventDao {

    @Insert
    suspend fun insert(e: ScanEvent): Long

    @Insert
    suspend fun insertMatches(matches: List<ScanMatch>)

    /** Inserts [event] and its [matches] (their eventId is replaced by the new row id). */
    @Transaction
    suspend fun insertWithMatches(event: ScanEvent, matches: List<ScanMatch>): Long {
        val id = insert(event)
        if (matches.isNotEmpty()) insertMatches(matches.map { it.copy(eventId = id) })
        return id
    }

    @Insert
    suspend fun insertSightings(rows: List<Sighting>)

    /**
     * Inserts [event], its [matches] and the [sightings] of every network it saw, in
     * one transaction (eventIds are replaced by the new row id).
     */
    @Transaction
    suspend fun insertWithMatches(event: ScanEvent, matches: List<ScanMatch>, sightings: List<Sighting>): Long {
        val id = insertWithMatches(event, matches)
        if (sightings.isNotEmpty()) insertSightings(sightings.map { it.copy(eventId = id) })
        return id
    }

    /** Per-day hours of tracked locations (Today and History); untracked ones are left out. */
    @Query(
        """
        SELECT e.localDate AS localDate, l.id AS locationId, l.name AS name,
               l.color AS color, l.icon AS icon,
               MIN(e.scannedAtMs) AS firstMs, MAX(e.scannedAtMs) AS lastMs,
               MIN(e.slotStartMs + e.offsetMin * 60000) AS firstNominalMs,
               MAX(e.slotStartMs + e.offsetMin * 60000) AS lastNominalMs,
               COUNT(DISTINCT e.slotStartMs) AS slotCount
        FROM scan_match m
        JOIN scan_event e ON e.id = m.eventId
        JOIN location l ON l.id = m.locationId
        WHERE l.tracked = 1
        GROUP BY e.localDate, l.id
        ORDER BY e.localDate DESC, l.sortOrder, l.id
        """
    )
    fun daySummaries(): Flow<List<DayLocationSummary>>

    @Transaction
    @Query("SELECT * FROM scan_event ORDER BY scannedAtMs DESC LIMIT :limit")
    fun recent(limit: Int): Flow<List<EventWithMatches>>

    @Transaction
    @Query(
        """
        SELECT * FROM scan_event
        WHERE localDate = :localDate
        ORDER BY slotStartMs ASC, offsetMin ASC, scannedAtMs ASC
        """
    )
    fun eventsForDate(localDate: String): Flow<List<EventWithMatches>>

    /** Deletes all events; their matches and sightings go with them (FK cascade). */
    @Query("DELETE FROM scan_event")
    suspend fun deleteAll()
}
