package us.alumino.worktime.scan

/** Pure match rule: target BSSID set + optional RSSI threshold + scan-result freshness. */
object Matcher {

    /**
     * [via] is "connected", "scan" or "none". [rssi] is the matching RSSI (strongest
     * scan match, or the connected RSSI). [ageMs] is the age of the matching scan
     * result (null for connected/none).
     */
    data class Result(
        val matched: Boolean,
        val rssi: Int?,
        val via: String,
        val ageMs: Long? = null,
    )

    const val DEFAULT_MAX_AGE_MS: Long = 5 * 60_000L

    fun evaluate(
        targets: Set<String>,
        minRssi: Int?,
        connected: Pair<String, Int>?,
        networks: List<WifiScanner.Network>,
        maxAgeMs: Long = DEFAULT_MAX_AGE_MS,
    ): Result {
        if (targets.isEmpty()) return Result(false, null, "none")
        val wanted = targets.map { it.lowercase() }.toSet()
        fun strongEnough(rssi: Int) = minRssi == null || rssi >= minRssi

        if (connected != null) {
            val (bssid, rssi) = connected
            if (bssid.lowercase() in wanted && strongEnough(rssi)) {
                return Result(true, rssi, "connected")
            }
        }
        val best = networks
            .filter { it.bssid.lowercase() in wanted && it.ageMs < maxAgeMs && strongEnough(it.rssi) }
            .maxByOrNull { it.rssi }
            ?: return Result(false, null, "none")
        return Result(true, best.rssi, "scan", best.ageMs)
    }
}
