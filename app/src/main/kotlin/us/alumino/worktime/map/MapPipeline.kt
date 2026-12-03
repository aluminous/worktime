package us.alumino.worktime.map

import us.alumino.worktime.data.MapVersion

/**
 * What the map screen draws: the graph, its solved layout and its communities, built
 * off the main thread by [MapPipeline] and kept by [MapStore]. Immutable, so the screen
 * can draw one snapshot while the next is being built.
 *
 * [solved] holds the per-component layouts, aligned to the snapshot before this one; the
 * screen packs them to its canvas shape. [reference] is the same packed at aspect 1:
 * what [LayoutStore] keeps and what the next refresh aligns to. [sinceMs] is the earliest
 * first sighting in the aggregates (the map's horizon). [version] and [grouping] are what
 * it was built from, for [MapStore]'s staleness check. [scene] is what drawing needs in flat
 * arrays ([MapScene]), its recency fading computed as at [nowMs] (kept so a sub-snapshot,
 * [component], fades the same).
 */
class MapSnapshot(
    val graph: CoGraph,
    val solved: SolvedLayout,
    val reference: MapLayout,
    val communities: List<List<Int>>,
    val scene: MapScene,
    val sinceMs: Long?,
    val version: MapVersion,
    val grouping: Boolean,
    val nowMs: Long,
) {
    private val index = HashMap<String, Int>(graph.nodes.size * 2).apply {
        graph.nodes.forEachIndexed { i, n -> put(n.bssid, i) }
    }

    /** Member BSSID (each member of a group too) -> its node. */
    private val memberIndex = HashMap<String, Int>(graph.nodes.size * 2).apply {
        graph.nodes.forEachIndexed { i, n -> n.members.forEach { put(it, i) } }
    }

    /** Index of the node whose [Node.bssid] (or group key) is [bssid], if it is on the map. */
    fun indexOf(bssid: String): Int? = index[bssid]

    /** Index of the node that [bssid] is (or is a member of), if it is on the map. */
    fun nodeOf(bssid: String): Int? = memberIndex[bssid]

    /** [reference] positions by BSSID: what [Layout.align] fits the next solve to. */
    fun positions(): Map<String, Pair<Float, Float>> =
        graph.nodes.indices.associate { graph.nodes[it].bssid to (reference.x(it) to reference.y(it)) }
}

/** What a refresh reads from the database: the pairs over their nodes, the "n scans" count, and the data version. */
class MapInput(val pairs: PairTable, val scanCount: Int, val sinceMs: Long?, val version: MapVersion)

/**
 * The map's computation, from aggregates to a [MapSnapshot]: pure, deterministic (the
 * result depends only on the arguments, not on thread scheduling) and JVM-testable.
 * [MapStore] runs it in the background; MapBenchmark times it.
 */
object MapPipeline {
    /**
     * [stored] are the warm-start positions ([LayoutStore]; empty for a cold layout from
     * MDS). Each component is then turned to match [previous] (the snapshot on screen), or
     * [stored] without one, so a recompute does not come out rotated or mirrored.
     * [nowMs] is the time the recency fading is computed for. Laps [timer] once per stage:
     * graph, solve, align, pack, communities, scene.
     */
    fun run(
        input: MapInput,
        grouping: Boolean,
        stored: Map<String, Point>,
        previous: MapSnapshot?,
        timer: StageTimer = StageTimer(),
        nowMs: Long = System.currentTimeMillis(),
    ): MapSnapshot {
        val sinceMs = input.sinceMs
        val version = input.version
        // Last use of [input]: from here on its pair table can be collected (the caller does not keep it).
        val graph = Cooccurrence.build(input.pairs, grouping, input.scanCount)
        timer.lap("graph")
        val solved = Layout.solve(graph, stored)
        timer.lap("solve")
        val target = previous?.positions() ?: stored.mapValues { (_, p) -> p.x.toFloat() to p.y.toFloat() }
        val aligned = Layout.align(target, solved)
        timer.lap("align")
        // Stored positions only matter within a component, so any packing will do.
        val reference = Layout.pack(aligned, 1.0)
        timer.lap("pack")
        val communities = Communities.detect(graph)
        timer.lap("communities")
        val scene = MapScene.build(graph, communities, nowMs)
        timer.lap("scene")
        return MapSnapshot(graph, aligned, reference, communities, scene, sinceMs, version, grouping, nowMs)
    }
}
