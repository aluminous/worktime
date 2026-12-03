package us.alumino.worktime.map

/** The connected component ([CoGraph.components] entry) that holds [node]. */
fun CoGraph.componentOf(node: Int): List<Int> = components.first { node in it }

/**
 * The map filtered to the connected component of [node] (the screen's "Show only connected"):
 * an ordinary [MapSnapshot], so the canvas, renderer, bubbles and edge budget work on it unchanged.
 *
 * Nodes keep their relative order, re-indexed 0 until k; edges, the component's solved part and
 * its communities (which never span components: [Communities.detect] runs per component) are
 * re-indexed the same way. The part keeps its solved coordinates, so the component has the shape
 * it has on the full map; [Layout.pack] of the single part then fills the canvas. The scene is
 * faded as at the full snapshot's [MapSnapshot.nowMs]. Returns this snapshot when the component is
 * the whole graph. Allocates per node and edge: call it off the main thread.
 */
fun MapSnapshot.component(node: Int): MapSnapshot {
    val g = graph
    if (g.components.size <= 1) return this
    val k = g.components.indexOfFirst { node in it }
    require(k >= 0) { "node $node is not on the map" }
    val members = g.components[k].sorted()
    // Full-graph index -> index in the component, or -1.
    val local = IntArray(g.nodes.size) { -1 }
    members.forEachIndexed { i, m -> local[m] = i }
    val nodes = members.map { g.nodes[it] }
    // The mapping is monotonic, so the edges stay in (a, b) order.
    val edges = g.edges.filter { local[it.a] >= 0 }.map { it.copy(a = local[it.a], b = local[it.b]) }
    val sub = CoGraph(nodes, edges, listOf(members.indices.toList()), g.scanCount)
    val part = solved.parts[k]?.let { p -> SolvedLayout.Part(p.members.map { local[it] }, p.xs, p.ys, p.width, p.height) }
    val layout = SolvedLayout(sub, listOf(part), solved.stress, solved.iterations)
    val communities = this.communities.filter { local[it.first()] >= 0 }.map { c -> c.map { local[it] } }
    return MapSnapshot(
        graph = sub,
        solved = layout,
        reference = Layout.pack(layout, 1.0),
        communities = communities,
        scene = MapScene.build(sub, communities, nowMs),
        sinceMs = sinceMs,
        version = version,
        grouping = grouping,
        nowMs = nowMs,
    )
}
