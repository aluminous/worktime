package us.alumino.worktime.map

import org.junit.Assert.assertEquals
import org.junit.Test

class CommunitiesTest {

    private fun edge(a: Int, b: Int, weight: Double = 1.0) =
        Edge(minOf(a, b), maxOf(a, b), count = 5, jaccard = weight, distance = 5.0, weight = weight)

    private fun clique(nodes: IntRange, weight: Double = 1.0) =
        nodes.flatMap { a -> nodes.filter { it > a }.map { b -> edge(a, b, weight) } }

    @Test
    fun twoCliquesJoinedByWeakEdge() {
        val edges = clique(0..4) + clique(5..9) + edge(4, 5, 0.1)
        val c = Communities.detect(10, edges, listOf((0..9).toList()))
        assertEquals(listOf((0..4).toList(), (5..9).toList()), c)
    }

    @Test
    fun oneClique() {
        val c = Communities.detect(6, clique(0..5), listOf((0..5).toList()))
        assertEquals(listOf((0..5).toList()), c)
    }

    @Test
    fun pendantIsAbsorbed() {
        val edges = clique(0..4) + edge(2, 5, 0.2)
        val c = Communities.detect(6, edges, listOf((0..5).toList()))
        assertEquals(listOf((0..5).toList()), c)
    }

    @Test
    fun smallCommunityMergesIntoHeaviestNeighbour() {
        // A strongly tied pair hanging off two cliques, more weight towards the second.
        val edges = clique(0..4) + clique(5..9) + edge(4, 5, 0.05) +
            edge(10, 11) + edge(10, 1, 0.05) + edge(11, 7, 0.1) + edge(10, 8, 0.1)
        val c = Communities.detect(12, edges, listOf((0..11).toList()))
        assertEquals(listOf((0..4).toList(), (5..11).toList()), c)
    }

    @Test
    fun singletonsAndPairsStayAsTheyAre() {
        val c = Communities.detect(4, listOf(edge(1, 2)), listOf(listOf(2, 1), listOf(0), listOf(3)))
        assertEquals(listOf(listOf(1, 2), listOf(0), listOf(3)), c)
    }

    @Test
    fun deterministic() {
        // Three loosely chained cliques of equal weight: ties must break the same way every time.
        val edges = clique(0..3) + clique(4..7) + clique(8..11) + edge(3, 4, 0.3) + edge(7, 8, 0.3) + edge(11, 0, 0.3)
        val comp = listOf((0..11).toList())
        val first = Communities.detect(12, edges, comp)
        assertEquals(listOf((0..3).toList(), (4..7).toList(), (8..11).toList()), first)
        repeat(5) { seed ->
            val shuffled = edges.shuffled(kotlin.random.Random(seed))
            assertEquals(first, Communities.detect(12, shuffled, listOf(comp[0].shuffled(kotlin.random.Random(seed)))))
        }
    }

    @Test
    fun coversEveryNodeOnce() {
        val edges = clique(0..4) + clique(5..7) + edge(0, 5, 0.5) + clique(9..10)
        val c = Communities.detect(12, edges, listOf((0..7).toList(), listOf(9, 10), listOf(8), listOf(11)))
        assertEquals((0..11).toList(), c.flatten().sorted())
    }
}
