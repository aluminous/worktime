package us.alumino.worktime.data

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * Long-term per-BSSID totals for the map, updated at scan time and kept while the
 * BSSID is seen at least every [us.alumino.worktime.map.Aggregates.NODE_TTL_DAYS]
 * (raw sightings only last [Sightings.WINDOW_DAYS]).
 *
 * [scans] counts usable scans (see [us.alumino.worktime.map.Aggregates.usable]) with at
 * least two networks, as the map does; a lone network only moves [firstSeenMs] /
 * [lastSeenMs] and the radio info. [bestRssi] is over those usable scans
 * ([NO_RSSI] if none). [ssid] is the most recent non-empty SSID; [frequencyMhz] and
 * [channelWidthMhz] the most recent non-zero values (0 = unknown).
 */
@Entity(tableName = "bssid_node")
data class NodeAgg(
    @PrimaryKey val bssid: String,
    val ssid: String,
    val scans: Int,
    val firstSeenMs: Long,
    val lastSeenMs: Long,
    val bestRssi: Int,
    val frequencyMhz: Int,
    val channelWidthMhz: Int,
) {
    companion object {
        /** [bestRssi] of a node that has only been heard alone. */
        const val NO_RSSI = -1000
    }
}

/**
 * Long-term totals for two BSSIDs heard in the same usable scan, [a] < [b].
 * [bound1] ≤ [bound2] are the two smallest per-scan distance bounds r(rssi_a) + r(rssi_b)
 * seen so far ([bound2] is +∞ while [count] is 1). [sameBandCount] / [deltaSumDb]
 * sum |rssi_a − rssi_b| over the shared scans where both were on the same band
 * (unknown counts as the same), for [us.alumino.worktime.map.ApGroups].
 * Pairs with [count] 1 are deleted once [lastSeenMs] is older than
 * [us.alumino.worktime.map.Aggregates.PAIR_ONCE_TTL_DAYS]; all pairs of a pruned node go with it.
 */
@Entity(tableName = "bssid_pair", primaryKeys = ["a", "b"])
data class PairAgg(
    val a: String,
    val b: String,
    val count: Int,
    val bound1: Double,
    val bound2: Double,
    val sameBandCount: Int,
    val deltaSumDb: Double,
    val lastSeenMs: Long,
)
