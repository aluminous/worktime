package us.alumino.worktime.map

import us.alumino.worktime.data.NodeAgg
import us.alumino.worktime.data.PairAgg

/**
 * The pair aggregates the map uses (count ≥ [Cooccurrence.MIN_COUNT]) in compact form:
 * per pair the indices of its two BSSIDs in [nodes], its count and its second smallest
 * bound, about 20 B instead of about 200 B for a [PairAgg] with its two strings. A year
 * of pairs (≈ 0.7 M) is what made the map run out of the phone's heap.
 *
 * Built chunk by chunk ([Builder.add], e.g. from keyset-paged queries) so the full
 * [PairAgg] list never exists at once. Pairs of BSSIDs in one address block also keep
 * their rows in [sameBlock]: [ApGroups] needs their RSSI deltas, and there are few.
 * Pairs naming a BSSID that is not in [nodes] are dropped (a scan that landed between
 * reading the nodes and the pairs; the next refresh sees both).
 */
class PairTable private constructor(
    val nodes: List<NodeAgg>,
    val size: Int,
    private val a: IntArray,
    private val b: IntArray,
    private val counts: IntArray,
    private val bounds: DoubleArray,
    val sameBlock: List<PairAgg>,
) {
    /** Index into [nodes] of pair [k]'s first BSSID (the lower one). */
    fun a(k: Int) = a[k]
    fun b(k: Int) = b[k]
    fun count(k: Int) = counts[k]
    /** [PairAgg.bound2] of pair [k]. */
    fun bound2(k: Int) = bounds[k]

    class Builder(private val nodes: List<NodeAgg>) {
        private val index = HashMap<String, Int>(nodes.size * 2).apply { nodes.forEachIndexed { i, n -> put(n.bssid, i) } }
        private var size = 0
        private var a = IntArray(1024)
        private var b = IntArray(1024)
        private var counts = IntArray(1024)
        private var bounds = DoubleArray(1024)
        private val sameBlock = ArrayList<PairAgg>()

        fun add(chunk: List<PairAgg>) {
            for (p in chunk) {
                if (p.count < Cooccurrence.MIN_COUNT) continue
                val i = index[p.a] ?: continue
                val j = index[p.b] ?: continue
                if (size == a.size) {
                    a = a.copyOf(2 * size)
                    b = b.copyOf(2 * size)
                    counts = counts.copyOf(2 * size)
                    bounds = bounds.copyOf(2 * size)
                }
                a[size] = i
                b[size] = j
                counts[size] = p.count
                bounds[size] = p.bound2
                size++
                if (ApGroups.block(p.a)?.let { it == ApGroups.block(p.b) } == true) sameBlock += p
            }
        }

        /** Trimmed to size: the doubling may have left up to half of each column unused. */
        fun build() = PairTable(nodes, size, a.copyOf(size), b.copyOf(size), counts.copyOf(size), bounds.copyOf(size), sameBlock)
    }

    companion object {
        fun of(nodes: List<NodeAgg>, pairs: List<PairAgg>): PairTable = Builder(nodes).apply { add(pairs) }.build()
    }
}
