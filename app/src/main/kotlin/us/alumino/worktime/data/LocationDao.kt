package us.alumino.worktime.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Dao
interface LocationDao {

    @Transaction
    @Query("SELECT * FROM location ORDER BY sortOrder, id")
    fun observeAll(): Flow<List<LocationWithBssids>>

    @Transaction
    @Query("SELECT * FROM location ORDER BY sortOrder, id")
    suspend fun all(): List<LocationWithBssids>

    @Query("SELECT COUNT(*) FROM location")
    suspend fun count(): Int

    @Query("SELECT COALESCE(MAX(sortOrder) + 1, 0) FROM location")
    suspend fun nextSortOrder(): Int

    @Insert
    suspend fun insert(location: Location): Long

    @Query("UPDATE location SET name = :name WHERE id = :id")
    suspend fun rename(id: Long, name: String)

    @Query("UPDATE location SET minRssi = :minRssi WHERE id = :id")
    suspend fun setMinRssi(id: Long, minRssi: Int?)

    @Query("UPDATE location SET color = :color WHERE id = :id")
    suspend fun setColor(id: Long, color: Int)

    @Query("UPDATE location SET icon = :icon WHERE id = :id")
    suspend fun setIcon(id: Long, icon: String)

    @Query("UPDATE location SET tracked = :tracked WHERE id = :id")
    suspend fun setTracked(id: Long, tracked: Boolean)

    /** Colours in use, for picking a fresh one. */
    @Query("SELECT color FROM location")
    suspend fun colors(): List<Int>

    /** Locations still missing a colour or icon (new after the v3 -> v4 migration). */
    @Query("SELECT * FROM location WHERE color = 0 OR icon = ''")
    suspend fun unstyled(): List<Location>

    /** Cascades to the location's BSSIDs and scan matches. */
    @Query("DELETE FROM location WHERE id = :id")
    suspend fun delete(id: Long)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertBssids(rows: List<LocationBssid>)

    @Query("DELETE FROM location_bssid WHERE locationId = :id AND bssid = :bssid")
    suspend fun deleteBssid(id: Long, bssid: String)

    @Query("DELETE FROM location_bssid WHERE locationId = :id")
    suspend fun clearBssids(id: Long)

    @Transaction
    suspend fun replaceBssids(id: Long, bssids: Set<String>) {
        clearBssids(id)
        insertBssids(bssids.map { LocationBssid(id, it) })
    }

    @Query("SELECT COUNT(*) FROM location_bssid")
    suspend fun bssidCount(): Int

    /** Attributes every matched v1 event to [locationId] (no per-BSSID detail is known). */
    @Query(
        """
        INSERT OR IGNORE INTO scan_match (eventId, locationId, bssid, rssi, via, ageMs)
        SELECT id, :locationId, '', COALESCE(rssi, 0), 'legacy', NULL
        FROM scan_event WHERE matched = 1
        """
    )
    suspend fun backfillLegacyMatches(locationId: Long)

    /** Creates the v1 location from legacy prefs and backfills its matches, atomically. */
    @Transaction
    suspend fun seedLegacy(name: String, minRssi: Int?, bssids: Set<String>): Long {
        val id = insert(Location(name = name, minRssi = minRssi, sortOrder = 0))
        insertBssids(bssids.map { LocationBssid(id, it) })
        backfillLegacyMatches(id)
        return id
    }
}
