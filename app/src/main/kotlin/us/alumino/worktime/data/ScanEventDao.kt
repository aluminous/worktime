package us.alumino.worktime.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface ScanEventDao {

    @Insert
    suspend fun insert(e: ScanEvent)

    @Query(
        """
        SELECT localDate, MIN(scannedAtMs) AS firstMs, MAX(scannedAtMs) AS lastMs,
               COUNT(DISTINCT slotStartMs) AS matchedCount
        FROM scan_event
        WHERE matched = 1
        GROUP BY localDate
        ORDER BY localDate DESC
        """
    )
    fun daySummaries(): Flow<List<DaySummary>>

    @Query("SELECT * FROM scan_event ORDER BY scannedAtMs DESC LIMIT :limit")
    fun recent(limit: Int): Flow<List<ScanEvent>>

    @Query(
        """
        SELECT * FROM scan_event
        WHERE localDate = :localDate
        ORDER BY slotStartMs ASC, offsetMin ASC, scannedAtMs ASC
        """
    )
    fun eventsForDate(localDate: String): Flow<List<ScanEvent>>

    @Query("DELETE FROM scan_event")
    suspend fun deleteAll()
}
