package us.alumino.worktime.scan

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/** One-shot barometer reading. */
object Barometer {
    /**
     * Returns the first [Sensor.TYPE_PRESSURE] value (hPa), or null if the device has
     * no barometer or no reading arrives within [timeoutMs]. Always unregisters.
     */
    suspend fun read(ctx: Context, timeoutMs: Long = 800): Float? {
        val sm = ctx.getSystemService(SensorManager::class.java) ?: return null
        val sensor = sm.getDefaultSensor(Sensor.TYPE_PRESSURE) ?: return null
        return withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine<Float?> { cont ->
                val listener = object : SensorEventListener {
                    override fun onSensorChanged(event: SensorEvent) {
                        sm.unregisterListener(this)
                        if (cont.isActive) cont.resume(event.values[0])
                    }

                    override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) {}
                }
                cont.invokeOnCancellation { sm.unregisterListener(listener) }
                if (!sm.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_FASTEST)) {
                    if (cont.isActive) cont.resume(null)
                }
            }
        }
    }
}
