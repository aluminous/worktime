package us.alumino.worktime.scan

import android.Manifest
import android.app.Notification
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.LocationManager
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.room.withTransaction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import us.alumino.worktime.App
import us.alumino.worktime.TAG
import us.alumino.worktime.data.ScanEvent
import us.alumino.worktime.data.ScanMatch
import us.alumino.worktime.data.Sighting
import us.alumino.worktime.data.Sightings
import us.alumino.worktime.map.Aggregates
import us.alumino.worktime.schedule.AlarmScheduler
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

/**
 * Location-type foreground service that performs the scans of one slot (or a
 * compressed "run now" / single "test" scan), writes one [ScanEvent] per scan,
 * re-arms the next alarm and stops itself. Holds a partial wake lock while running.
 */
class SlotScanService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    // Touched on the main thread only (onStartCommand / finish block).
    private var job: Job? = null
    private var lastStartId = 0
    private var wakeLock: PowerManager.WakeLock? = null

    private lateinit var scanner: WifiScanner
    private lateinit var connected: ConnectedBssid

    override fun onCreate() {
        super.onCreate()
        scanner = WifiScanner(this)
        connected = ConnectedBssid(this)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        // Must come first: every startForegroundService() needs a matching startForeground().
        try {
            startForeground(NOTIF_ID, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        } catch (e: Exception) {
            Log.e(TAG, "service: startForeground failed", e)
            if (job?.isActive != true) stopSelf()
            return START_NOT_STICKY
        }

        val action = intent?.action
        if (job?.isActive == true) {
            Log.i(TAG, "service: busy; ignoring $action")
            return START_NOT_STICKY
        }
        val now = System.currentTimeMillis()
        val run: suspend () -> Unit
        // Epoch ms of the last scan of this run; sizes the wake lock.
        val lastScanMs: Long
        when (action) {
            ACTION_SLOT -> {
                val slotStart = intent?.getLongExtra(EXTRA_SLOT_START_MS, -1L)?.takeIf { it > 0 } ?: now
                val offsets = intent?.getIntArrayExtra(EXTRA_OFFSETS)?.sorted()?.takeIf { it.isNotEmpty() }
                    ?: App.instance.prefs.scanPattern.offsets
                // Scans at slotStart + offset min for each offset.
                val scans = offsets.map { it to slotStart + it * 60_000L }
                lastScanMs = scans.last().second
                run = { runLoop(slotStart, scans, "") }
            }
            // Same pattern compressed: scans at now, now+30s, ... (one per offset).
            ACTION_RUN_NOW -> {
                val scans = App.instance.prefs.scanPattern.offsets
                    .mapIndexed { i, offset -> offset to now + i * RUN_NOW_STEP_MS }
                lastScanMs = scans.last().second
                run = { runLoop(now, scans, "runnow:") }
            }
            ACTION_TEST_SCAN -> {
                lastScanMs = now
                run = {
                    connected.start()
                    scanAndRecord(now, 0, "test:")
                }
            }
            else -> {
                Log.w(TAG, "service: unknown action $action")
                stopSelf(startId)
                return START_NOT_STICKY
            }
        }

        acquireWakeLock(maxOf(0L, lastScanMs - now) + WAKE_LOCK_MARGIN_MS)
        Log.i(TAG, "service: start $action")
        job = scope.launch {
            try {
                run()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "service: $action failed", e)
            } finally {
                withContext(NonCancellable + Dispatchers.Main) { finishRun() }
            }
        }
        return START_NOT_STICKY
    }

    /** [scans] = (offset min recorded, epoch ms to scan at), ascending by time. */
    private suspend fun runLoop(slotStartMs: Long, scans: List<Pair<Int, Long>>, prefix: String) {
        connected.start()
        scans.forEach { (offset, atMs) ->
            val wait = atMs - System.currentTimeMillis()
            if (wait > 0) delay(wait)
            scanAndRecord(slotStartMs, offset, prefix)
        }
    }

    private suspend fun scanAndRecord(slotStartMs: Long, offsetMin: Int, prefix: String) {
        val targets = App.instance.locations.targets()
        // Read in parallel with the scan (it finishes well within the scan time).
        val pressure = scope.async { Barometer.read(this@SlotScanService) }
        val outcome = scanner.scanOnce()
        val pressureHpa = pressure.await()
        val conn = connected.current()
        val matches = Matcher.evaluate(targets, conn, outcome.networks)
        val best = matches.maxByOrNull { it.rssi }
        val scannedAt = System.currentTimeMillis()
        val source = prefix + outcome.source +
            if (matches.any { it.via == "connected" }) "+connected" else ""
        val event = ScanEvent(
            slotStartMs = slotStartMs,
            offsetMin = offsetMin,
            scannedAtMs = scannedAt,
            localDate = Instant.ofEpochMilli(slotStartMs).atZone(ZoneId.systemDefault())
                .toLocalDate().toString(),
            matched = matches.isNotEmpty(),
            rssi = best?.rssi,
            source = source,
            resultCount = outcome.networks.size,
            ageMs = best?.ageMs,
            pressureHpa = pressureHpa,
        )
        val rows = matches.map {
            ScanMatch(
                eventId = 0,
                locationId = it.locationId,
                bssid = it.bssid,
                rssi = it.rssi,
                via = it.via,
                ageMs = it.ageMs,
            )
        }
        // Every network seen (not only designated ones); feeds "seen in x of y slots" and the map.
        // distinctBy guards the (eventId, bssid) key; networks are strongest-first, so it keeps the best.
        val sightings = outcome.networks.distinctBy { it.bssid }.map {
            Sighting(
                eventId = 0,
                bssid = it.bssid,
                ssid = it.ssid,
                rssi = it.rssi,
                ageMs = it.ageMs,
                frequencyMhz = it.frequencyMhz,
                channelWidthMhz = it.channelWidthMhz,
            )
        }
        val db = App.instance.db
        val prefs = App.instance.prefs
        // The map's long-term aggregates move with the sightings, in the same transaction.
        val (nodeAggs, pairAggs) = Aggregates.scan(scannedAt, sightings)
        // Pruning scans whole tables, so at most once a day (with the first scan after that).
        val pruneDue = Aggregates.pruneDue(prefs.aggregatesPrunedAtMs, scannedAt)
        var aggMs = 0L
        var pruneMs = 0L
        var prunedNodes = 0
        var prunedPairs = 0
        db.withTransaction {
            db.scanEventDao().insertWithMatches(event, rows, sightings)
            db.sightingDao().pruneBefore(Sightings.windowStartMs())
            val start = SystemClock.elapsedRealtime()
            db.aggregateDao().record(nodeAggs, pairAggs)
            aggMs = SystemClock.elapsedRealtime() - start
            if (pruneDue) {
                prunedNodes = db.aggregateDao().pruneBefore(Aggregates.ttlStartMs(scannedAt))
                prunedPairs = db.aggregateDao().prunePairsSeenOnce(Aggregates.pairOnceTtlStartMs(scannedAt))
                pruneMs = SystemClock.elapsedRealtime() - start - aggMs
            }
        }
        if (pruneDue) prefs.aggregatesPrunedAtMs = scannedAt
        Log.i(TAG, "aggregates: ${nodeAggs.size} nodes, ${pairAggs.size} pairs in $aggMs ms")
        if (prunedNodes > 0 || prunedPairs > 0) {
            Log.i(TAG, "aggregates: pruned $prunedNodes nodes, $prunedPairs once-seen pairs in $pruneMs ms")
        }
        Log.i(
            TAG,
            "scan slot=${Instant.ofEpochMilli(slotStartMs)} off=$offsetMin source=$source " +
                "n=${outcome.networks.size} targets=${targets.size} " +
                "matched=${matches.map { "${it.locationId}:${it.via}:${it.rssi}" }} " +
                "rssi=${best?.rssi} age=${best?.ageMs} connected=$conn sightings=${sightings.size} " +
                "p=${pressureHpa?.let { "%.1f".format(Locale.ROOT, it) }}",
        )
    }

    /** Runs on the main thread after a run ends (normally or not). */
    private fun finishRun() {
        AlarmScheduler.ensureNextAlarm(this)
        connected.stop()
        releaseWakeLock()
        Log.i(TAG, "service: done; stopping")
        // Covers any intents that were ignored while busy.
        stopSelf(lastStartId)
    }

    override fun onDestroy() {
        scope.cancel()
        connected.stop()
        releaseWakeLock()
        super.onDestroy()
    }

    private fun acquireWakeLock(timeoutMs: Long) {
        if (wakeLock?.isHeld == true) return
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "WorkTime:slot")
            .apply {
                setReferenceCounted(false)
                acquire(timeoutMs)
            }
    }

    private fun releaseWakeLock() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
    }

    private fun buildNotification(): Notification =
        Notification.Builder(this, App.CHANNEL_SCAN)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("WorkTime")
            .setContentText("Scanning Wi-Fi…")
            .setOngoing(true)
            .build()

    companion object {
        const val ACTION_SLOT = "us.alumino.worktime.action.SLOT"
        const val ACTION_RUN_NOW = "us.alumino.worktime.action.RUN_NOW"
        const val ACTION_TEST_SCAN = "us.alumino.worktime.action.TEST_SCAN"
        const val EXTRA_SLOT_START_MS = AlarmScheduler.EXTRA_SLOT_START_MS
        const val EXTRA_OFFSETS = AlarmScheduler.EXTRA_OFFSETS

        private const val NOTIF_ID = 42
        /** Wake lock = time until the last scheduled scan + this (covers the last scan itself). */
        private const val WAKE_LOCK_MARGIN_MS = 2 * 60_000L
        private const val RUN_NOW_STEP_MS = 30_000L

        fun slotIntent(ctx: Context, slotStartMs: Long, offsets: List<Int>): Intent =
            Intent(ctx, SlotScanService::class.java)
                .setAction(ACTION_SLOT)
                .putExtra(EXTRA_SLOT_START_MS, slotStartMs)
                .putExtra(EXTRA_OFFSETS, offsets.toIntArray())

        /**
         * Starts a compressed slot run (one scan per pattern offset, 30 s apart). Returns false (and
         * starts nothing) if fine location is missing or location is off, or if the
         * system refuses the FGS start. Intended to be called from the foreground UI.
         */
        fun startRunNow(ctx: Context): Boolean = start(ctx, ACTION_RUN_NOW)

        /** Starts a single test scan (one row, source "test:..."). Same rules as [startRunNow]. */
        fun startTestScan(ctx: Context): Boolean = start(ctx, ACTION_TEST_SCAN)

        private fun start(ctx: Context, action: String): Boolean {
            if (ctx.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) !=
                PackageManager.PERMISSION_GRANTED
            ) {
                Log.w(TAG, "service: not starting $action (no fine location)")
                return false
            }
            if (ctx.getSystemService(LocationManager::class.java)?.isLocationEnabled != true) {
                Log.w(TAG, "service: not starting $action (location off)")
                return false
            }
            return try {
                ctx.startForegroundService(Intent(ctx, SlotScanService::class.java).setAction(action))
                true
            } catch (e: Exception) {
                Log.e(TAG, "service: startForegroundService($action) failed", e)
                false
            }
        }
    }
}
