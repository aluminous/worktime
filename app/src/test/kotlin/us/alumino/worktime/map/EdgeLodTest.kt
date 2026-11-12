package us.alumino.worktime.map

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.random.Random

class EdgeLodTest {

    /** A graph from (a, b, weight) triples; distance 10 − 9·weight. */
    private fun graph(n: Int, edges: List<Triple<Int, Int, Double>>): CoGraph = CoGraph(
        nodes = (0 until n).map { Node("00:00:00:00:%02x:%02x".format(it / 256, it % 256), "", 5, -50) },
        edges = edges.map { (a, b, w) -> Edge(minOf(a, b), maxOf(a, b), 5, w, 10 - 9 * w, w) }.sortedWith(compareBy({ it.a }, { it.b })),
        components = listOf((0 until n).toList()),
        scanCount = 10,
    )

    private fun randomGraph(n: Int, p: Double, seed: Int): CoGraph {
        val rnd = Random(seed)
        val edges = ArrayList<Triple<Int, Int, Double>>()
        for (a in 0 until n) for (b in a + 1 until n) if (rnd.nextDouble() < p) edges += Triple(a, b, (rnd.nextInt(20) + 1) / 20.0)
        return graph(n, edges)
    }

    private fun clique(n: Int, offset: Int = 0, weight: (Int, Int) -> Double = { _, _ -> 1.0 }) =
        (0 until n).flatMap { a -> (a + 1 until n).map { b -> Triple(offset + a, offset + b, weight(a, b)) } }

    private fun scene(g: CoGraph, communities: List<List<Int>> = listOf(g.nodes.indices.toList())) = MapScene.build(g, communities, nowMs = 0)

    /** Geometry with node i at [points] 2i, 2i + 1 (or on a 1 m grid). */
    private fun geometry(s: MapScene, points: FloatArray = FloatArray(2 * s.nodeCount) { (it / 2 % 10 + if (it % 2 == 0) 0 else it / 20).toFloat() }) =
        FrameGeometry(s).apply { setLayout(points, null) }

    private class Line(val alpha: Float, val widthClass: Int, val x0: Float, val y0: Float, val x1: Float, val y1: Float) {
        val length: Float get() = hypot(x1 - x0, y1 - y0)
    }

    private fun LineBatches.all(): List<Line> = (0 until LineBatches.BATCHES).flatMap { k ->
        val c = coords[k]
        (0 until counts[k] / 4).map { Line(LineBatches.alphaOf(k), LineBatches.widthClassOf(k), c[4 * it], c[4 * it + 1], c[4 * it + 2], c[4 * it + 3]) }
    }

    /** Plans a frame showing world [0, 100]² at 10 px per metre (1 000 px square), [dp] px per dp. */
    private fun plan(
        s: MapScene,
        g: FrameGeometry,
        expansion: FloatArray = FloatArray(s.communityCount) { 1f },
        budget: Int = EdgeLod.EDGE_BUDGET,
        view: Float = 1000f,
        dp: Float = 1f,
    ): Pair<EdgeLod.Planner, LineBatches> {
        val planner = EdgeLod.Planner(s)
        val out = LineBatches()
        planner.plan(g, expansion, 10f, 0f, 0f, view, view, dp, out, budget)
        return planner to out
    }

    /** Where a bundled line should end short of community [c]'s bubble centre, in px at [dp]. */
    private fun rim(s: MapScene, c: Int, dp: Float = 1f) = (Bubbles.radiusDp(s.communitySize(c)) + Bubbles.RIM_GAP_DP) * dp

    private fun distance(x0: Float, y0: Float, x1: Float, y1: Float) = hypot(x1 - x0, y1 - y0)

    @Test
    fun levelsAreEveryNodesStrongestEdges() {
        val g = randomGraph(60, 0.3, seed = 1)
        val n = g.nodes.size
        val level = EdgeLod.levels(
            n,
            IntArray(g.edges.size) { g.edges[it].a },
            IntArray(g.edges.size) { g.edges[it].b },
            DoubleArray(g.edges.size) { g.edges[it].weight },
            DoubleArray(g.edges.size) { g.edges[it].distance },
        )
        // Rank of edge e at node v, by the documented order.
        fun ranked(v: Int) = g.edges.indices.filter { g.edges[it].a == v || g.edges[it].b == v }.sortedWith(
            compareByDescending<Int> { g.edges[it].weight }.thenBy { g.edges[it].distance }.thenBy { g.edges[it].a + g.edges[it].b - v },
        )
        val ranks = (0 until n).map { ranked(it) }
        for (e in g.edges.indices) {
            val edge = g.edges[e]
            assertEquals(minOf(ranks[edge.a].indexOf(e), ranks[edge.b].indexOf(e)), level[e])
        }
        var previous = emptySet<Int>()
        for (k in 0..level.max() + 1) {
            val below = g.edges.indices.filter { level[it] < k }.toSet()
            // Nested, and at most one new edge per node per level.
            assertTrue(below.containsAll(previous))
            assertTrue(below.size <= k * n)
            // Exactly the union of every node's k strongest edges.
            assertEquals((0 until n).flatMap { ranks[it].take(k) }.toSet(), below)
            previous = below
        }
    }

