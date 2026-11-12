package us.alumino.worktime.map

/**
 * What drawing a [MapSnapshot] needs, in flat primitive arrays, built once per snapshot by
 * [MapPipeline] off the main thread so that a frame does no lookups by BSSID, no boxing and no
 * per-edge work beyond the edges it draws (see [EdgeLod]).
 *
 * - Nodes: [nodeFade] (recency, [fade]) and [communityOf].
 * - Communities ([MapSnapshot.communities]) as CSR: members of c are [communityNodes]
 *   [communityStart] c until [communityStart] c + 1; [communityFade] is the freshest member's fade.
 * - Groups: one per community with internal edges ([groupA] == [groupB]) and one per pair of
 *   communities with edges between them ([groupA] < [groupB], a "bundle").
 * - Edges, **in group order** (not [CoGraph.edges] order): group g's are [groupStart] g until
 *   [groupStart] g + 1, sorted by level (then graph edge index), with endpoints [edgeA] / [edgeB],
 *   [edgeAlpha] (from the weight, times the fainter end's fade) and [edgeLevel] ([EdgeLod.levels]).
 *   A group's level histogram is its runs [runStart] g until [runStart] g + 1 ([runLevel]; [runEnd],
 *   the end of the run), so a frame counts a fully visible group without touching its edges and
 *   draws its strongest levels without scanning the rest.
 * - Bundles drawn into bubbles. Both sides collapsed: one line at [bundleAlpha] (the strongest
 *   member edge's alpha) and the group's lowest level, standing for [bundleEdges] edges. One side
 *   collapsed: one line per distinct node of the other side s (0: [groupA], 1: [groupB]),
 *   [sideNode] [sideStart] 2g + s until [sideStart] 2g + s + 1, at its strongest edge's [sideAlpha]
 *   and lowest [sideLevel], standing for its [sideEdges] edges into the bubble. A bundled line takes
 *   the lowest level of the edges it stands for, so it is drawn whenever one of them would be; its
 *   width shows how many it stands for ([EdgeLod.widthClass]), its alpha how strong the best is.
 */
