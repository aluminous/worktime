package us.alumino.worktime.scan

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.wifi.WifiManager
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import us.alumino.worktime.TAG

/** One-shot Wi-Fi scan. Shared by the slot service and the BSSID picker. */
class WifiScanner(ctx: Context) {

    /** Plain data (no Android types) so [Matcher] is unit-testable. */
    data class Network(
        /** Lowercase. */
        val bssid: String,
        /** "" for hidden networks. */
        val ssid: String,
        val rssi: Int,
        /** Age of the result relative to now (ms). */
        val ageMs: Long,
    )

    data class ScanOutcome(
        /** Sorted by rssi, strongest first. */
        val networks: List<Network>,
        /** "scan" | "cached" | "timeout" | "failed:<msg>". */
        val source: String,
        val startScanOk: Boolean,
    )

    private val app = ctx.applicationContext
    private val wifi = app.getSystemService(WifiManager::class.java)

    /**
     * Requests a scan and waits up to [timeoutMs] for fresh results. If the scan
     * request is refused (throttled, Doze, Wi-Fi off) the OS's cached results are
     * returned with source "cached"; on timeout the cached results are returned
     * with source "timeout". Callers must still apply an age cut-off.
     */
    suspend fun scanOnce(timeoutMs: Long = 15_000): ScanOutcome {
        val done = CompletableDeferred<Boolean>()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                done.complete(intent.getBooleanExtra(WifiManager.EXTRA_RESULTS_UPDATED, false))
            }
        }
        var registered = false
        var startOk = false
        try {
            app.registerReceiver(
                receiver,
                IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION),
                Context.RECEIVER_NOT_EXPORTED,
            )
            registered = true
            @Suppress("DEPRECATION")
            startOk = wifi.startScan()
            val source = if (!startOk) {
                "cached"
            } else {
                when (withTimeoutOrNull(timeoutMs) { done.await() }) {
                    true -> "scan"
                    false -> "cached"
                    null -> "timeout"
                }
            }
            val networks = readResults()
            Log.i(TAG, "scanOnce: startScan=$startOk source=$source n=${networks.size}")
            return ScanOutcome(networks, source, startOk)
        } catch (e: SecurityException) {
            Log.e(TAG, "scanOnce: SecurityException", e)
            return ScanOutcome(emptyList(), "failed:${e.message ?: "SecurityException"}", startOk)
        } finally {
            if (registered) {
                try {
                    app.unregisterReceiver(receiver)
                } catch (_: IllegalArgumentException) {
                }
            }
        }
    }

    private fun readResults(): List<Network> {
        val nowMs = SystemClock.elapsedRealtime()
        return wifi.scanResults.orEmpty()
            .mapNotNull { r ->
                val bssid = r.BSSID?.lowercase() ?: return@mapNotNull null
                @Suppress("DEPRECATION")
                val ssid = r.SSID.orEmpty().let { if (it == WifiManager.UNKNOWN_SSID) "" else it }
                Network(
                    bssid = bssid,
                    ssid = ssid,
                    rssi = r.level,
                    // ScanResult.timestamp is microseconds since boot.
                    ageMs = nowMs - r.timestamp / 1000L,
                )
            }
            .sortedByDescending { it.rssi }
    }
}
