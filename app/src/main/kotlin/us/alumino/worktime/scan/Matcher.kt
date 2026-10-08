package us.alumino.worktime.scan

/** Pure match rule: per target, BSSID set + optional RSSI threshold + scan-result freshness. */
object Matcher {

    /** One location's designated BSSIDs and optional threshold (dBm). */
    data class Target(
        val locationId: Long,
        val bssids: Set<String>,
        val minRssi: Int?,
    )

    /**
     * [bssid] (lowercase) is the matching AP; [via] is "connected" or "scan";
     * [rssi] is the connected RSSI or the strongest fresh scan match; [ageMs] is the
     * age of the matching scan result (null for connected).
     */
    data class Match(
        val locationId: Long,
        val bssid: String,
        val rssi: Int,
        val via: String,
        val ageMs: Long?,
    )

    const val DEFAULT_MAX_AGE_MS: Long = 5 * 60_000L

    /** At most one [Match] per target, in [targets] order. */
    fun evaluate(
        targets: List<Target>,
        connected: Pair<String, Int>?,
        networks: List<WifiScanner.Network>,
        maxAgeMs: Long = DEFAULT_MAX_AGE_MS,
    ): List<Match> = targets.mapNotNull { evaluateOne(it, connected, networks, maxAgeMs) }

    /** Connected AP wins if it qualifies; else the strongest fresh qualifying scan result. */
    private fun evaluateOne(
        target: Target,
        connected: Pair<String, Int>?,
        networks: List<WifiScanner.Network>,
        maxAgeMs: Long,
    ): Match? {
        if (target.bssids.isEmpty()) return null
        val wanted = target.bssids.map { it.lowercase() }.toSet()
        val minRssi = target.minRssi
        fun strongEnough(rssi: Int) = minRssi == null || rssi >= minRssi

        if (connected != null) {
            val bssid = connected.first.lowercase()
            val rssi = connected.second
            if (bssid in wanted && strongEnough(rssi)) {
                return Match(target.locationId, bssid, rssi, "connected", null)
            }
        }
        val best = networks
            .filter { it.bssid.lowercase() in wanted && it.ageMs < maxAgeMs && strongEnough(it.rssi) }
            .maxByOrNull { it.rssi }
            ?: return null
        return Match(target.locationId, best.bssid.lowercase(), best.rssi, "scan", best.ageMs)
    }
}
