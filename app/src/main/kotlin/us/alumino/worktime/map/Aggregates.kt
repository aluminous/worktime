package us.alumino.worktime.map

import androidx.room.withTransaction
import us.alumino.worktime.data.AppDatabase
import us.alumino.worktime.data.NodeAgg
import us.alumino.worktime.data.PairAgg
import us.alumino.worktime.data.Sighting
import us.alumino.worktime.data.SightingRow
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * The map's long-term memory: per-BSSID and per-pair totals (bssid_node, bssid_pair)
 * that every service scan adds to, so what the map learned outlives the raw
 * sightings window. [Cooccurrence.build] turns them into the same graph it builds
 * from raw sightings.
 *
 * Sizing: rows are bounded by distinct APs (≈ 100 B each) and distinct pairs of APs
 * ever heard together (≈ 60 B each), not by time. 300 APs give at most
 * 300 · 299 / 2 ≈ 45 k pairs ≈ 3 MB in the worst case; in practice only APs of one
 * place are co-seen, so it is far less. Nodes not heard for [NODE_TTL_DAYS] go, with
 * their pairs.
 */
object Aggregates {
    const val NODE_TTL_DAYS = 365

    fun ttlStartMs(nowMs: Long = System.currentTimeMillis()) = nowMs - NODE_TTL_DAYS * 86_400_000L

    /** The filters [Cooccurrence] applies: no stale cached results, one sighting per BSSID (the strongest). */
    fun usable(sightings: List<Sighting>): List<Sighting> =
        sightings.filter { it.ageMs <= Cooccurrence.MAX_AGE_MS }
            .groupBy { it.bssid }.values.map { s -> s.maxBy { it.rssi } }

    /** Same band for [ApGroups]: equal buckets, or either unknown. */
    private fun sameBand(fa: Int, fb: Int): Boolean {
        val ba = ApGroups.band(fa)
        val bb = ApGroups.band(fb)
        return ba == 0 || bb == 0 || ba == bb
    }

    /**
     * One scan's contributions at [atMs]: a node row per usable sighting (scans = 1, or 0
     * when it was alone) and a pair row (count 1) per pair of them, a < b.
     */
    fun scan(atMs: Long, sightings: List<Sighting>): Pair<List<NodeAgg>, List<PairAgg>> {
        val s = usable(sightings).sortedBy { it.bssid }
        val counts = s.size >= 2
        val nodes = s.map {
            NodeAgg(
                bssid = it.bssid,
                ssid = it.ssid,
                scans = if (counts) 1 else 0,
                firstSeenMs = atMs,
                lastSeenMs = atMs,
                bestRssi = if (counts) it.rssi else NodeAgg.NO_RSSI,
                frequencyMhz = it.frequencyMhz,
                channelWidthMhz = it.channelWidthMhz,
            )
        }
        if (!counts) return nodes to emptyList()
        val r = DoubleArray(s.size) { Radio.distanceM(s[it].rssi) }
        val pairs = ArrayList<PairAgg>(s.size * (s.size - 1) / 2)
        for (i in s.indices) for (j in i + 1 until s.size) {
            val same = sameBand(s[i].frequencyMhz, s[j].frequencyMhz)
            pairs += PairAgg(
                a = s[i].bssid,
                b = s[j].bssid,
                count = 1,
                bound1 = r[i] + r[j],
                bound2 = Double.POSITIVE_INFINITY,
                sameBandCount = if (same) 1 else 0,
                deltaSumDb = if (same) abs(s[i].rssi - s[j].rssi).toDouble() else 0.0,
                lastSeenMs = atMs,
            )
        }
        return nodes to pairs
    }

    /** [old] plus a newer contribution [new]: what AggregateDao.upsertNode does in SQL. */
    fun merge(old: NodeAgg?, new: NodeAgg): NodeAgg = if (old == null) new else NodeAgg(
        bssid = old.bssid,
        ssid = new.ssid.ifEmpty { old.ssid },
        scans = old.scans + new.scans,
        firstSeenMs = min(old.firstSeenMs, new.firstSeenMs),
        lastSeenMs = max(old.lastSeenMs, new.lastSeenMs),
        bestRssi = max(old.bestRssi, new.bestRssi),
        frequencyMhz = if (new.frequencyMhz != 0) new.frequencyMhz else old.frequencyMhz,
        channelWidthMhz = if (new.channelWidthMhz != 0) new.channelWidthMhz else old.channelWidthMhz,
    )

    /** [old] plus one shared scan [new] (count 1): what AggregateDao.upsertPair does in SQL. */
    fun merge(old: PairAgg?, new: PairAgg): PairAgg {
        if (old == null) return new
        val x = new.bound1
        return PairAgg(
            a = old.a,
            b = old.b,
            count = old.count + 1,
            bound1 = min(old.bound1, x),
            bound2 = when {
                x < old.bound1 -> old.bound1
                x < old.bound2 -> x
                else -> old.bound2
            },
            sameBandCount = old.sameBandCount + new.sameBandCount,
            deltaSumDb = old.deltaSumDb + new.deltaSumDb,
            lastSeenMs = max(old.lastSeenMs, new.lastSeenMs),
        )
    }

    /** The aggregates that recording every scan in [rows] (in event order) would have produced. */
    fun fromRows(rows: List<SightingRow>): Pair<List<NodeAgg>, List<PairAgg>> {
        val nodes = HashMap<String, NodeAgg>()
        val pairs = HashMap<Pair<String, String>, PairAgg>()
        for (scan in rows.groupBy { it.eventId }.entries.sortedBy { it.key }.map { it.value }) {
            val sightings = scan.map {
                Sighting(it.eventId, it.bssid, it.ssid, it.rssi, it.ageMs, it.frequencyMhz, it.channelWidthMhz)
            }
            val (ns, ps) = scan(scan.first().scannedAtMs, sightings)
            for (n in ns) nodes[n.bssid] = merge(nodes[n.bssid], n)
            for (p in ps) (p.a to p.b).let { pairs[it] = merge(pairs[it], p) }
        }
        return nodes.values.sortedBy { it.bssid } to
            pairs.values.sortedWith(compareBy({ it.a }, { it.b }))
    }

    /**
     * Rebuilds both tables from the raw sightings still stored (startup backfill and the
     * map's "Rebuild map data"). Runs in one transaction so no scan lands in between.
     */
    suspend fun rebuild(db: AppDatabase): Pair<Int, Int> = db.withTransaction {
        val (nodes, pairs) = fromRows(db.sightingDao().sightingsSince(0))
        db.aggregateDao().replaceAll(nodes, pairs)
        nodes.size to pairs.size
    }
}
