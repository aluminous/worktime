package us.alumino.worktime.map

import java.util.stream.IntStream

/**
 * Tightly knit groups of BSSIDs within each connected component of a [CoGraph]: what the
 * map collapses into one bubble when zoomed out. Purely a rendering aid; the layout does
 * not use it.
 *
 * Louvain modularity optimisation on edge [Edge.weight], run to convergence (local moves,
 * then aggregation, repeated), followed by merging communities smaller than [MIN_SIZE]
 * into the neighbour they share the most weight with. Nodes are visited in index order,
 * neighbours in ascending order and ties go to the lowest community, so the result
 * depends only on the graph. Components are independent and run in parallel.
 *
 * Graphs are weighted adjacency in CSR form ([Csr]) on primitive arrays: the boxed
 * per-node maps this replaces held ~90 MB for a year of pairs.
 */
object Communities {
    /** Smaller communities are merged into a neighbour: a bubble of one or two nodes hides almost nothing. */
    const val MIN_SIZE = 3

    private const val MAX_LEVELS = 16
    private const val MAX_PASSES = 64
    /** Gains below this are rounding noise; requiring it keeps the local moves from cycling. */
    private const val EPS = 1e-12

    /** Communities covering every node, each sorted; grouped by component in [CoGraph.components] order. */
    fun detect(g: CoGraph): List<List<Int>> = detect(g.nodes.size, g.edges, g.components)

    fun detect(size: Int, edges: List<Edge>, components: List<List<Int>>): List<List<Int>> {
        // Edges at each node (indices into [edges]), in edge order.
        val start = IntArray(size + 1)
        for (e in edges) {
            start[e.a + 1]++
            start[e.b + 1]++
        }
        for (i in 0 until size) start[i + 1] += start[i]
        val at = IntArray(start[size])
        val next = start.copyOf()
        edges.forEachIndexed { k, e ->
            at[next[e.a]++] = k
            at[next[e.b]++] = k
        }
        val local = IntArray(size)
        val result = arrayOfNulls<List<List<Int>>>(components.size)
        IntStream.range(0, components.size).parallel().forEach { c ->
            val nodes = components[c].sorted()
            result[c] = if (nodes.size < 2) listOf(nodes) else {
                // Components are disjoint, so the shared [local] is written once per node.
                nodes.forEachIndexed { i, n -> local[n] = i }
                val adj = Csr.Builder(nodes.size)
                for (n in nodes) {
                    for (s in start[n] until start[n + 1]) {
                        val e = edges[at[s]]
                        val other = if (e.a == n) e.b else e.a
                        if (other != n) adj.add(local[other], e.weight)
                    }
                    adj.next()
                }
                component(nodes, adj.build())
            }
        }
        return result.flatMap { it!! }
    }

    /**
     * Symmetric weighted graph: node i's neighbours are [to] at [start] (i) until
     * [start] (i + 1), ascending, each once (a self-loop is the entry with i itself).
     */
    private class Csr(val n: Int, val start: IntArray, val to: IntArray, val w: DoubleArray) {
        /**
         * Node by node: [add] a node's entries (neighbour, weight) in any order, with
         * repeats, then [next]; repeats are summed and neighbours sorted.
         */
        class Builder(private val n: Int) {
            private val start = IntArray(n + 1)
            private var to = IntArray(16)
            private var w = DoubleArray(16)
            private val sum = DoubleArray(n)
            private val seen = BooleanArray(n)
            private val touched = IntArray(n)
            private var t = 0
            private var node = 0
            private var size = 0

            fun add(j: Int, weight: Double) {
                if (!seen[j]) {
                    seen[j] = true
                    sum[j] = 0.0
                    touched[t++] = j
                }
                sum[j] += weight
            }

            fun next() {
                touched.sort(0, t)
                if (size + t > to.size) {
                    val cap = maxOf(2 * to.size, size + t)
                    to = to.copyOf(cap)
                    w = w.copyOf(cap)
                }
                for (k in 0 until t) {
                    val j = touched[k]
                    to[size] = j
                    w[size] = sum[j]
                    size++
                    seen[j] = false
                }
                t = 0
                start[++node] = size
            }

            fun build(): Csr {
                check(node == n)
                return Csr(n, start, to, w)
            }
        }
    }

    private fun component(nodes: List<Int>, adj: Csr): List<List<Int>> {
        val membership = louvain(adj)
        val groups = membership.indices.groupBy { membership[it] }.values.map { it.toMutableList() }.toMutableList()
        mergeSmall(groups, adj)
        return groups.map { g -> g.map { nodes[it] }.sorted() }.sortedBy { it.first() }
    }