    @Test
    fun aCliqueInViewWithinBudgetIsDrawnWhole() {
        val g = graph(30, clique(30) { a, b -> 0.2 + 0.8 * ((a * 7 + b * 3) % 10) / 10 })
        val s = scene(g)
        val (planner, out) = plan(s, geometry(s))
        val lines = out.all()
        assertEquals(g.edges.size, lines.size)
        assertEquals(g.edges.size, planner.lastLines)
        assertEquals(s.levelCount.toFloat(), planner.lastCutoff)
        // Every edge at its own alpha (factor 1), to the batches' rounding.
        val expected = g.edges.map { MapScene.weightAlpha(it.weight) }.sorted()
        val drawn = lines.map { it.alpha }.sorted()
        for (i in expected.indices) assertTrue(abs(expected[i] - drawn[i]) <= 0.5f / LineBatches.BUCKETS + 1e-6f)
    }

    @Test
    fun budgetIsKeptUpToTheMarginalLevel() {
        val g = randomGraph(200, 0.5, seed = 2)
        val s = scene(g)
        val geometry = geometry(s, FloatArray(400) { Random(it).nextFloat() * 90f })
        for (budget in listOf(100, 1_000, 3_000, 7_000)) {
            val (planner, _) = plan(s, geometry, budget = budget)
            val kf = planner.lastCutoff
            val k = kf.toInt()
            val atMarginal = s.edgeLevel.count { it == k }
            val below = s.edgeLevel.count { it < k }
            assertEquals(g.edges.size, planner.lastCandidates)
            assertTrue(below <= budget)
            assertTrue(planner.lastLines <= below + atMarginal)
            // The alpha drawn, in edges at full strength, is exactly the budget.
            val mass = s.edgeLevel.sumOf { EdgeLod.factor(it, kf).toDouble() }
            assertEquals(budget.toDouble(), mass, 1e-2)
        }
    }

    @Test
    fun cutoffIsContinuousInTheVisibleSet() {
        val rnd = Random(3)
        repeat(200) {
            val levels = 40
            val hist = IntArray(levels) { 50 + rnd.nextInt(400) }
            val budget = 2_000 + rnd.nextInt(5_000)
            val kf = EdgeLod.cutoff(hist, levels, budget)
            // One more (or one fewer) visible edge at any level.
            val level = rnd.nextInt(levels)
            for (delta in listOf(1, -1)) {
                val other = hist.copyOf().also { it[level] += delta }
                val kf2 = EdgeLod.cutoff(other, levels, budget)
                for (l in 0 until levels) {
                    // No edge's alpha factor jumps by more than one edge's share of its level.
                    assertTrue(abs(EdgeLod.factor(l, kf) - EdgeLod.factor(l, kf2)) <= 1f / minOf(hist[l], other[l]) + 1e-5f)
                }
            }
        }
    }

    @Test
    fun cullsEdgesOutsideTheView() {
        // Two cliques far apart; the view shows only the first.
        val g = graph(20, clique(10) + clique(10, offset = 10))
        val s = scene(g, listOf((0 until 10).toList(), (10 until 20).toList()))
        val points = FloatArray(40) { i -> val node = i / 2; if (i % 2 == 0) (node % 10).toFloat() + if (node >= 10) 500f else 0f else (node % 3).toFloat() }
        val (planner, out) = plan(s, geometry(s, points))
        assertEquals(45, out.all().size)
        assertEquals(45, planner.lastLines)
        assertTrue(out.all().all { it.x0 < 1000f && it.x1 < 1000f })
        // A partly visible group: only edges whose box meets the view.
        val (_, half) = plan(s, geometry(s, points), view = 45f)
        val lines = half.all()
        assertTrue(lines.isNotEmpty() && lines.size < 45)
        assertTrue(lines.all { minOf(it.x0, it.x1) <= 45f && minOf(it.y0, it.y1) <= 45f })
    }

