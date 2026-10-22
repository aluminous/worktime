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

const val TAG = "WorkTime"

class App : Application() {

    val db: AppDatabase by lazy { AppDatabase.build(this) }
    val prefs: Prefs by lazy { Prefs(this) }
    val locations: LocationRepository by lazy { LocationRepository(this, db, prefs) }

    /** Process-lifetime scope for fire-and-forget background work. */
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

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

    companion object {
        const val CHANNEL_SCAN = "slot_scan"

        lateinit var instance: App
            private set
    }
}
