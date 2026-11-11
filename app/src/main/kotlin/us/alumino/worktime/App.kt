package us.alumino.worktime

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import us.alumino.worktime.data.AppDatabase
import us.alumino.worktime.data.LocationRepository
import us.alumino.worktime.map.Aggregates
import us.alumino.worktime.map.AppMapSource
import us.alumino.worktime.map.MapStore

const val TAG = "WorkTime"

class App : Application() {

    val db: AppDatabase by lazy { AppDatabase.build(this) }
    val prefs: Prefs by lazy { Prefs(this) }
    val locations: LocationRepository by lazy { LocationRepository(this, db, prefs) }

    /** Process-lifetime scope for fire-and-forget background work. */
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** The map's snapshot and its background refreshes (MapScreen). */
    val mapStore: MapStore by lazy { MapStore(AppMapSource(this), appScope) }

    override fun onCreate() {
        super.onCreate()
        instance = this
        val channel = NotificationChannel(
            CHANNEL_SCAN,
            "Scan in progress",
            NotificationManager.IMPORTANCE_LOW,
        )
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        appScope.launch {
            try {
                locations.ensureSeeded()
            } catch (e: Exception) {
                Log.e(TAG, "locations: seeding failed", e)
            }
            if (!prefs.aggregatesSeeded) {
                try {
                    val (nodes, pairs) = Aggregates.rebuild(db)
                    prefs.aggregatesSeeded = true
                    Log.i(TAG, "aggregates: seeded $nodes nodes, $pairs pairs")
                } catch (e: Exception) {
                    Log.e(TAG, "aggregates: seeding failed", e)
                }
            }
        }
    }

    /**
     * In the background and asked for memory: drop the map snapshot (tens of MB with a
     * large map). Not on UI_HIDDEN, so switching apps briefly keeps the instant reopen.
     */
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_BACKGROUND) mapStore.release()
    }

    companion object {
        const val CHANNEL_SCAN = "slot_scan"

        lateinit var instance: App
            private set
    }
}
