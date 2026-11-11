package us.alumino.worktime.map

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import us.alumino.worktime.data.MapVersion
import us.alumino.worktime.data.NodeAgg
import us.alumino.worktime.data.PairAgg

/** [MapStore]'s refresh state machine on a fake data source. */
class MapStoreTest {

    private fun node(bssid: String) = NodeAgg(bssid, "", 10, 1_000, 2_000, -50, 0, 0)
    private fun pair(a: String, b: String) = PairAgg(a, b, 8, 10.0, 12.0, 0, 0.0, 2_000)

    private inner class FakeSource : MapStore.Source {
        val version = MutableStateFlow(MapVersion(4, 40, 2_000))
        @Volatile var grouping = false
        @Volatile var reads = 0
        @Volatile var clears = 0
        @Volatile var rebuilds = 0
        @Volatile var fail = false
        /** When set, [read] waits for it (after completing [entered]). */
        @Volatile var gate: CompletableDeferred<Unit>? = null
        @Volatile var entered = CompletableDeferred<Unit>()
        @Volatile var stored: Map<String, Point> = emptyMap()

        private val nodes = listOf("a", "b", "c", "d").map(::node)

        override fun versions() = version
        override suspend fun version() = version.value
        override suspend fun read(): MapInput {
            reads++
            val v = version.value
            entered.complete(Unit)
            gate?.await()
            if (fail) error("boom")
            return MapInput(PairTable.of(nodes, listOf(pair("a", "b"), pair("b", "c"), pair("a", "c"))), 7, 1_000, v)
        }
        override fun grouping() = grouping
        override fun storedLayout() = stored
        override fun saveLayout(snapshot: MapSnapshot) {
            stored = snapshot.graph.nodes.indices.associate {
                snapshot.graph.nodes[it].bssid to Point(snapshot.reference.x(it).toDouble(), snapshot.reference.y(it).toDouble())
            }
        }
        override fun clearLayout() {
            clears++
            stored = emptyMap()
        }
        override suspend fun rebuild(): Pair<Int, Int> {
            rebuilds++
            return 4 to 3
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val logs = ArrayList<String>()
    private val source = FakeSource()
    private val store = MapStore(source, scope, log = { synchronized(logs) { logs += it } }, logError = { m, _ -> synchronized(logs) { logs += m } })

    @After
    fun tearDown() = scope.cancel()

    private fun logged(prefix: String) = synchronized(logs) { logs.count { it.startsWith(prefix) } }

    /** Waits until [n] log lines start with [prefix], then a little longer to catch extra ones. */
    private fun awaitLogs(prefix: String, n: Int = 1) = runBlocking {
        withTimeout(10_000) { while (logged(prefix) < n) delay(5) }
        delay(100)
    }

    private fun snapshot() = runBlocking { withTimeout(10_000) { store.state.first { it.snapshot != null && !it.refreshing } }.snapshot!! }

    @Test
    fun firstRefreshBuildsThenNothingToDoUntilTheDataChanges() {
        assertNull(store.state.value.snapshot)
        store.refresh()
        val first = snapshot()
        assertEquals(3, first.graph.edges.size)
        assertEquals(source.version.value, first.version)
        assertTrue(logs.single().startsWith("map: refresh ") && logs.single().endsWith("first open"))
        assertTrue(logs.single(), " cold start" in logs.single())

        store.refresh()
        awaitLogs("map: up to date")
        assertEquals(1, source.reads)
        assertSame(first, store.state.value.snapshot)

        source.version.value = MapVersion(4, 43, 3_000)
        store.refresh()
        awaitLogs("map: refresh ", 2)
        assertEquals(2, source.reads)
        val second = store.state.value.snapshot!!
        assertEquals(source.version.value, second.version)
        assertTrue(logs.last(), logs.last().endsWith("data changed") && " warm start" in logs.last())
    }

    @Test
    fun requestsDuringARefreshRunOnceAfterIt() {
        source.gate = CompletableDeferred()
        store.refresh()
        runBlocking { withTimeout(10_000) { source.entered.await() } }
        assertTrue(store.state.value.refreshing)
        // A scan lands, then several more requests while the first refresh is still reading.
        source.version.value = MapVersion(5, 50, 3_000)
        repeat(3) { store.refresh() }
        store.recompute()
        source.gate!!.complete(Unit)
        awaitLogs("map: refresh ", 2)
        assertEquals(2, source.reads)
        assertEquals(1, source.clears)
        assertTrue(logs.last(), logs.last().endsWith("recompute") && " cold start" in logs.last())
        assertEquals(2, logged("map: refresh "))
        assertFalse(store.state.value.refreshing)
    }

    @Test
    fun groupingChangeAndRebuildRefresh() {
        store.refresh()
        snapshot()
        source.grouping = true
        store.refresh()
        awaitLogs("map: refresh ", 2)
        assertTrue(store.state.value.snapshot!!.grouping)
        assertTrue(logs.last().endsWith("grouping changed"))
        store.rebuild()
        awaitLogs("map: refresh ", 3)
        assertEquals(1, source.rebuilds)
        assertTrue(logs.any { it.startsWith("aggregates: rebuilt 4 nodes") })
    }

    @Test
    fun failedRefreshKeepsTheSnapshot() {
        store.refresh()
        val first = snapshot()
        source.fail = true
        source.version.value = MapVersion(5, 50, 3_000)
        store.refresh()
        runBlocking { withTimeout(10_000) { store.state.first { it.failed } } }
        assertSame(first, store.state.value.snapshot)
        assertFalse(store.state.value.refreshing)
        source.fail = false
        store.refresh()
        runBlocking { withTimeout(10_000) { store.state.first { !it.failed } } }
        assertEquals(source.version.value, store.state.value.snapshot!!.version)
    }

    @Test
    fun releaseDropsTheSnapshotAndAResultInFlight() {
        store.refresh()
        snapshot()
        store.release()
        assertNull(store.state.value.snapshot)
        // Released while a refresh runs: its result is not kept either.
        source.entered = CompletableDeferred()
        source.gate = CompletableDeferred()
        store.refresh()
        runBlocking { withTimeout(10_000) { source.entered.await() } }
        store.release()
        source.gate!!.complete(Unit)
        awaitLogs("map: refresh ", 2)
        runBlocking { withTimeout(10_000) { store.state.first { !it.refreshing } } }
        assertNull(store.state.value.snapshot)
        // The next open builds a new one, warm from the stored layout.
        store.refresh()
        assertNotNull(snapshot())
        assertTrue(logs.last(), logs.last().endsWith("first open") && " warm start" in logs.last())
    }
}
