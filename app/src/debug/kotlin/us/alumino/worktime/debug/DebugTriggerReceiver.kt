package us.alumino.worktime.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.room.withTransaction
import kotlinx.coroutines.launch
import us.alumino.worktime.App
import us.alumino.worktime.TAG
import us.alumino.worktime.data.ScanEvent
import us.alumino.worktime.data.Sighting
import us.alumino.worktime.map.Aggregates
import us.alumino.worktime.map.LayoutStore
import us.alumino.worktime.scan.SlotScanService
import us.alumino.worktime.ui.map.MapTour
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * Debug-only, exported. Compressed slot run:
 *   adb shell am broadcast -n us.alumino.worktime.debug/us.alumino.worktime.debug.DebugTriggerReceiver
 * Single test scan:
 *   adb shell am broadcast -n us.alumino.worktime.debug/us.alumino.worktime.debug.DebugTriggerReceiver --ez test true
 * Aggregate-update benchmark (a synthetic scan of `n` networks, rolled back; nothing is kept):
 *   adb shell am broadcast -n us.alumino.worktime.debug/us.alumino.worktime.debug.DebugTriggerReceiver --ei bench 50
 * Replace the map data with a [SyntheticWorld] preset (small / real / year; emulator only):
 *   adb shell am broadcast -n us.alumino.worktime.debug/us.alumino.worktime.debug.DebugTriggerReceiver --es seed real
 * Camera tour of the open map ([MapTour]; logs draw times):
 *   adb shell am broadcast -n us.alumino.worktime.debug/us.alumino.worktime.debug.DebugTriggerReceiver --ez tour true
 * Starting the FGS from the background requires the battery-optimization exemption
 * (or the app in the foreground) plus "Allow all the time" location.
 */
class DebugTriggerReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val bench = intent.getIntExtra("bench", 0)
        val seed = intent.getStringExtra("seed")
        if (bench >= 2 || seed != null) {
            val pending = goAsync()
            App.instance.appScope.launch {
                try {
                    if (seed != null) seed(context, seed) else benchmark(bench)
                } catch (e: Exception) {
                    Log.e(TAG, "debug: failed", e)
                } finally {
                    pending.finish()
                }
            }
            return
        }
        if (intent.getBooleanExtra("tour", false)) {
            Log.i(TAG, "debug tour: ${if (MapTour.request()) "started" else "no map open"}")
            return
        }
        val test = intent.getBooleanExtra("test", false)
        val ok = if (test) SlotScanService.startTestScan(context) else SlotScanService.startRunNow(context)
        Log.i(TAG, "debug trigger: ${if (test) "test scan" else "run now"} started=$ok")
    }

    private class Rollback : RuntimeException()

    /** Times recording one synthetic [n]-network scan (n(n−1)/2 pair upserts), then rolls it back. */
    private suspend fun benchmark(n: Int) {
        val now = System.currentTimeMillis()
        val sightings = (0 until n).map {
            Sighting(0, "fe:ed:00:00:%02x:%02x".format(it / 256, it % 256), "", -40 - it % 50, 0, 5180, 80)
        }
        val (nodes, pairs) = Aggregates.scan(now, sightings)
        val db = App.instance.db
        var ms = 0L
        try {
            db.withTransaction {
                val start = SystemClock.elapsedRealtime()
                db.aggregateDao().record(nodes, pairs)
                db.aggregateDao().record(nodes, pairs) // second pass: every row takes the UPDATE branch
                ms = SystemClock.elapsedRealtime() - start
                throw Rollback()
            }
        } catch (_: Rollback) {
        }
        Log.i(TAG, "debug bench: ${nodes.size} nodes, ${pairs.size} pairs, insert + update in $ms ms (rolled back)")
    }

    /**
     * True only on the Android emulator: both the ranchu / goldfish board and the qemu
     * property. Seeding replaces data, so it must never run on a real phone.
     */
    private fun isEmulator(): Boolean {
        fun prop(name: String) = try {
            ProcessBuilder("getprop", name).start().inputStream.bufferedReader().use { it.readText().trim() }
        } catch (e: Exception) {
            ""
        }
        return Build.HARDWARE in setOf("ranchu", "goldfish") && (prop("ro.kernel.qemu") == "1" || prop("ro.boot.qemu") == "1")
    }

    /**
     * Replaces the map aggregates with the [SyntheticWorld] preset [name], moved in time so
     * its last day is yesterday; adds its last scan as the latest scan event (the map's
     * "seen in last scan" rings), points Home and Work at its designated BSSIDs and clears
     * the stored layout so the next open is a cold start. Other data stays.
     */
    private suspend fun seed(context: Context, name: String) {
        if (!isEmulator()) {
            Log.w(TAG, "debug seed: refused, not an emulator (hardware ${Build.HARDWARE})")
            return
        }
        val preset = SyntheticWorld.Preset.entries.find { it.name.equals(name, ignoreCase = true) }
        if (preset == null) {
            Log.w(TAG, "debug seed: unknown preset '$name' (${SyntheticWorld.Preset.entries.joinToString { it.name.lowercase() }})")
            return
        }
        val start = SystemClock.elapsedRealtime()
        val zone = ZoneId.systemDefault()
        val lastDay = (preset.days - 1).let { it + 2 * (it / 5) }
        val startMs = LocalDate.now(zone).minusDays(lastDay + 1L).atStartOfDay(zone).toInstant().toEpochMilli()
        val world = SyntheticWorld.generate(preset, startMs = startMs)
        val (nodes, pairs) = Aggregates.fromRows(world.rows)
        val lastId = world.rows.last().eventId
        val last = world.rows.filter { it.eventId == lastId }
        val at = last.first()
        val event = ScanEvent(
            slotStartMs = at.slotStartMs,
            offsetMin = ((at.scannedAtMs - at.slotStartMs) / 60_000).toInt(),
            scannedAtMs = at.scannedAtMs,
            localDate = Instant.ofEpochMilli(at.slotStartMs).atZone(zone).toLocalDate().toString(),
            matched = false,
            rssi = null,
            source = at.source,
            resultCount = last.size,
            ageMs = null,
        )
        val sightings = last.map { Sighting(0, it.bssid, it.ssid, it.rssi, it.ageMs, it.frequencyMhz, it.channelWidthMhz) }
        val db = App.instance.db
        db.withTransaction {
            db.aggregateDao().replaceAll(nodes, pairs)
            db.scanEventDao().insertWithMatches(event, emptyList(), sightings)
        }
        val repo = App.instance.locations
        val existing = db.locationDao().all()
        for ((location, bssids) in listOf("Home" to world.home, "Work" to world.work)) {
            val id = existing.firstOrNull { it.location.name == location }?.location?.id ?: repo.add(location)
            repo.setBssids(id, bssids.toSet())
        }
        LayoutStore(context).clear()
        Log.i(
            TAG,
            "debug seed: ${preset.name.lowercase()} · ${world.rows.distinctBy { it.eventId }.size} scans, " +
                "${nodes.size} nodes, ${pairs.size} pairs in ${SystemClock.elapsedRealtime() - start} ms",
        )
    }
}
