package us.alumino.worktime.map

import java.util.TreeMap

/**
 * Tightly knit groups of BSSIDs within each connected component of a [CoGraph]: what the
 * map collapses into one bubble when zoomed out. Purely a rendering aid; the layout does
 * not use it.
 *
 * Louvain modularity optimisation on edge [Edge.weight], run to convergence (local moves,
 * then aggregation, repeated), followed by merging communities smaller than [MIN_SIZE]
 * into the neighbour they share the most weight with. Nodes are visited in index order
 * and ties go to the lowest community, so the result depends only on the graph.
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
        val byNode = Array(size) { ArrayList<Edge>() }
        for (e in edges) {
            byNode[e.a].add(e)
            byNode[e.b].add(e)
        }
        return components.flatMap { component(it.sorted(), byNode) }
    }

    private fun component(nodes: List<Int>, byNode: Array<ArrayList<Edge>>): List<List<Int>> {
        if (nodes.size < 2) return listOf(nodes)
        val local = HashMap<Int, Int>(nodes.size * 2).apply { nodes.forEachIndexed { i, n -> put(n, i) } }
        // adj[i][j] = A_ij; each edge is visited from both ends, so both orders are stored.
        val adj = Array(nodes.size) { HashMap<Int, Double>() }
        for ((i, n) in nodes.withIndex()) for (e in byNode[n]) {
            val j = local[if (e.a == n) e.b else e.a] ?: continue
            if (j != i) adj[i].merge(j, e.weight, Double::plus)
        }

        val membership = louvain(adj)
        val groups = membership.indices.groupBy { membership[it] }.values.map { it.toMutableList() }.toMutableList()
        mergeSmall(groups, adj)
        return groups.map { g -> g.map { nodes[it] }.sorted() }.sortedBy { it.first() }
    }

    /** Community per node of [adj] (ids are arbitrary but deterministic). */
    private fun louvain(adj: Array<HashMap<Int, Double>>): IntArray {
        var membership = IntArray(adj.size) { it }
        var graph: Array<Map<Int, Double>> = Array(adj.size) { adj[it] }
        repeat(MAX_LEVELS) {
            val comm = localMoves(graph)
            val count = (comm.maxOrNull() ?: -1) + 1
            if (count == graph.size) return membership
            membership = IntArray(membership.size) { comm[membership[it]] }
            // Aggregate: one node per community; internal weight becomes a self-loop.
            val next = Array(count) { HashMap<Int, Double>() }
            for (i in graph.indices) for ((j, w) in graph[i]) next[comm[i]].merge(comm[j], w, Double::plus)
            graph = Array(count) { next[it] }
        }
        return membership
    }

    /**
     * Phase one of Louvain: move each node to the neighbouring community with the largest
     * modularity gain until nothing moves. Returns community ids renumbered 0.. by first node.
     */
    private fun localMoves(graph: Array<Map<Int, Double>>): IntArray {
        val n = graph.size
        val k = DoubleArray(n) { graph[it].values.sum() }
        val m2 = k.sum()
        val comm = IntArray(n) { it }
        if (m2 <= 0) return comm
        val tot = k.copyOf()
        var passes = 0
        var moved = true
        while (moved && passes++ < MAX_PASSES) {
            moved = false
            for (i in 0 until n) {
                val ci = comm[i]
                val links = TreeMap<Int, Double>()
                for ((j, w) in graph[i]) if (j != i) links.merge(comm[j], w, Double::plus)
                tot[ci] -= k[i]
                // Gain of joining c, up to a constant factor: k_i,in(c) - tot(c) k_i / 2m.
                var best = ci
                var bestGain = (links[ci] ?: 0.0) - tot[ci] * k[i] / m2
                for ((c, w) in links) {
                    val gain = w - tot[c] * k[i] / m2
                    if (gain > bestGain + EPS) {
                        best = c
                        bestGain = gain
                    }
                }
                tot[best] += k[i]
                if (best != ci) {
                    comm[i] = best
                    moved = true
                }
            }
        }
        val ids = HashMap<Int, Int>()
        return IntArray(n) { ids.getOrPut(comm[it]) { ids.size } }
    }

    /**
     * Merges every community under [MIN_SIZE] into the neighbouring community it has the
     * most weight to, smallest first; one without neighbours stays as it is.
     */
    private fun mergeSmall(groups: MutableList<MutableList<Int>>, adj: Array<HashMap<Int, Double>>) {
        while (true) {
            val of = IntArray(adj.size)
            groups.forEachIndexed { gi, g -> g.forEach { of[it] = gi } }
            val candidates = groups.indices.filter { groups[it].size < MIN_SIZE }
                .sortedWith(compareBy({ groups[it].size }, { groups[it].min() }))
            var merged = false
            for (s in candidates) {
                val links = HashMap<Int, Double>()
                for (i in groups[s]) for ((j, w) in adj[i]) if (of[j] != s) links.merge(of[j], w, Double::plus)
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
