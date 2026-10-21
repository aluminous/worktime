package us.alumino.worktime.data

/**
 * Retention of the bssid_sighting table.
 *
 * Sizing: a sighting row is ≈ 100 B on disk including the primary key and the
 * bssid index (17-char BSSID, short SSID). A busy office scan sees ~50–60
 * networks; 15 hours × 2 slots × 3 scans = 90 scans/day → ≈ 5 400 rows ≈ 0.5 MB
 * per day. 14 days ≈ 7–8 MB worst case, usually far less (home and weekends see
 * few networks); 30 days would approach 16 MB. 14 days is enough for "seen in x
 * of y slots" and for the BSSID map; longer-term knowledge belongs in per-pair
 * aggregates (follow-up), not in raw sightings.
 */
object Sightings {
    /** Rolling window kept in bssid_sighting. */
    const val WINDOW_DAYS = 14

    fun windowStartMs(nowMs: Long = System.currentTimeMillis()) = nowMs - WINDOW_DAYS * 86_400_000L
}
