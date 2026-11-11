package us.alumino.worktime.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

/**
 * The map's long-term aggregates (bssid_node, bssid_pair). Each upsert is one SQL
 * statement mirroring [us.alumino.worktime.map.Aggregates.merge]; callers run a scan's
 * upserts inside the transaction that stores its sightings.
 */
@Dao
interface AggregateDao {

    /** Adds one scan's contribution [n] (scans 0 or 1, firstSeenMs = lastSeenMs = scan time). */
    @Query(
        """
        INSERT INTO bssid_node (bssid, ssid, scans, firstSeenMs, lastSeenMs, bestRssi, frequencyMhz, channelWidthMhz)
        VALUES (:bssid, :ssid, :scans, :atMs, :atMs, :bestRssi, :frequencyMhz, :channelWidthMhz)
        ON CONFLICT(bssid) DO UPDATE SET
            ssid = CASE WHEN excluded.ssid <> '' THEN excluded.ssid ELSE ssid END,
            scans = scans + excluded.scans,
            firstSeenMs = MIN(firstSeenMs, excluded.firstSeenMs),
            lastSeenMs = MAX(lastSeenMs, excluded.lastSeenMs),
            bestRssi = MAX(bestRssi, excluded.bestRssi),
            frequencyMhz = CASE WHEN excluded.frequencyMhz <> 0 THEN excluded.frequencyMhz ELSE frequencyMhz END,
            channelWidthMhz = CASE WHEN excluded.channelWidthMhz <> 0 THEN excluded.channelWidthMhz ELSE channelWidthMhz END
        """
    )
    suspend fun upsertNode(
        bssid: String,
        ssid: String,
        scans: Int,
        atMs: Long,
        bestRssi: Int,
        frequencyMhz: Int,
        channelWidthMhz: Int,
    )

    /**
     * Adds one shared scan with distance bound [bound]. SQLite evaluates every SET
     * expression against the old row, so bound2 sees the old bound1.
     */
    @Query(
        """
        INSERT INTO bssid_pair (a, b, count, bound1, bound2, sameBandCount, deltaSumDb, lastSeenMs)
        VALUES (:a, :b, 1, :bound, 9e999, :sameBand, :deltaDb, :atMs)
        ON CONFLICT(a, b) DO UPDATE SET
            count = count + 1,
            bound1 = MIN(bound1, excluded.bound1),
            bound2 = CASE WHEN excluded.bound1 < bound1 THEN bound1
                          WHEN excluded.bound1 < bound2 THEN excluded.bound1
                          ELSE bound2 END,
            sameBandCount = sameBandCount + excluded.sameBandCount,
            deltaSumDb = deltaSumDb + excluded.deltaSumDb,
            lastSeenMs = MAX(lastSeenMs, excluded.lastSeenMs)
        """
    )
    suspend fun upsertPair(a: String, b: String, bound: Double, sameBand: Int, deltaDb: Double, atMs: Long)

    /** Applies one scan's contributions (from [us.alumino.worktime.map.Aggregates.scan]). */
    suspend fun record(nodes: List<NodeAgg>, pairs: List<PairAgg>) {
        for (n in nodes) {
            upsertNode(n.bssid, n.ssid, n.scans, n.lastSeenMs, n.bestRssi, n.frequencyMhz, n.channelWidthMhz)
        }
        for (p in pairs) upsertPair(p.a, p.b, p.bound1, p.sameBandCount, p.deltaSumDb, p.lastSeenMs)
    }

    @Query("SELECT bssid FROM bssid_node WHERE lastSeenMs < :cutoffMs")
    suspend fun staleNodes(cutoffMs: Long): List<String>

    @Query("DELETE FROM bssid_pair WHERE a IN (:bssids) OR b IN (:bssids)")
    suspend fun deletePairsOf(bssids: List<String>)

    @Query("DELETE FROM bssid_node WHERE bssid IN (:bssids)")
    suspend fun deleteNodes(bssids: List<String>)

    /** Deletes nodes not seen since [cutoffMs] and their pairs; returns how many nodes went. */
    @Transaction
    suspend fun pruneBefore(cutoffMs: Long): Int {
        // A full scan of bssid_node (thousands of rows); the pair delete only runs when something expired.
        val stale = staleNodes(cutoffMs)
        // Chunked to stay under SQLite's bound-variable limit.
        for (chunk in stale.chunked(400)) {
            deletePairsOf(chunk)
            deleteNodes(chunk)
        }
        return stale.size
    }

    /**
     * Deletes pairs seen in one scan only and not since [cutoffMs]
     * ([us.alumino.worktime.map.Aggregates.PAIR_ONCE_TTL_DAYS]); returns how many went.
     * A full scan of bssid_pair, so it runs at most daily
     * ([us.alumino.worktime.map.Aggregates.pruneDue]). The node version does not change:
     * count-1 pairs are never edges, so the map's snapshot stays valid.
     */
    @Query("DELETE FROM bssid_pair WHERE count = 1 AND lastSeenMs < :cutoffMs")
    suspend fun prunePairsSeenOnce(cutoffMs: Long): Int

    @Query("SELECT * FROM bssid_node")
    suspend fun nodes(): List<NodeAgg>

    /**
     * The next [limit] pairs with count ≥ [minCount] after (afterA, afterB) in primary-key
     * order; start with ("", ""). Keyset paging: `a >= :afterA` lets SQLite seek in the
     * primary-key index, so every page costs the same however far in it is (OFFSET would
     * rescan everything before it).
     */
    @Query(
        """
        SELECT * FROM bssid_pair
        WHERE count >= :minCount AND a >= :afterA AND (a > :afterA OR b > :afterB)
        ORDER BY a, b LIMIT :limit
        """
    )
    suspend fun pairsAfter(minCount: Int, afterA: String, afterB: String, limit: Int): List<PairAgg>

    /**
     * Cheap fingerprint of the aggregates: every recorded scan adds to [MapVersion.scans]
     * (or, for a lone network, moves [MapVersion.lastSeenMs]) and pruning changes
     * [MapVersion.nodes]. Re-emits whenever bssid_node is written, e.g. when a scan lands.
     */
    @Query(VERSION)
    fun versions(): Flow<MapVersion>

    @Query(VERSION)
    suspend fun version(): MapVersion

    /** Scans that saw at least two networks since [sinceMs]: the map's "n scans". */
    @Query("SELECT COUNT(*) FROM scan_event WHERE resultCount >= 2 AND scannedAtMs >= :sinceMs")
    suspend fun scanCount(sinceMs: Long): Int

    @Insert
    suspend fun insertNodes(rows: List<NodeAgg>)

    @Insert
    suspend fun insertPairs(rows: List<PairAgg>)

    @Query("DELETE FROM bssid_pair")
    suspend fun clearPairs()

    @Query("DELETE FROM bssid_node")
    suspend fun clearNodes()

    @Transaction
    suspend fun clearAll() {
        clearPairs()
        clearNodes()
    }

    /** Replaces both tables with [nodes] and [pairs] in one transaction. */
    @Transaction
    suspend fun replaceAll(nodes: List<NodeAgg>, pairs: List<PairAgg>) {
        clearAll()
        insertNodes(nodes)
        insertPairs(pairs)
    }
}

private const val VERSION =
    "SELECT COUNT(*) AS nodes, COALESCE(SUM(scans), 0) AS scans, COALESCE(MAX(lastSeenMs), 0) AS lastSeenMs FROM bssid_node"

/** See [AggregateDao.versions]. */
data class MapVersion(val nodes: Int, val scans: Long, val lastSeenMs: Long)