class MapScene private constructor(
    val nodeFade: FloatArray,
    val communityOf: IntArray,
    val communityStart: IntArray,
    val communityNodes: IntArray,
    val communityFade: FloatArray,
    val groupA: IntArray,
    val groupB: IntArray,
    val groupStart: IntArray,
    val edgeA: IntArray,
    val edgeB: IntArray,
    val edgeAlpha: FloatArray,
    val edgeLevel: IntArray,
    val runStart: IntArray,
    val runLevel: IntArray,
    val runEnd: IntArray,
    val bundleAlpha: FloatArray,
    val sideStart: IntArray,
    val sideNode: IntArray,
    val sideAlpha: FloatArray,
    val sideLevel: IntArray,
    val sideEdges: IntArray,
    /** Group of each community's internal edges, or -1. */
    private val internalGroup: IntArray,
) {
    val nodeCount: Int get() = nodeFade.size
    val edgeCount: Int get() = edgeA.size
    val communityCount: Int get() = communityFade.size
    val groupCount: Int get() = groupA.size
    /** Highest edge level + 1. */
    val levelCount: Int = edgeLevel.maxOrNull()?.plus(1) ?: 0

    fun communitySize(c: Int): Int = communityStart[c + 1] - communityStart[c]

    /** Edges in group [g]: for a bundle, how many its bubble-to-bubble line stands for. */
    fun bundleEdges(g: Int): Int = groupStart[g + 1] - groupStart[g]

    /** Edges with both ends in community [c]. */
    fun internalEdges(c: Int): Int = internalGroup[c].let { if (it < 0) 0 else groupStart[it + 1] - groupStart[it] }

    companion object {
        /*
         * Recency fading: places not visited lately recede but stay readable (the map keeps
         * them for a year). Fully opaque within FADE_START_DAYS, linear down to FADE_MIN_ALPHA
         * at FADE_END_DAYS, flat after that.
         */
        private const val FADE_START_DAYS = 2f
        private const val FADE_END_DAYS = 30f
        private const val FADE_MIN_ALPHA = 0.4f

        /** Alpha for a node last heard at [lastSeenMs] (0 = unknown, drawn as fresh) at [nowMs]. */
        fun fade(lastSeenMs: Long, nowMs: Long): Float {
            if (lastSeenMs <= 0) return 1f
            val days = (nowMs - lastSeenMs) / 86_400_000f
            val t = ((days - FADE_START_DAYS) / (FADE_END_DAYS - FADE_START_DAYS)).coerceIn(0f, 1f)
            return 1f - t * (1f - FADE_MIN_ALPHA)
        }

        /** An edge's alpha from its [Edge.weight], before fading: faint for weak evidence, never invisible. */
        fun weightAlpha(weight: Double): Float = (0.15f + 0.6f * weight.toFloat()).coerceAtMost(1f)

        /** The scene of [graph] with [communities] (each sorted, covering every node), faded as at [nowMs]. */
        fun build(graph: CoGraph, communities: List<List<Int>>, nowMs: Long): MapScene {
            val n = graph.nodes.size
            val m = graph.edges.size
            val fade = FloatArray(n) { fade(graph.nodes[it].lastSeenMs, nowMs) }
            val communityOf = IntArray(n)
            val cCount = communities.size
            val cStart = IntArray(cCount + 1)
            for ((c, members) in communities.withIndex()) cStart[c + 1] = cStart[c] + members.size
            val cNodes = IntArray(cStart[cCount])
            val cFade = FloatArray(cCount)
            for ((c, members) in communities.withIndex()) {
                for ((k, i) in members.withIndex()) {
                    cNodes[cStart[c] + k] = i
                    communityOf[i] = c
                    cFade[c] = maxOf(cFade[c], fade[i])
                }
            }

            val a = IntArray(m)
            val b = IntArray(m)
            val weight = DoubleArray(m)
            val distance = DoubleArray(m)
            val alpha = FloatArray(m)
            for ((e, edge) in graph.edges.withIndex()) {
                a[e] = edge.a
                b[e] = edge.b
                weight[e] = edge.weight
                distance[e] = edge.distance
                alpha[e] = weightAlpha(edge.weight) * minOf(fade[edge.a], fade[edge.b])
            }
            val level = EdgeLod.levels(n, a, b, weight, distance)

            // Groups: internal ones in community order, then bundles by (lower, upper) community.
            val internalGroup = IntArray(cCount) { -1 }
            val pairKeys = HashMap<Long, Int>()
            for (e in 0 until m) {
                val ca = communityOf[a[e]]
                val cb = communityOf[b[e]]
                if (ca == cb) internalGroup[ca] = 0 else pairKeys[minOf(ca, cb).toLong() * cCount + maxOf(ca, cb)] = 0
            }
            var groups = 0
            for (c in 0 until cCount) if (internalGroup[c] == 0) internalGroup[c] = groups++
            val internalGroups = groups
            val sortedPairs = pairKeys.keys.toLongArray().apply { sort() }
            for (key in sortedPairs) pairKeys[key] = groups++
            val groupA = IntArray(groups)
            val groupB = IntArray(groups)
            for (c in 0 until cCount) if (internalGroup[c] >= 0) {
                groupA[internalGroup[c]] = c
                groupB[internalGroup[c]] = c
            }
            for ((k, key) in sortedPairs.withIndex()) {
                groupA[internalGroups + k] = (key / cCount).toInt()
                groupB[internalGroups + k] = (key % cCount).toInt()
            }
            val groupOf = IntArray(m) { e ->
                val ca = communityOf[a[e]]
                val cb = communityOf[b[e]]
                if (ca == cb) internalGroup[ca] else pairKeys.getValue(minOf(ca, cb).toLong() * cCount + maxOf(ca, cb))
            }

            // Edges by group (counting sort), each group by (level, edge): the scene's edge order.
            val gStart = IntArray(groups + 1)
            for (e in 0 until m) gStart[groupOf[e] + 1]++
            for (g in 0 until groups) gStart[g + 1] += gStart[g]
            val keys = LongArray(m)
            val fill = gStart.copyOf()
            for (e in 0 until m) keys[fill[groupOf[e]]++] = (level[e].toLong() shl 32) or e.toLong()
            for (g in 0 until groups) keys.sort(gStart[g], gStart[g + 1])
            val sa = IntArray(m)
            val sb = IntArray(m)
            val sAlpha = FloatArray(m)
            val sLevel = IntArray(m)
            for (k in 0 until m) {
                val e = keys[k].toInt()
                sa[k] = a[e]
                sb[k] = b[e]
                sAlpha[k] = alpha[e]
                sLevel[k] = level[e]
            }

            // Level runs per group.
            val runStart = IntArray(groups + 1)
            val runLevels = IntArrayList()
            val runEnds = IntArrayList()
            for (g in 0 until groups) {
                for (k in gStart[g] until gStart[g + 1]) {
                    if (runLevels.size == runStart[g] || runLevels.last() != sLevel[k]) {
                        runLevels.add(sLevel[k])
                        runEnds.add(k + 1)
                    } else {
                        runEnds.setLast(k + 1)
                    }
                }
                runStart[g + 1] = runLevels.size
            }

            // Bundles: strongest edge overall, and per distinct node on each side its strongest and
            // lowest-level edge and how many edges it has into the other community.
            val bundleAlpha = FloatArray(groups)
            val sideStart = IntArray(2 * groups + 1)
            val sideNodes = IntArrayList()
            val sideAlphas = FloatArrayList()
            val sideLevels = IntArrayList()
            val sideCounts = IntArrayList()
            for (g in 0 until groups) {
                for (side in 0..1) {
                    if (g >= internalGroups) {
                        val c = if (side == 0) groupA[g] else groupB[g]
                        val from = gStart[g]
                        val to = gStart[g + 1]
                        for (k in from until to) {
                            val node = if (communityOf[sa[k]] == c) sa[k] else sb[k]
                            keys[k] = (node.toLong() shl 32) or k.toLong()
                            bundleAlpha[g] = maxOf(bundleAlpha[g], sAlpha[k])
                        }
                        keys.sort(from, to)
                        for (k in from until to) {
                            val node = (keys[k] ushr 32).toInt()
                            val edge = keys[k].toInt()
                            if (k == from || (keys[k - 1] ushr 32).toInt() != node) {
                                sideNodes.add(node)
                                sideAlphas.add(sAlpha[edge])
                                sideLevels.add(sLevel[edge])
                                sideCounts.add(1)
                            } else {
                                sideCounts.setLast(sideCounts.last() + 1)
                                if (sAlpha[edge] > sideAlphas.last()) sideAlphas.setLast(sAlpha[edge])
                                if (sLevel[edge] < sideLevels.last()) sideLevels.setLast(sLevel[edge])
                            }
                        }
                    }
                    sideStart[2 * g + side + 1] = sideNodes.size
                }
            }
            return MapScene(
                fade, communityOf, cStart, cNodes, cFade, groupA, groupB, gStart,
                sa, sb, sAlpha, sLevel, runStart, runLevels.toArray(), runEnds.toArray(),
                bundleAlpha, sideStart, sideNodes.toArray(), sideAlphas.toArray(), sideLevels.toArray(),
                sideCounts.toArray(), internalGroup,
            )
        }
    }

    private class IntArrayList {
        private var a = IntArray(64)
        var size = 0
            private set
        fun add(x: Int) {
            if (size == a.size) a = a.copyOf(2 * size)
            a[size++] = x
        }
        fun last() = a[size - 1]
        fun setLast(x: Int) { a[size - 1] = x }
        fun toArray(): IntArray = a.copyOf(size)
    }

    private class FloatArrayList {
        private var a = FloatArray(64)
        var size = 0
            private set
        fun add(x: Float) {
            if (size == a.size) a = a.copyOf(2 * size)
            a[size++] = x
        }
        fun last() = a[size - 1]
        fun setLast(x: Float) { a[size - 1] = x }
        fun toArray(): FloatArray = a.copyOf(size)
    }
}
