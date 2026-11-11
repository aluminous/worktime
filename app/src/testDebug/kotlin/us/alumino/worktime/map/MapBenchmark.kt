package us.alumino.worktime.map

import org.junit.Assume.assumeTrue
import org.junit.Test
import us.alumino.worktime.data.MapVersion
import us.alumino.worktime.data.SightingRow
import us.alumino.worktime.debug.SyntheticWorld
import java.io.File
import java.lang.management.ManagementFactory

/**
 * The map pipeline's stages on [SyntheticWorld] presets: median wall time and allocated
 * bytes of [RUNS] runs after [WARMUP] warm-up runs, plus the graph's shape and the heap a
 * snapshot keeps. Prints a report and writes it to `app/build/reports/map-bench/<preset>.md`.
 * Allocation is counted on the calling thread only, so it leaves out the parallel solves'
 * and Louvain's worker threads (the sequential solve rows show the solver's share).
 *
 * Skipped unless MAP_BENCH is set ("real", "year", or anything else for both):
 *
 *     MAP_BENCH=1 ./gradlew testDebugUnitTest --tests '*MapBenchmark' --rerun
 *
 * (`--rerun` because the environment is not a task input; the report reaches the console
 * through `showStandardStreams` in app/build.gradle.kts.)
 *
 * Lives in testDebug because [SyntheticWorld] is in the debug source set.
 */
class MapBenchmark {

    @Test
    fun real() = bench(SyntheticWorld.Preset.REAL)

    @Test
    fun year() = bench(SyntheticWorld.Preset.YEAR)

    private val threads = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean

    private class Stage(val name: String, val ms: Double, val bytes: Long)

    private fun median(xs: List<Double>) = xs.sorted().let { (it[(it.size - 1) / 2] + it[it.size / 2]) / 2 }

    /** Runs [f] [WARMUP] + [runs] times; records the median of the timed runs; returns the last result. */
    private fun <T> MutableList<Stage>.time(name: String, runs: Int = RUNS, f: () -> T): T {
        repeat(if (runs > 1) WARMUP else 0) { f() }
        val ms = ArrayList<Double>()
        val bytes = ArrayList<Double>()
        var result: T? = null
        repeat(runs) {
            val b0 = threads.currentThreadAllocatedBytes
            val t0 = System.nanoTime()
            result = f()
            ms += (System.nanoTime() - t0) / 1e6
            bytes += (threads.currentThreadAllocatedBytes - b0).toDouble()
        }
        add(Stage(name, median(ms), median(bytes).toLong()))
        @Suppress("UNCHECKED_CAST")
        return result as T
    }

    private fun MapLayout.positions(g: CoGraph) = g.nodes.indices.associate { g.nodes[it].bssid to (x(it) to y(it)) }

