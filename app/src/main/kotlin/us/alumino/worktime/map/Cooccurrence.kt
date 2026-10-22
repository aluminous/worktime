package us.alumino.worktime.map

import us.alumino.worktime.data.NodeAgg
import us.alumino.worktime.data.PairAgg
import us.alumino.worktime.data.SightingRow
import kotlin.math.min

/*
 * TODO (follow-ups, not implemented; long-term per-pair aggregates are done, see Aggregates):
 * 2. Treat scans as auxiliary nodes with target distance r(rssi) to each AP they saw
 *    (sensor-network localisation). That uses RSSI as a direct constraint instead of only
 *    a pair upper bound, and repeated "same desk" scans anchor the layout.
 * 3. Collapse near-identical scans (cosine similarity of their RSSI vectors) into "places"
 *    to keep that bipartite scan/AP graph small.
 * 4. Time-decay weights, so an AP that moved drifts towards its new neighbours.
 */

/**
 * One BSSID, or one physical access point when grouping is on, on the map.
 * [bssid] is the BSSID, or the group key (lowest member) for a group of [members].
 * [scans] = number of usable scans it appeared in. [frequencyMhz] is the most common
 * non-zero frequency it reported (0 = unknown) and [channelWidthMhz] the most common
 * non-zero width at that frequency; [memberFrequencies] is the same per member.
 * [ssid] is the most recent non-empty SSID, [ssids] all of them, most recent first.
 * [firstSeenMs] / [lastSeenMs] bound when it was heard (0 = unknown).
 *
 * Built from aggregates, [frequencyMhz] / [channelWidthMhz] are the most recent
 * non-zero values instead, per member; a group's is its members' most common.
 */
data class Node(
    val bssid: String,
    val ssid: String,
    val scans: Int,
    val bestRssi: Int,
    val frequencyMhz: Int = 0,
    val channelWidthMhz: Int = 0,
    val members: List<String> = listOf(bssid),
    val ssids: List<String> = listOfNotNull(ssid.ifEmpty { null }),
    val memberFrequencies: List<Int> = listOf(frequencyMhz),
    val firstSeenMs: Long = 0,
    val lastSeenMs: Long = 0,
) {
    val grouped: Boolean get() = members.size > 1

    /** "dd:69:ed" for one BSSID, "dd:69:e* ·4" for a group of four. */
    val shortLabel: String
        get() = if (grouped) "${bssid.takeLast(8).dropLast(1)}* ·${members.size}" else bssid.takeLast(8)
}

/**
 * Two BSSIDs seen together in [count] scans. [distance] is the target distance in
 * metres; [weight] in (0, 1] is how much we trust that the pair shares an area.
 */
data class Edge(
    val a: Int,
    val b: Int,
    val count: Int,
    val jaccard: Double,
    val distance: Double,
    val weight: Double,
)

/**
 * Co-occurrence graph. [components] are lists of node indices, largest first;
 * nodes without edges are singleton components at the end.
 */
data class CoGraph(
    val nodes: List<Node>,
    val edges: List<Edge>,
    val components: List<List<Int>>,
    /** Scans that survived the filters (the "n scans" on the map screen). */
    val scanCount: Int,
)

/**
 * Deduces which BSSIDs are near each other from scans that saw them together.
 *
 * A scan at an unknown phone position p that hears a at r_a and b at r_b metres gives
 * d(a, b) ≤ r_a + r_b (triangle inequality). Every shared scan adds one such upper bound;
 * we keep the second smallest, which is robust to a single spurious strong reading.
 */
object Cooccurrence {
    /** Older cached results may have been heard somewhere else. */
    const val MAX_AGE_MS = 30_000L
    const val MIN_SCANS = 2
    const val MIN_COUNT = 2
    /** Shared scans after which a pair's confidence stops growing with count. */
    const val CONFIDENT_COUNT = 5

    private class NodeAcc(val bssid: String) {
        var scans = 0
        var bestRssi = Int.MIN_VALUE
        var firstMs = Long.MAX_VALUE
        var lastMs = Long.MIN_VALUE
        /** SSID -> when it was last seen. */
        val ssids = HashMap<String, Long>()
        /** (frequency, width) -> count, non-zero frequencies only. */
        val bands = HashMap<Pair<Int, Int>, Int>()
        /** Member BSSID -> its own (frequency, width) counts. */
        val members = HashMap<String, HashMap<Pair<Int, Int>, Int>>()

        fun ssidsByRecency(): List<String> =
            ssids.entries.sortedWith(compareByDescending<Map.Entry<String, Long>> { it.value }.thenBy { it.key })
                .map { it.key }
    }

