package us.alumino.worktime.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import us.alumino.worktime.data.SightingRow
import kotlin.math.hypot
import kotlin.math.log10
import kotlin.math.sqrt
import kotlin.random.Random

/** Sightings → graph → layout on a simulated building pair with known AP positions. */
class MapPipelineTest {

    private class Ap(val bssid: String, val x: Double, val y: Double)

    /** Office A: 4 × 4 APs on a 10 m grid. Office B: 5 APs 1 km away, never heard from A. */
    private val officeA = (0 until 16).map { Ap("aa:00:00:00:00:%02x".format(it), (it % 4) * 10.0, (it / 4) * 10.0) }
    private val officeB = listOf(0.0 to 0.0, 8.0 to 0.0, -8.0 to 0.0, 0.0 to 8.0, 0.0 to -8.0)
        .mapIndexed { i, (x, y) -> Ap("bb:00:00:00:00:%02x".format(i), 1000 + x, y) }

    private fun simulate(seed: Int): List<SightingRow> {
        val rnd = Random(seed)
        fun gaussian() = sqrt(-2 * kotlin.math.ln(1 - rnd.nextDouble())) * kotlin.math.cos(2 * Math.PI * rnd.nextDouble())
        val rows = ArrayList<SightingRow>()
        var id = 0L
        fun scan(px: Double, py: Double, aps: List<Ap>, stale: List<Ap>) {
            id++
            for (ap in aps) {
                val d = hypot(ap.x - px, ap.y - py).coerceAtLeast(0.5)
                val rssi = (Radio.P0_DBM - 10 * Radio.PATH_LOSS_EXPONENT * log10(d) + 4 * gaussian()).toInt()
                if (rssi >= -88) rows += SightingRow(id, id * 1_800_000, id * 1_800_000, "scan", ap.bssid, "", rssi, 0, 0, 0)
            }
            // Cached results from the other office must not bridge the two.
            for (ap in stale) rows += SightingRow(id, id * 1_800_000, id * 1_800_000, "cached", ap.bssid, "", -55, 90_000, 0, 0)
        }
        repeat(300) { scan(rnd.nextDouble(-5.0, 35.0), rnd.nextDouble(-5.0, 35.0), officeA, if (it % 10 == 0) officeB else emptyList()) }
        repeat(80) { scan(1000 + rnd.nextDouble(-10.0, 10.0), rnd.nextDouble(-10.0, 10.0), officeB, emptyList()) }
        return rows
    }

    private fun pearson(a: List<Double>, b: List<Double>): Double {
        val ma = a.average()
        val mb = b.average()
        var num = 0.0
        var da = 0.0
        var db = 0.0
        for (i in a.indices) {
            num += (a[i] - ma) * (b[i] - mb)
            da += (a[i] - ma) * (a[i] - ma)
            db += (b[i] - mb) * (b[i] - mb)
        }
        return num / sqrt(da * db)
    }

    @Test
    fun recoversBothOfficesAndTheirShape() {
        val graph = Cooccurrence.build(simulate(1))
        val layout = Layout.compute(graph)

        val groups = graph.components.map { c -> c.map { graph.nodes[it].bssid }.toSet() }
        assertEquals(listOf(officeA.map { it.bssid }.toSet(), officeB.map { it.bssid }.toSet()), groups)

        // Layout distances should track the true ones (up to the model's bias).
        val idx = graph.nodes.withIndex().associate { (i, n) -> n.bssid to i }
        val truth = ArrayList<Double>()
        val drawn = ArrayList<Double>()
        for (i in officeA.indices) for (j in i + 1 until officeA.size) {
            val a = officeA[i]
            val b = officeA[j]
            truth += hypot(a.x - b.x, a.y - b.y)
            val ia = idx.getValue(a.bssid)
            val ib = idx.getValue(b.bssid)
            drawn += hypot((layout.x(ia) - layout.x(ib)).toDouble(), (layout.y(ia) - layout.y(ib)).toDouble())
        }
        val r = pearson(truth, drawn)
        assertTrue("correlation $r", r > 0.85)

        val (a, b) = layout.boxes
        assertTrue(a.right <= b.left || b.right <= a.left || a.bottom <= b.top || b.bottom <= a.top)
    }

    @Test
    fun warmStartEvolvesSmoothly() {
        val first = Cooccurrence.build(simulate(1))
        val l1 = Layout.compute(first)
        val stored = first.nodes.indices.associate { first.nodes[it].bssid to Point(l1.x(it).toDouble(), l1.y(it).toDouble()) }

        // More scans of the same place: the warm-started map should barely move.
        val more = simulate(1) + simulate(2).map { it.copy(eventId = it.eventId + 10_000) }
        val second = Cooccurrence.build(more)
        val l2 = Layout.compute(second, stored)
        val cold = Layout.compute(second)
        assertEquals(first.nodes.map { it.bssid }, second.nodes.map { it.bssid })

        // Compare within office A, relative to its first AP, so packing offsets do not count.
        fun shift(l: MapLayout): Double {
            val ref = 0
            return (1 until 16).map { i ->
                hypot(
                    ((l.x(i) - l.x(ref)) - (l1.x(i) - l1.x(ref))).toDouble(),
                    ((l.y(i) - l.y(ref)) - (l1.y(i) - l1.y(ref))).toDouble(),
                )
            }.average()
        }
        // Measured: ~0.8 m warm vs ~3 m cold (a cold start may also mirror or rotate the map).
        assertTrue("warm shift ${shift(l2)}", shift(l2) < 2.0)
        assertTrue(l2.stress < cold.stress * 1.5 + 1e-3)
    }

    @Test
    fun groupingMergesRadiosOfEachAp() {
        // Office A again, but every AP has two 2.4 GHz BSSIDs and one 5 GHz one (4 dB weaker),
        // each with its own noise. Neighbouring APs get unrelated addresses.
        val rnd = Random(3)
        fun gaussian() = sqrt(-2 * kotlin.math.ln(1 - rnd.nextDouble())) * kotlin.math.cos(2 * Math.PI * rnd.nextDouble())
        val radios = listOf(Triple('0', 2412, 0), Triple('1', 2412, 0), Triple('8', 5180, -4))
        val rows = ArrayList<SightingRow>()
        for (id in 1L..300L) {
            val px = rnd.nextDouble(-5.0, 35.0)
            val py = rnd.nextDouble(-5.0, 35.0)
            officeA.forEachIndexed { k, ap ->
                val d = hypot(ap.x - px, ap.y - py).coerceAtLeast(0.5)
                val base = Radio.P0_DBM - 10 * Radio.PATH_LOSS_EXPONENT * log10(d)
                for ((nibble, freq, offset) in radios) {
                    val rssi = (base + offset + 4 * gaussian()).toInt()
                    val bssid = "%02x:00:00:00:00:%c".format(k * 7 + 3, '0') + nibble
                    if (rssi >= -88) rows += SightingRow(id, id * 1_800_000, id * 1_800_000, "scan", bssid, "", rssi, 0, freq, 0)
                }
            }
        }
        val flat = Cooccurrence.build(rows)
        assertEquals(48, flat.nodes.size)
        val g = Cooccurrence.build(rows, grouping = true)
        assertEquals(16, g.nodes.size)
        assertTrue(g.nodes.all { it.members.size == 3 })
        assertEquals(1, g.components.size)
        assertTrue(Layout.compute(g).stress.isFinite())
    }
}