    private fun bench(preset: SyntheticWorld.Preset) {
        val wanted = System.getenv("MAP_BENCH")
        assumeTrue("set MAP_BENCH to run", wanted != null && (wanted.lowercase() !in PRESETS || wanted.lowercase() == preset.name.lowercase()))
        val setup = ArrayList<Stage>()
        val stages = ArrayList<Stage>()

        val world = setup.time("generate world", runs = 1) { SyntheticWorld.generate(preset) }
        val rows = world.rows
        val (nodes, allPairs) = setup.time("Aggregates.fromRows", runs = 1) { Aggregates.fromRows(rows) }
        val pairs = allPairs.filter { it.count >= Cooccurrence.MIN_COUNT }
        val scans = rows.distinctBy { it.eventId }.size

        // Warm start as on a reopen after two more days of scans: the layout of the data without them.
        val cutoff = rows.last().scannedAtMs - 2 * SyntheticWorld.DAY_MS
        val beforeRows = rows.filter { it.scannedAtMs < cutoff }
        val (beforeNodes, beforeAll) = Aggregates.fromRows(beforeRows)
        val beforePairs = beforeAll.filter { it.count >= Cooccurrence.MIN_COUNT }
        val before = Cooccurrence.build(beforeNodes, beforePairs, false, 0)
        val stored = Layout.pack(Layout.solve(before), 1.0).positions(before)
        val previous = stored.mapValues { (_, p) -> Point(p.first.toDouble(), p.second.toDouble()) }

        val table = stages.time("pair table, pages of $PAGE") {
            PairTable.Builder(nodes).apply { pairs.chunked(PAGE).forEach { add(it) } }.build()
        }
        val graph = stages.time("graph build (grouping off)") { Cooccurrence.build(table, false, scans) }
        val grouped = stages.time("graph build (grouping on)") { Cooccurrence.build(table, true, scans) }
        val cold = stages.time("cold solve") { Layout.solve(graph) }
        val warm = stages.time("warm solve") { Layout.solve(graph, previous) }
        stages.time("cold solve, sequential") { Layout.solve(graph, parallel = false) }
        stages.time("warm solve, sequential") { Layout.solve(graph, previous, parallel = false) }
        val aligned = stages.time("align") { Layout.align(stored, warm) }
        stages.time("pack") { Layout.pack(aligned, 1.0) }
        val communities = stages.time("communities") { Communities.detect(graph) }

        // The whole pipeline as MapStore runs it (grouping on, as in the app by default): a first
        // open after "Recompute" (cold, nothing on screen) and a refresh after two more days of
        // scans (warm from the stored layout, aligned to the snapshot on screen).
        val version = MapVersion(nodes.size, 0, 0)
        val input = MapInput(table, scans, nodes.minOf { it.firstSeenMs }, version)
        val coldSnapshot = stages.time("pipeline, cold") { MapPipeline.run(input, true, emptyMap(), null) }
        val beforeSnapshot = MapPipeline.run(MapInput(PairTable.of(beforeNodes, beforePairs), 0, null, version), true, emptyMap(), null)
        val storedGrouped = beforeSnapshot.graph.nodes.indices.associate {
            beforeSnapshot.graph.nodes[it].bssid to Point(beforeSnapshot.reference.x(it).toDouble(), beforeSnapshot.reference.y(it).toDouble())
        }
        stages.time("pipeline, warm") { MapPipeline.run(input, true, storedGrouped, beforeSnapshot) }

        // Heap a snapshot keeps (the screen holds one, two during a refresh), and the pair table's.
        fun used(): Long {
            repeat(3) { System.gc() }
            return Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()
        }
        var kept: Any? = null
        val base = used()
        kept = MapPipeline.run(input, true, emptyMap(), null)
        val snapshotBytes = used() - base
        kept = null
        val base2 = used()
        kept = PairTable.of(nodes, pairs)
        val tableBytes = used() - base2
        kept.hashCode()

        val sizes = graph.components.map { it.size }
        fun count(range: IntRange) = sizes.count { it in range }
        val report = buildString {
            appendLine("# Map benchmark: ${preset.name.lowercase()}")
            appendLine()
            appendLine("JVM ${System.getProperty("java.version")}, ${System.getProperty("os.arch")}, ${Runtime.getRuntime().availableProcessors()} CPUs; median of $RUNS runs after $WARMUP warm-up runs.")
            appendLine()
            appendLine("## Shape")
            appendLine()
            appendLine("- ${preset.days} days, $scans scans, ${rows.size} sightings")
            appendLine("- aggregates: ${nodes.size} nodes, ${allPairs.size} pairs (${pairs.size} with count ≥ ${Cooccurrence.MIN_COUNT})")
            appendLine("- graph: ${graph.nodes.size} nodes, ${graph.edges.size} edges, ${sizes.size} components; grouped: ${grouped.nodes.size} nodes, ${grouped.edges.size} edges")
            appendLine("- largest components: ${sizes.take(12).joinToString()}")
            appendLine("- components by size: 1: ${count(1..1)}, 2–9: ${count(2..9)}, 10–49: ${count(10..49)}, 50–199: ${count(50..199)}, 200+: ${count(200..Int.MAX_VALUE)}")
            appendLine("- communities: ${communities.size} (${communities.count { it.size > 1 }} with ≥ 2 nodes); warm start from ${previous.size} stored positions")
            appendLine("- solve: cold stress %.4f / %d iterations, warm stress %.4f / %d iterations".format(cold.stress, cold.iterations, warm.stress, warm.iterations))
            appendLine("- pipeline (grouping on): ${coldSnapshot.graph.nodes.size} nodes, ${coldSnapshot.graph.edges.size} edges, ${coldSnapshot.communities.size} communities")
            appendLine("- heap kept: snapshot %.1f MB, pair table %.1f MB (JVM object layout; ART's is similar)".format(snapshotBytes / 1e6, tableBytes / 1e6))
            appendLine()
            appendLine("## Stages")
            appendLine()
            appendLine("| stage | ms | allocated MB |")
            appendLine("|---|---:|---:|")
            for (s in setup) appendLine("| ${s.name} (once, setup) | %.0f | %.0f |".format(s.ms, s.bytes / 1e6))
            for (s in stages) appendLine("| ${s.name} | %.1f | %.1f |".format(s.ms, s.bytes / 1e6))
        }
        println(report)
        File("build/reports/map-bench").apply { mkdirs() }.resolve("${preset.name.lowercase()}.md").writeText(report)
    }

    private companion object {
        const val RUNS = 5
        /** Rows per keyset-paged query, as AppMapSource reads them. */
        const val PAGE = 8192
        const val WARMUP = 2
        val PRESETS = SyntheticWorld.Preset.entries.map { it.name.lowercase() }
    }
}