    @Test
    fun bundles() {
        // Communities A = 0..3, B = 4..7; cross edges 0-4 (0.2), 0-5 (0.9), 1-4 (0.5), 2-6 (0.4).
        val cross = listOf(Triple(0, 4, 0.2), Triple(0, 5, 0.9), Triple(1, 4, 0.5), Triple(2, 6, 0.4))
        val g = graph(8, clique(4) + clique(4, offset = 4) + cross)
        val s = scene(g, listOf((0..3).toList(), (4..7).toList()))
        val points = FloatArray(16) { i -> val node = i / 2; if (i % 2 == 0) (node + if (node >= 4) 20 else 0).toFloat() else 5f + node % 2 }
        val geo = geometry(s, points)
        fun expectAlpha(w: Double, actual: Float) = assertEquals(MapScene.weightAlpha(w), actual, 0.5f / LineBatches.BUCKETS + 1e-6f)

        // Edge counts: the bundle has all four; per side node, its edges into the other community.
        val bundle = (0 until s.groupCount).single { s.groupA[it] != s.groupB[it] }
        assertEquals(4, s.bundleEdges(bundle))
        fun sideCounts(side: Int) = (s.sideStart[2 * bundle + side] until s.sideStart[2 * bundle + side + 1]).associate { s.sideNode[it] to s.sideEdges[it] }
        assertEquals(mapOf(0 to 2, 1 to 1, 2 to 1), sideCounts(0))
        assertEquals(mapOf(4 to 2, 5 to 1, 6 to 1), sideCounts(1))

        // Both collapsed: one line between the bubbles' rims, at the strongest member edge's alpha,
        // two doublings of edges wide.
        val dp = 2f
        val (_, both) = plan(s, geo, floatArrayOf(0f, 0f), dp = dp)
        val l = both.all().single()
        expectAlpha(0.9, l.alpha)
        assertEquals(EdgeLod.widthClass(4), l.widthClass)
        val ax = geo.centroidX[0] * 10
        val ay = geo.centroidY[0] * 10
        val bx = geo.centroidX[1] * 10
        val by = geo.centroidY[1] * 10
        assertEquals(rim(s, 0, dp), distance(ax, ay, l.x0, l.y0), 1e-2f)
        assertEquals(rim(s, 1, dp), distance(bx, by, l.x1, l.y1), 1e-2f)
        // On the centre line: the trimmed line plus both cut-offs is the centre distance.
        assertEquals(distance(ax, ay, bx, by), rim(s, 0, dp) + l.length + rim(s, 1, dp), 1e-2f)

        // B collapsed: one line per distinct A node with cross edges (0, 1, 2), at its strongest
        // edge, as wide as its edge count, from the node's centre to B's rim.
        val (_, one) = plan(s, geo, floatArrayOf(1f, 0f), dp = dp)
        val drawn = one.all()
        val lines = drawn.filter { abs(distance(bx, by, it.x1, it.y1) - rim(s, 1, dp)) < 1e-2f }
        assertEquals(3, lines.size)
        val byNode = lines.associateBy { (it.x0 / 10).toInt() }
        expectAlpha(0.9, byNode.getValue(0).alpha)
        expectAlpha(0.5, byNode.getValue(1).alpha)
        expectAlpha(0.4, byNode.getValue(2).alpha)
        assertEquals(EdgeLod.widthClass(2), byNode.getValue(0).widthClass)
        assertEquals(0, byNode.getValue(1).widthClass)
        for ((node, line) in byNode) {
            assertEquals(geo.x(node) * 10, line.x0, 1e-3f)
            assertEquals(geo.y(node) * 10, line.y0, 1e-3f)
        }
        // Plus A's internal clique, individually, 1 dp.
        assertEquals(6, drawn.size - 3)
        assertTrue(drawn.filter { it !in lines }.all { it.widthClass == 0 })

        // Mid-transition: every cross edge individually (between animated positions), 1 dp.
        val (_, mid) = plan(s, geo, floatArrayOf(1f, 0.5f), dp = dp)
        assertEquals(6 + 6 + 4, mid.all().size)
        assertTrue(mid.all().all { it.widthClass == 0 })
    }

