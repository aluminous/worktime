package us.alumino.worktime.map

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import us.alumino.worktime.App
import us.alumino.worktime.TAG
import us.alumino.worktime.data.MapVersion
import java.util.concurrent.atomic.AtomicInteger

/**
 * Keeps the map's current [MapSnapshot] for the process and refreshes it in the
 * background, so the map screen draws the last map at once and a newer one animates in
 * when it is ready (`App.instance.mapStore`).
 *
 * Refreshes run in [scope] (the app's, so one finishes and stays cached when the screen
 * goes away), one at a time. A request that arrives during a refresh is merged with any
 * other waiting one and runs once afterwards. A plain [refresh] is skipped when the
 * snapshot's data version and grouping are still current (logs `map: up to date`); the
 * screen calls it via [watch] on open and whenever bssid_node changes, so a scan landing
 * while the map is open refreshes it too. If a refresh fails, the old snapshot stays.
 *
 * [source] is the data side (database, preferences, stored layout); [compute] runs the
 * pipeline; [log] / [logError] default to the app log (constructor parameters, so the
 * state machine runs in JVM tests).
 */
class MapStore(
    private val source: Source,
    private val scope: CoroutineScope,
    private val compute: CoroutineDispatcher = Dispatchers.Default,
    private val log: (String) -> Unit = { Log.i(TAG, it) },
    private val logError: (String, Throwable) -> Unit = { m, e -> Log.e(TAG, m, e) },
) {
    interface Source {
        /** The data version, re-emitted whenever it may have changed. */
        fun versions(): Flow<MapVersion>
        suspend fun version(): MapVersion
        /** Everything a refresh reads; the version is read first, so the data is at least that new. */
        suspend fun read(): MapInput
        fun grouping(): Boolean
        fun storedLayout(): Map<String, Point>
        fun saveLayout(snapshot: MapSnapshot)
        fun clearLayout()
        /** Recreates the aggregates from the raw sightings; returns (nodes, pairs). */
        suspend fun rebuild(): Pair<Int, Int>
    }

    /** [refreshing] is true while a refresh computes (not while it only checks the version). */
    data class State(val snapshot: MapSnapshot? = null, val refreshing: Boolean = false, val failed: Boolean = false)

    private val mutableState = MutableStateFlow(State())
    val state: StateFlow<State> = mutableState.asStateFlow()

    /** [cold]: from MDS instead of the stored layout; [rebuild]: rebuild the aggregates first. Either forces a refresh. */
    private class Request(val cold: Boolean, val rebuild: Boolean) {
        operator fun plus(o: Request) = Request(cold || o.cold, rebuild || o.rebuild)
    }

    private val lock = Any()
    private var pending: Request? = null
    private var running = false
    /** Bumped by [release]; a refresh that started before a release does not keep its result. */
    private val releases = AtomicInteger()

    /** Refreshes if the data or the grouping changed since the snapshot (or there is none). */
    fun refresh() = submit(Request(cold = false, rebuild = false))

    /** "Recompute": a cold layout, ignoring the stored one. */
    fun recompute() = submit(Request(cold = true, rebuild = false))

    /** "Rebuild map data": recreates the aggregates, then refreshes. */
    fun rebuild() = submit(Request(cold = false, rebuild = true))

    /** While collected (the map screen is shown), refreshes on every data change, starting now. */
    suspend fun watch() = source.versions().collect { refresh() }

    /** Drops the snapshot (the process is in the background and memory is short); the next open builds a new one. */
    fun release() {
        releases.incrementAndGet()
        if (mutableState.value.snapshot == null) return
        mutableState.update { it.copy(snapshot = null) }
        log("map: snapshot released")
    }

    private fun submit(request: Request) {
        synchronized(lock) {
            pending = pending?.let { it + request } ?: request
            if (running) return
            running = true
        }
        scope.launch {
            while (true) {
                val next = synchronized(lock) {
                    pending.also { pending = null } ?: run {
                        running = false
                        null
                    }
                } ?: break
                run(next)
            }
        }
    }

    private suspend fun run(request: Request) {
        val current = mutableState.value.snapshot
        val grouping = source.grouping()
        try {
            val reason = when {
                request.rebuild -> "rebuild"
                request.cold -> "recompute"
                current == null -> "first open"
                current.grouping != grouping -> "grouping changed"
                current.version != source.version() -> "data changed"
                else -> {
                    log("map: up to date · ${current.graph.nodes.size} nodes, ${current.graph.edges.size} edges")
                    return
                }
            }
            val released = releases.get()
            mutableState.update { it.copy(refreshing = true) }
            if (request.rebuild) {
                try {
                    val (nodes, pairs) = source.rebuild()
                    log("aggregates: rebuilt $nodes nodes, $pairs pairs")
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    logError("aggregates: rebuild failed", e)
                }
            }
            if (request.cold) source.clearLayout()
            val timer = StageTimer()
            var input: MapInput? = source.read()
            timer.lap("query")
            val stored = source.storedLayout()
            timer.lap("load")
            val next = withContext(compute) {
                // Handed over, not kept: the pipeline lets go of the pair table after the graph build.
                MapPipeline.run(input!!.also { input = null }, grouping, stored, current, timer)
            }
            source.saveLayout(next)
            timer.lap("save")
            val g = next.graph
            log(
                "map: refresh $timer · ${g.nodes.size} nodes, ${g.edges.size} edges, ${g.components.size} components, " +
                    "${next.communities.size} communities · ${if (stored.isEmpty()) "cold" else "warm"} start, " +
                    "grouping ${if (grouping) "on" else "off"} · $reason",
            )
            mutableState.value = State(next.takeIf { releases.get() == released }, refreshing = false, failed = false)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            fail(e)
        } catch (e: OutOfMemoryError) {
            // The refresh's allocations are garbage now; keep the app and the snapshot on screen.
            fail(e)
        }
    }

    private fun fail(e: Throwable) {
        logError("map: refresh failed", e)
        mutableState.update { it.copy(refreshing = false, failed = true) }
    }
}

/** [MapStore.Source] on the app's database, preferences and [LayoutStore]. */
class AppMapSource(private val app: App) : MapStore.Source {
    private val dao get() = app.db.aggregateDao()
    private val layouts by lazy { LayoutStore(app) }

    override fun versions() = dao.versions()

    override suspend fun version() = dao.version()

    override suspend fun read(): MapInput {
        val version = dao.version()
        val nodes = dao.nodes()
        val pairs = PairTable.Builder(nodes)
        var a = ""
        var b = ""
        while (true) {
            val page = dao.pairsAfter(Cooccurrence.MIN_COUNT, a, b, PAGE)
            pairs.add(page)
            if (page.size < PAGE) break
            a = page.last().a
            b = page.last().b
        }
        val sinceMs = nodes.minOfOrNull { it.firstSeenMs }
        return MapInput(pairs.build(), dao.scanCount(sinceMs ?: 0), sinceMs, version)
    }

    override fun grouping() = app.prefs.mapGroupAps

    override fun storedLayout() = layouts.load()

    override fun saveLayout(snapshot: MapSnapshot) = layouts.save(snapshot.graph, snapshot.reference)

    override fun clearLayout() = layouts.clear()

    override suspend fun rebuild() = Aggregates.rebuild(app.db)

    private companion object {
        /** Rows per pair query: ~1 MB of PairAgg at a time, one CursorWindow. */
        const val PAGE = 8192
    }
}
