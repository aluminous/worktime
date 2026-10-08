package us.alumino.worktime.scan

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.util.Log
import us.alumino.worktime.TAG

/**
 * Tracks the BSSID/RSSI of the currently connected Wi-Fi AP. On API 31+ the
 * BSSID in [NetworkCapabilities.getTransportInfo] is redacted unless the
 * callback is created with [ConnectivityManager.NetworkCallback.FLAG_INCLUDE_LOCATION_INFO]
 * (and the app holds fine location).
 */
class ConnectedBssid(ctx: Context) {

    private val app = ctx.applicationContext
    private val cm = app.getSystemService(ConnectivityManager::class.java)

    @Volatile
    private var latest: Pair<String, Int>? = null
    private var callback: ConnectivityManager.NetworkCallback? = null

    fun start() {
        if (callback != null) return
        val cb = object : ConnectivityManager.NetworkCallback(FLAG_INCLUDE_LOCATION_INFO) {
            override fun onCapabilitiesChanged(network: Network, nc: NetworkCapabilities) {
                latest = (nc.transportInfo as? WifiInfo)?.toPair()
            }

            override fun onLost(network: Network) {
                latest = null
            }
        }
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .build()
        try {
            cm.registerNetworkCallback(request, cb)
            callback = cb
        } catch (e: RuntimeException) {
            Log.e(TAG, "ConnectedBssid: registerNetworkCallback failed", e)
        }
    }

    /**
     * (bssid lowercase, rssi) of the connected AP, or null. Falls back to the
     * deprecated [WifiManager.getConnectionInfo] if the callback has not
     * delivered capabilities yet.
     */
    fun current(): Pair<String, Int>? {
        latest?.let { return it }
        return try {
            @Suppress("DEPRECATION")
            app.getSystemService(WifiManager::class.java)?.connectionInfo?.toPair()
        } catch (_: SecurityException) {
            null
        }
    }

    fun stop() {
        callback?.let {
            try {
                cm.unregisterNetworkCallback(it)
            } catch (_: IllegalArgumentException) {
            }
        }
        callback = null
        latest = null
    }

    private fun WifiInfo.toPair(): Pair<String, Int>? {
        val b = bssid?.lowercase() ?: return null
        if (b == REDACTED_BSSID) return null
        return b to rssi
    }

    private companion object {
        const val REDACTED_BSSID = "02:00:00:00:00:00"
    }
}
