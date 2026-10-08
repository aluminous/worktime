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
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import us.alumino.worktime.App
import us.alumino.worktime.TAG
import us.alumino.worktime.data.ScanEvent
import us.alumino.worktime.data.ScanMatch
import us.alumino.worktime.schedule.AlarmScheduler
import us.alumino.worktime.schedule.SlotSchedule
import java.time.Instant
import java.time.ZoneId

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
        when (action) {
            ACTION_SLOT -> {
                val slotStart = intent?.getLongExtra(EXTRA_SLOT_START_MS, -1L)?.takeIf { it > 0 } ?: now
                // Scans at slotStart + offset min (i.e. at -1, 0, +1 min).
                run = { runLoop(slotStart, slotStart - 60_000L, 60_000L, "") }
            }
            // Same loop compressed: scans at now, now+30s, now+60s.
            ACTION_RUN_NOW -> run = { runLoop(now, now, 30_000L, "runnow:") }
            ACTION_TEST_SCAN -> run = {
                connected.start()
                scanAndRecord(now, 0, "test:")
            }
            else -> {
                Log.w(TAG, "service: unknown action $action")
                stopSelf(startId)
                return START_NOT_STICKY
            }
        }

        acquireWakeLock()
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

    /** Scan i (offset SlotSchedule.OFFSETS[i]) happens at firstScanMs + i * stepMs. */
    private suspend fun runLoop(slotStartMs: Long, firstScanMs: Long, stepMs: Long, prefix: String) {
        connected.start()
        SlotSchedule.OFFSETS.forEachIndexed { i, offset ->
            val wait = firstScanMs + i * stepMs - System.currentTimeMillis()
            if (wait > 0) delay(wait)
            scanAndRecord(slotStartMs, offset, prefix)
        }
    }

    private suspend fun scanAndRecord(slotStartMs: Long, offsetMin: Int, prefix: String) {
        val targets = App.instance.locations.targets()
        val outcome = scanner.scanOnce()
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
        App.instance.db.scanEventDao().insertWithMatches(event, rows)
        Log.i(
            TAG,
            "scan slot=${Instant.ofEpochMilli(slotStartMs)} off=$offsetMin source=$source " +
                "n=${outcome.networks.size} targets=${targets.size} " +
                "matched=${matches.map { "${it.locationId}:${it.via}:${it.rssi}" }} " +
                "rssi=${best?.rssi} age=${best?.ageMs} connected=$conn",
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

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "WorkTime:slot")
            .apply {
                setReferenceCounted(false)
                acquire(WAKE_LOCK_TIMEOUT_MS)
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

        private const val NOTIF_ID = 42
        private const val WAKE_LOCK_TIMEOUT_MS = 4 * 60_000L

        fun slotIntent(ctx: Context, slotStartMs: Long): Intent =
            Intent(ctx, SlotScanService::class.java)
                .setAction(ACTION_SLOT)
                .putExtra(EXTRA_SLOT_START_MS, slotStartMs)

        /**
         * Starts a compressed slot run (3 scans over 60 s). Returns false (and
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