    /** Most common frequency, then its most common non-zero width; ties go to the lower value. */
    private fun band(bands: Map<Pair<Int, Int>, Int>): Pair<Int, Int> {
        val freq = bands.entries.groupBy({ it.key.first }, { it.value })
            .mapValues { it.value.sum() }
            .entries.sortedBy { it.key }.maxByOrNull { it.value }?.key ?: return 0 to 0
        val width = bands.entries.filter { it.key.first == freq && it.key.second != 0 }
            .sortedBy { it.key.second }.maxByOrNull { it.value }?.key?.second ?: 0
        return freq to width
    }

    private class PairAcc {
        var count = 0
        var min1 = Double.POSITIVE_INFINITY
        var min2 = Double.POSITIVE_INFINITY

        fun add(bound: Double) {
            count++
            if (bound < min1) {
                min2 = min1
                min1 = bound
            } else if (bound < min2) {
                min2 = bound
            }
        }
    }

    /**
     * With [grouping], radios of one physical AP ([ApGroups]) become one node: each
     * scan's sightings are remapped to their group key before anything is counted, so a
     * scan that heard three radios of an AP counts it once, at the best of their RSSIs.
     */
    fun build(rows: List<SightingRow>, grouping: Boolean = false): CoGraph {
        // 1. Scans, without stale entries; a lone network says nothing about pairs.
        val raw = rows.asSequence()
            .filter { it.ageMs <= MAX_AGE_MS }
            .groupBy { it.eventId }
            .values
            .map { scan -> scan.distinctBy { it.bssid } }
            .filter { it.size >= 2 }
        val groups = if (grouping) ApGroups.find(raw) else null
        // (collapsed scan, its raw sightings): one sighting per node, at its best RSSI.
        val scans = raw.map { scan ->
            if (groups == null || groups.keyOf.isEmpty()) scan to scan
            else scan.groupBy { groups.key(it.bssid) }
                .map { (key, ss) -> ss.maxBy { it.rssi }.copy(bssid = key) } to scan
        }.filter { it.first.size >= 2 }

        // 2. Node stats.
        val acc = HashMap<String, NodeAcc>()
        for ((scan, sightings) in scans) {
            for (s in scan) {
                val n = acc.getOrPut(s.bssid) { NodeAcc(s.bssid) }
                n.scans++
                if (s.rssi > n.bestRssi) n.bestRssi = s.rssi
            }
            for (s in sightings) {
                val n = acc.getValue(groups?.key(s.bssid) ?: s.bssid)
                val member = n.members.getOrPut(s.bssid) { HashMap() }
                if (s.frequencyMhz != 0) {
                    val band = s.frequencyMhz to s.channelWidthMhz
                    n.bands.merge(band, 1, Int::plus)
                    member.merge(band, 1, Int::plus)
                }
                if (s.ssid.isNotEmpty()) n.ssids.merge(s.ssid, s.scannedAtMs, ::maxOf)
                n.firstMs = min(n.firstMs, s.scannedAtMs)
                n.lastMs = maxOf(n.lastMs, s.scannedAtMs)
            }
        }
        // Sorted by BSSID so the node order (and hence the layout) does not depend on row order.
        val nodes = acc.values.filter { it.scans >= MIN_SCANS }.sortedBy { it.bssid }
            .map { a ->
                val (f, w) = band(a.bands)
                val members = a.members.keys.sorted()
                val ssids = a.ssidsByRecency()
                Node(
                    bssid = a.bssid,
                    ssid = ssids.firstOrNull().orEmpty(),
                    scans = a.scans,
                    bestRssi = a.bestRssi,
                    frequencyMhz = f,
                    channelWidthMhz = w,
                    members = members,
                    ssids = ssids,
                    memberFrequencies = members.map { band(a.members.getValue(it)).first },
                    firstSeenMs = a.firstMs,
                    lastSeenMs = a.lastMs,
                )
            }
        val index = HashMap<String, Int>(nodes.size * 2).apply {
            nodes.forEachIndexed { i, n -> put(n.bssid, i) }
        }

        // 3. Pair stats, keyed by a * N + b with a < b.
        val n = nodes.size.toLong()
        val pairs = HashMap<Long, PairAcc>()
        for ((scan, _) in scans) {
            val seen = scan.mapNotNull { s -> index[s.bssid]?.let { it to Radio.distanceM(s.rssi) } }
            for (x in seen.indices) for (y in x + 1 until seen.size) {
                val (i, ri) = seen[x]
                val (j, rj) = seen[y]
                val key = min(i, j) * n + maxOf(i, j)
                pairs.getOrPut(key) { PairAcc() }.add(ri + rj)
            }
        }

        // 4. Edges.
        val edges = edges(nodes, pairs.map { (key, p) -> Triple((key / n).toInt(), (key % n).toInt(), p.count to p.min2) })

        return CoGraph(nodes, edges, components(nodes.size, edges), scans.size)
    }