    @Test
    fun noBundledLineWhereBubblesTouchOrANodeIsInsideOne() {
        // Communities A = 0..3, B = 4..7 with one cross edge 0-4; B's members at x 20..23 m.
        val g = graph(8, clique(4) + clique(4, offset = 4) + Triple(0, 4, 0.5))
        val s = scene(g, listOf((0..3).toList(), (4..7).toList()))
        val points = FloatArray(16) { i -> val node = i / 2; if (i % 2 == 0) (node + if (node >= 4) 16 else 0).toFloat() else 5f }
        val geo = geometry(s, points)
        val centres = (geo.centroidX[1] - geo.centroidX[0]) * 10 // 200 px
        // Both rims (radius + gap) are 8.2 dp: choose px per dp so that they just leave room, or just meet.
        val roomy = centres / (rim(s, 0) + rim(s, 1)) * 0.99f
        val (p1, out1) = plan(s, geo, floatArrayOf(0f, 0f), dp = roomy)
        assertEquals(1, out1.lines)
        assertEquals(1, p1.lastCandidates)
        // A little more px per dp and the rims plus gaps meet: no line, and nothing counted.
        val touching = centres / (rim(s, 0) + rim(s, 1)) * 1.01f
        val (p2, out2) = plan(s, geo, floatArrayOf(0f, 0f), dp = touching)
        assertEquals(0, out2.lines)
        assertEquals(0, p2.lastCandidates)
        // A's node 0 inside B's rim: no line into the bubble either.
        val nodeToB = (geo.centroidX[1] - geo.x(0)) * 10
        val (_, out3) = plan(s, geo, floatArrayOf(1f, 0f), dp = nodeToB / rim(s, 1) * 1.01f)
        assertEquals(6, out3.lines) // A's clique only
        val (_, out4) = plan(s, geo, floatArrayOf(1f, 0f), dp = nodeToB / rim(s, 1) * 0.99f)
        assertEquals(7, out4.lines)
    }

    @Test
    fun widthClassGrowsWithLog2OfTheEdges() {
        // 1 → 1 dp, 2 → 1.75, 4 → 2.5, 8 → 3.25, 16 and more → 4 dp.
        val expected = mapOf(1 to 1f, 2 to 1.75f, 4 to 2.5f, 8 to 3.25f, 16 to 4f, 1000 to 4f)
        for ((edges, dp) in expected) assertEquals(dp, EdgeLod.widthDp(EdgeLod.widthClass(edges)), 1e-6f)
        // Rounded in log space: 3 edges (log2 1.58) is class 2, 5 (2.32) is class 2, 6 (2.58) is class 3.
        assertEquals(listOf(0, 0, 1, 2, 2, 2, 3, 3), (0..7).map { EdgeLod.widthClass(it) })
        assertEquals(3, EdgeLod.widthClass(11)) // log2 3.46
        assertEquals(4, EdgeLod.widthClass(12)) // log2 3.58
        // Monotone, and every class is used.
        val classes = (1..100).map { EdgeLod.widthClass(it) }
        assertEquals(classes.sorted(), classes)
        assertEquals((0 until EdgeLod.WIDTH_CLASSES).toList(), classes.distinct())
    }

    @Test
    fun lineBatchesSeparateWidthClasses() {
        val b = LineBatches()
        b.add(0.5f, 0f, 0f, 1f, 1f)
        b.add(0.5f, 0f, 0f, 2f, 2f, widthClass = 3)
        assertEquals(2, b.lines)
        val used = (0 until LineBatches.BATCHES).filter { b.counts[it] > 0 }
        assertEquals(listOf(0, 3), used.map { LineBatches.widthClassOf(it) })
        assertTrue(used.all { abs(LineBatches.alphaOf(it) - 0.5f) <= 0.5f / LineBatches.BUCKETS })
        assertFalse(b.add(0.01f, 0f, 0f, 1f, 1f, widthClass = 4))
    }

    @Test
    fun deterministic() {
        val g = randomGraph(120, 0.4, seed = 4)
        val communities = listOf((0 until 60).toList(), (60 until 120).toList())
        val a = scene(g, communities)
        val b = scene(g, communities)
        assertArrayEquals(a.edgeLevel, b.edgeLevel)
        assertArrayEquals(a.edgeA, b.edgeA)
        assertArrayEquals(a.sideNode, b.sideNode)
        assertArrayEquals(a.sideEdges, b.sideEdges)
        val ga = geometry(a, FloatArray(240) { Random(it).nextFloat() * 120f })
        val (_, x) = plan(a, ga, budget = 500)
        val (_, y) = plan(b, geometry(b, FloatArray(240) { Random(it).nextFloat() * 120f }), budget = 500)
        for (k in 0 until LineBatches.BATCHES) {
            assertEquals(x.counts[k], y.counts[k])
            assertArrayEquals(x.coords[k].copyOf(x.counts[k]), y.coords[k].copyOf(y.counts[k]), 0f)
        }
    }
}
