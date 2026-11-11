package us.alumino.worktime.map

/**
 * Wall-clock time per stage of a map refresh, for the permanent log line
 * `map: refresh 812 ms (query 420, graph 95, …) · N nodes, E edges, C components`
 * that docs/map-perf.md and scripts/map-bench.sh read. Not thread-safe; one refresh at a time.
 */
class StageTimer {
    private val start = System.nanoTime()
    private var mark = start
    private val stages = ArrayList<Pair<String, Long>>()

    /** Ends the stage running since the previous [lap] (or creation) and names it. */
    fun lap(name: String) {
        val now = System.nanoTime()
        stages += name to (now - mark) / 1_000_000
        mark = now
    }

    /** "812 ms (query 420, graph 95, …)". */
    override fun toString(): String =
        "${(mark - start) / 1_000_000} ms (" + stages.joinToString { (name, ms) -> "$name $ms" } + ")"
}