    /**
     * The same graph from the long-term aggregates (map.Aggregates): [pairs] need only
     * hold pairs with count ≥ [MIN_COUNT]; [scanCount] is passed through for the summary.
     *
     * With [grouping], groups come from [ApGroups.find] on the aggregates and their
     * totals are approximated from the members' (a scan's per-AP stats are no longer at
     * hand): a group's scans is its members' maximum, a pair of nodes' count the maximum
     * over member pairs and its bound the minimum of their 2nd smallest bounds (never
     * below the bound of the collapsed scans, so it stays a valid upper bound).
     */
    fun build(nodes: List<NodeAgg>, pairs: List<PairAgg>, grouping: Boolean = false, scanCount: Int = 0): CoGraph {
        val groups = if (grouping) ApGroups.find(nodes, pairs) else null
        val byKey = nodes.filter { it.scans > 0 }.groupBy { groups?.key(it.bssid) ?: it.bssid }
        val graphNodes = byKey.entries
            .map { (key, ms) ->
                val members = ms.sortedBy { it.bssid }
                // Most common member frequency, weighted by scans; ties go to the lower one.
                val freq = members.filter { it.frequencyMhz != 0 }
                    .groupBy { it.frequencyMhz }.mapValues { e -> e.value.sumOf { it.scans } }
                    .entries.sortedBy { it.key }.maxByOrNull { it.value }?.key ?: 0
                val width = members.filter { it.frequencyMhz == freq && it.channelWidthMhz != 0 }
                    .maxByOrNull { it.scans }?.channelWidthMhz ?: 0
                val ssids = members.filter { it.ssid.isNotEmpty() }
                    .sortedWith(compareByDescending<NodeAgg> { it.lastSeenMs }.thenBy { it.ssid })
                    .map { it.ssid }.distinct()
                Node(
                    bssid = key,
                    ssid = ssids.firstOrNull().orEmpty(),
                    scans = members.maxOf { it.scans },
                    bestRssi = members.maxOf { it.bestRssi },
                    frequencyMhz = freq,
                    channelWidthMhz = width,
                    members = members.map { it.bssid },
                    ssids = ssids,
                    memberFrequencies = members.map { it.frequencyMhz },
                    firstSeenMs = members.minOf { it.firstSeenMs },
                    lastSeenMs = members.maxOf { it.lastSeenMs },
                )
            }
            .filter { it.scans >= MIN_SCANS }
            .sortedBy { it.bssid }
        val index = HashMap<String, Int>(graphNodes.size * 2).apply {
            graphNodes.forEachIndexed { i, nd -> put(nd.bssid, i) }
        }
        val n = graphNodes.size.toLong()
        // a * N + b -> (count, bound), merged over member pairs.
        val merged = HashMap<Long, Pair<Int, Double>>()
        for (p in pairs) {
            if (p.count < MIN_COUNT) continue
            val i = index[groups?.key(p.a) ?: p.a] ?: continue
            val j = index[groups?.key(p.b) ?: p.b] ?: continue
            if (i == j) continue
            val key = min(i, j) * n + maxOf(i, j)
            merged[key] = merged[key]?.let { (c, b) -> maxOf(c, p.count) to min(b, p.bound2) } ?: (p.count to p.bound2)
        }
        val edges = edges(graphNodes, merged.map { (key, v) -> Triple((key / n).toInt(), (key % n).toInt(), v) })
        return CoGraph(graphNodes, edges, components(graphNodes.size, edges), scanCount)
    }

    /** Edges from (a, b, (count, 2nd smallest bound)) with a < b, sorted. */
    private fun edges(nodes: List<Node>, pairs: List<Triple<Int, Int, Pair<Int, Double>>>): List<Edge> =
        pairs.asSequence()
            .filter { it.third.first >= MIN_COUNT }
            .map { (a, b, p) ->
                val (count, bound2) = p
                val jaccard = count.toDouble() / (nodes[a].scans + nodes[b].scans - count)
                Edge(
                    a = a,
                    b = b,
                    count = count,
                    jaccard = jaccard,
                    // The bound is an upper bound by construction; a pair that is (almost)
                    // always heard together is likely much closer than it, so tighten it.
                    distance = bound2 * (1 - 0.5 * jaccard),
                    weight = jaccard * min(1.0, count.toDouble() / CONFIDENT_COUNT),
                )
            }
            .sortedWith(compareBy({ it.a }, { it.b }))
            .toList()

    /** Union–find over [edges]; largest component first, ties by smallest node index. */
    private fun components(size: Int, edges: List<Edge>): List<List<Int>> {
        val parent = IntArray(size) { it }
        fun find(x: Int): Int {
            var r = x
            while (parent[r] != r) r = parent[r]
            var c = x
            while (parent[c] != r) {
                val next = parent[c]
                parent[c] = r
                c = next
            }
            return r
        }
        for (e in edges) {
            val ra = find(e.a)
            val rb = find(e.b)
            if (ra != rb) parent[maxOf(ra, rb)] = min(ra, rb)
        }
        return (0 until size).groupBy(::find).values
            .sortedWith(compareByDescending<List<Int>> { it.size }.thenBy { it.first() })
    }
}