    /** Community per node of [adj] (ids are arbitrary but deterministic). */
    private fun louvain(adj: Csr): IntArray {
        var membership = IntArray(adj.n) { it }
        var graph = adj
        repeat(MAX_LEVELS) {
            val comm = localMoves(graph)
            val count = (comm.maxOrNull() ?: -1) + 1
            if (count == graph.n) return membership
            membership = IntArray(membership.size) { comm[membership[it]] }
            // Aggregate: one node per community; internal weight becomes a self-loop.
            // Bucket the old nodes by community so each new node's entries come together.
            val g = graph
            val first = IntArray(count + 1)
            for (i in 0 until g.n) first[comm[i] + 1]++
            for (c in 0 until count) first[c + 1] += first[c]
            val byComm = IntArray(g.n)
            val fill = first.copyOf()
            for (i in 0 until g.n) byComm[fill[comm[i]]++] = i
            val next = Csr.Builder(count)
            for (c in 0 until count) {
                for (k in first[c] until first[c + 1]) {
                    val i = byComm[k]
                    for (e in g.start[i] until g.start[i + 1]) next.add(comm[g.to[e]], g.w[e])
                }
                next.next()
            }
            graph = next.build()
        }
        return membership
    }

    /**
     * Phase one of Louvain: move each node to the neighbouring community with the largest
     * modularity gain until nothing moves. Returns community ids renumbered 0.. by first node.
     */
    private fun localMoves(g: Csr): IntArray {
        val n = g.n
        val k = DoubleArray(n)
        for (i in 0 until n) for (e in g.start[i] until g.start[i + 1]) k[i] += g.w[e]
        val m2 = k.sum()
        val comm = IntArray(n) { it }
        if (m2 <= 0) return comm
        val tot = k.copyOf()
        // Weight from the current node to each neighbouring community (valid where [linked]).
        val links = DoubleArray(n)
        val linked = BooleanArray(n)
        val touched = IntArray(n)
        var passes = 0
        var moved = true
        while (moved && passes++ < MAX_PASSES) {
            moved = false
            for (i in 0 until n) {
                val ci = comm[i]
                var t = 0
                for (e in g.start[i] until g.start[i + 1]) {
                    val j = g.to[e]
                    if (j == i) continue
                    val c = comm[j]
                    if (!linked[c]) {
                        linked[c] = true
                        links[c] = 0.0
                        touched[t++] = c
                    }
                    links[c] += g.w[e]
                }
                touched.sort(0, t)
                tot[ci] -= k[i]
                // Gain of joining c, up to a constant factor: k_i,in(c) - tot(c) k_i / 2m.
                var best = ci
                var bestGain = (if (linked[ci]) links[ci] else 0.0) - tot[ci] * k[i] / m2
                for (x in 0 until t) {
                    val c = touched[x]
                    val gain = links[c] - tot[c] * k[i] / m2
                    if (gain > bestGain + EPS) {
                        best = c
                        bestGain = gain
                    }
                    linked[c] = false
                }
                tot[best] += k[i]
                if (best != ci) {
                    comm[i] = best
                    moved = true
                }
            }
        }
        val ids = IntArray(n) { -1 }
        var next = 0
        return IntArray(n) { i ->
            if (ids[comm[i]] < 0) ids[comm[i]] = next++
            ids[comm[i]]
        }
    }

    /**
     * Merges every community under [MIN_SIZE] into the neighbouring community it has the
     * most weight to, smallest first; one without neighbours stays as it is.
     */
    private fun mergeSmall(groups: MutableList<MutableList<Int>>, adj: Csr) {
        while (true) {
            val of = IntArray(adj.n)
            groups.forEachIndexed { gi, g -> g.forEach { of[it] = gi } }
            val candidates = groups.indices.filter { groups[it].size < MIN_SIZE }
                .sortedWith(compareBy({ groups[it].size }, { groups[it].min() }))
            var merged = false
            for (s in candidates) {
                val links = HashMap<Int, Double>()
                for (i in groups[s]) for (e in adj.start[i] until adj.start[i + 1]) {
                    val j = adj.to[e]
                    if (of[j] != s) links.merge(of[j], adj.w[e], Double::plus)
                }
                val target = links.entries
                    .sortedBy { groups[it.key].min() }
                    .maxByOrNull { it.value }?.key ?: continue
                groups[target].addAll(groups[s])
                groups.removeAt(s)
                merged = true
                break
            }
            if (!merged) return
        }
    }
}
