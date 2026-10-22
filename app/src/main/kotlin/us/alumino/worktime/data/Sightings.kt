package us.alumino.worktime.data

/**
 * Retention of the bssid_sighting table.
 *
 * The map's long-term knowledge lives in the bssid_node / bssid_pair aggregates
 * (map.Aggregates), so raw rows only serve "seen in x of y slots", the map's slot and
 * last-scan highlights, and rebuilding the aggregates ("Rebuild map data").
 *
 * Sizing: a sighting row is ≈ 100 B on disk including the primary key and the
 * bssid index (17-char BSSID, short SSID). A busy office scan sees ~50–60
 * networks; 15 hours × 2 slots × 3 scans = 90 scans/day → ≈ 5 400 rows ≈ 0.5 MB
 * per day, so 30 days ≈ 16 MB worst case, usually far less (home and weekends
 * see few networks).
 */
object Sightings {
    /** Rolling window kept in bssid_sighting. */
    const val WINDOW_DAYS = 30

    fun windowStartMs(nowMs: Long = System.currentTimeMillis()) = nowMs - WINDOW_DAYS * 86_400_000L
}
