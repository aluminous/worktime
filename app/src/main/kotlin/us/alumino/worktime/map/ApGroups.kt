package us.alumino.worktime.map

import us.alumino.worktime.data.NodeAgg
import us.alumino.worktime.data.PairAgg
import us.alumino.worktime.data.SightingRow
import kotlin.math.abs

/**
 * Which BSSIDs are radios (or virtual networks) of one physical access point.
 *
 * Enterprise APs expose up to 16 BSSIDs per radio that differ only in the last hex
 * digit, and the 2.4 / 5 / 6 GHz radios of one AP usually share the rest of the
 * address. That pattern alone is no proof (neighbouring consumer routers can have
 * consecutive addresses), so a candidate pair must also behave like one box in the
 * scans: almost always heard together ([MIN_JACCARD]) and, on the same band, at about
 * the same strength ([MAX_RSSI_DELTA_DB]). The radios of one physical AP are all
 * mutually co-seen, whereas a chain of neighbouring APs is not (a–b and b–c pass, a–c
 * does not), so a group must be a clique of validated pairs: members are taken in
 * address order and each joins the first group it validates against in full, or
 * starts its own. Everything else stays a singleton.
 */
object ApGroups {
    /** Shared scans over scans that saw either BSSID. */
    const val MIN_JACCARD = 0.8
    /**
     * Median |rssi_a − rssi_b| over shared scans where both were on the same band
     * (the mean, from the aggregates).
     */
    const val MAX_RSSI_DELTA_DB = 8
    /** Fewer shared scans than this prove nothing. */
    const val MIN_SHARED = 5

    /**
     * [keyOf] maps every grouped BSSID to its group key (the lowest member BSSID);
     * BSSIDs not in it are singletons. [members] lists each group's BSSIDs, sorted.
     */
    data class Groups(val keyOf: Map<String, String>, val members: Map<String, List<String>>) {
        fun key(bssid: String): String = keyOf[bssid] ?: bssid
    }

    /** 0 = unknown, else 24 / 50 / 60 for 2.4 / 5 / 6 GHz (the ranges of Format.band). */
    fun band(frequencyMhz: Int): Int = when (frequencyMhz) {
        in 2400..2500 -> 24
        in 5150..5900 -> 50
        in 5925..7125 -> 60
        else -> 0
    }

    /** "aa:bb:cc:dd:ee:f" for a well-formed BSSID ("aa:bb:cc:dd:ee:f0"–"…:ff"), else null. */
    fun block(bssid: String): String? =
        if (bssid.length == 17 && bssid[14] == ':') bssid.dropLast(1) else null

    /** [scans] = one list of sightings per scan, at most one sighting per BSSID. */
    fun find(scans: List<List<SightingRow>>): Groups {
        // BSSID -> (scan index -> sighting), only for BSSIDs that share a block with another.
        val byBlock = HashMap<String, MutableSet<String>>()
        for (scan in scans) for (s in scan) block(s.bssid)?.let { byBlock.getOrPut(it) { HashSet() } += s.bssid }
        val candidates = byBlock.values.filter { it.size > 1 }.flatten().toHashSet()
        if (candidates.isEmpty()) return Groups(emptyMap(), emptyMap())
        val seen = HashMap<String, HashMap<Int, SightingRow>>()
        scans.forEachIndexed { i, scan ->
            for (s in scan) if (s.bssid in candidates) seen.getOrPut(s.bssid) { HashMap() }[i] = s
        }

        return cliques(byBlock.values) { x, y -> sameAp(seen.getValue(x), seen.getValue(y)) }
    }

    /**
     * The same from the long-term aggregates: Jaccard from the pair's count and the
     * nodes' scans, the mean of |Δrssi| over same-band shared scans instead of the median.
     */
    fun find(nodes: List<NodeAgg>, pairs: List<PairAgg>): Groups {
        val byBlock = HashMap<String, MutableSet<String>>()
        for (n in nodes) if (n.scans > 0) block(n.bssid)?.let { byBlock.getOrPut(it) { HashSet() } += n.bssid }
        if (byBlock.values.none { it.size > 1 }) return Groups(emptyMap(), emptyMap())
        val scans = nodes.associate { it.bssid to it.scans }
        val pairOf = pairs.filter { block(it.a) != null && block(it.a) == block(it.b) }.associateBy { it.a to it.b }
        return cliques(byBlock.values) { x, y ->
            val p = pairOf[minOf(x, y) to maxOf(x, y)]
            p != null && p.count >= MIN_SHARED &&
                p.count.toDouble() / (scans.getValue(x) + scans.getValue(y) - p.count) >= MIN_JACCARD &&
                (p.sameBandCount == 0 || p.deltaSumDb / p.sameBandCount <= MAX_RSSI_DELTA_DB)
        }
    }

    /** Greedy cliques per block in address order: join the first group every member of which agrees. */
    private fun cliques(blocks: Collection<Set<String>>, sameAp: (String, String) -> Boolean): Groups {
        val keyOf = HashMap<String, String>()
        val members = HashMap<String, List<String>>()
        for (block in blocks) {
            if (block.size < 2) continue
            val list = block.sorted()
            val ok = HashMap<Pair<String, String>, Boolean>()
            fun valid(x: String, y: String) = ok.getOrPut(x to y) { sameAp(x, y) }
            val groups = ArrayList<MutableList<String>>()
            for (b in list) {
                groups.firstOrNull { g -> g.all { valid(it, b) } }?.add(b) ?: groups.add(mutableListOf(b))
            }
            for (g in groups) if (g.size > 1) {
                for (b in g) keyOf[b] = g.first()
                members[g.first()] = g
            }
        }
        return Groups(keyOf, members)
    }

    private fun sameAp(a: Map<Int, SightingRow>, b: Map<Int, SightingRow>): Boolean {
        val shared = a.keys.filter { it in b }
        if (shared.size < MIN_SHARED) return false
        if (shared.size.toDouble() / (a.size + b.size - shared.size) < MIN_JACCARD) return false
        // Different radios of one AP may differ a lot in strength; only compare like with like.
        // An unknown band counts as the same, so data without frequencies still gets the test.
        val deltas = shared.mapNotNull { i ->
            val sa = a.getValue(i)
            val sb = b.getValue(i)
            val ba = band(sa.frequencyMhz)
            val bb = band(sb.frequencyMhz)
            if (ba == 0 || bb == 0 || ba == bb) abs(sa.rssi - sb.rssi) else null
        }
        return deltas.isEmpty() || median(deltas) <= MAX_RSSI_DELTA_DB
    }

    private fun median(xs: List<Int>): Double {
        val s = xs.sorted()
        val m = s.size / 2
        return if (s.size % 2 == 1) s[m].toDouble() else (s[m - 1] + s[m]) / 2.0
    }
}
