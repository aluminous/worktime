package us.alumino.worktime

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import us.alumino.worktime.data.AppDatabase

const val TAG = "WorkTime"

class App : Application() {

    val db: AppDatabase by lazy { AppDatabase.build(this) }
    val prefs: Prefs by lazy { Prefs(this) }

    override fun onCreate() {
        super.onCreate()
        instance = this
        val channel = NotificationChannel(
            CHANNEL_SCAN,
            "Scan in progress",
            NotificationManager.IMPORTANCE_LOW,
        )
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    companion object {
        const val CHANNEL_SCAN = "slot_scan"

        lateinit var instance: App
            private set
    }
}
