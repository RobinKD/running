package com.running.tracker.tracking

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.running.tracker.log.AppLog

/**
 * Reads the phone's hardware step counter and reports steps since the recording started
 * to [TrackingSession]. Low power: the counting is done by a dedicated chip.
 */
class StepCounter(context: Context) : SensorEventListener {

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val sensor: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_STEP_COUNTER)
    private var base = -1f
    private var running = false

    companion object {
        fun hasPermission(context: Context): Boolean =
            Build.VERSION.SDK_INT < Build.VERSION_CODES.Q ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.ACTIVITY_RECOGNITION) ==
                PackageManager.PERMISSION_GRANTED

        fun isAvailable(context: Context): Boolean =
            (context.getSystemService(Context.SENSOR_SERVICE) as SensorManager)
                .getDefaultSensor(Sensor.TYPE_STEP_COUNTER) != null
    }

    /** Returns true if step counting started. */
    fun start(): Boolean {
        if (running) return true
        if (sensor == null) {
            AppLog.i("Steps", "This phone has no step counter; using GPS only")
            return false
        }
        base = -1f
        running = sensorManager.registerListener(this, sensor, SensorManager.SENSOR_DELAY_FASTEST, 0)
        AppLog.i("Steps", if (running) "Step counter started" else "Step counter could not start")
        return running
    }

    /** Asks the sensor to deliver steps it has buffered (they can be held back while the screen is off). */
    fun flush() {
        if (running) sensorManager.flush(this)
    }

    fun stop() {
        if (running) sensorManager.unregisterListener(this)
        running = false
    }

    override fun onSensorChanged(event: SensorEvent) {
        val value = event.values.firstOrNull() ?: return
        if (base < 0f) base = value
        TrackingSession.onSteps((value - base).toInt())
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
}
