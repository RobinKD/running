package com.running.tracker.tracking

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.running.tracker.MainActivity
import com.running.tracker.R
import com.running.tracker.log.AppLog
import com.running.tracker.settings.Settings
import com.running.tracker.ui.Fmt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Foreground service that keeps GPS running while the screen is off. */
class TrackingService : Service() {

    companion object {
        private const val ACTION_START = "com.running.tracker.START"
        private const val CHANNEL_ID = "recording"
        private const val NOTIFICATION_ID = 1
        private const val TAG = "Service"

        fun start(context: Context) {
            val intent = Intent(context, TrackingService::class.java).setAction(ACTION_START)
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, TrackingService::class.java))
        }
    }

    private lateinit var locationManager: LocationManager
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var updating = false
    private var voice: VoiceCoach? = null
    private var steps: StepCounter? = null

    // All four callbacks are overridden: on Android 10 and lower they are abstract.
    private val listener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            TrackingSession.onLocation(location)
        }

        @Deprecated("Deprecated in Android API")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
        override fun onProviderEnabled(provider: String) {
            AppLog.i(TAG, "Location turned on")
            TrackingSession.setLocationEnabled(true)
        }

        override fun onProviderDisabled(provider: String) {
            AppLog.w(TAG, "Location turned off in the phone settings")
            TrackingSession.setLocationEnabled(false)
        }
    }

    override fun onCreate() {
        super.onCreate()
        locationManager = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_START) {
            val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
            } else 0
            ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification("Starting GPS…"), type)
            AppLog.i(TAG, "Foreground service started")
            startLocationUpdates()
            startStepCounter()
            if (voice == null) voice = VoiceCoach(this)
            startNotificationUpdates()
        }
        return START_NOT_STICKY
    }

    @SuppressLint("MissingPermission")
    private fun startLocationUpdates() {
        if (updating) return
        try {
            val interval = Settings.current.gpsIntervalMs
            locationManager.requestLocationUpdates(
                LocationManager.GPS_PROVIDER, interval, 0f, listener, Looper.getMainLooper(),
            )
            updating = true
            AppLog.i(TAG, "GPS updates every ${interval / 1000.0} s")
            val enabled = locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER)
            TrackingSession.setLocationEnabled(enabled)
            if (!enabled) AppLog.w(TAG, "GPS is turned off in the phone settings")
        } catch (e: SecurityException) {
            AppLog.e(TAG, "No location permission, stopping", e)
            stopSelf()
        } catch (e: IllegalArgumentException) {
            AppLog.e(TAG, "This device has no GPS provider", e)
            stopSelf()
        }
    }

    private fun startStepCounter() {
        if (steps != null) return
        val wanted = Settings.current.useStepCounter && TrackingSession.state.value.type != com.running.tracker.model.ActivityType.RIDE
        if (!wanted) {
            TrackingSession.setStepsActive(false)
            return
        }
        if (!StepCounter.hasPermission(this)) {
            AppLog.i("Steps", "No physical activity permission; using GPS only")
            TrackingSession.setStepsActive(false)
            return
        }
        val counter = StepCounter(this)
        val ok = counter.start()
        TrackingSession.setStepsActive(ok)
        if (ok) steps = counter
    }

    @SuppressLint("MissingPermission")
    private fun startNotificationUpdates() {
        val manager = getSystemService(NotificationManager::class.java)
        scope.launch {
            var ticks = 0
            while (isActive) {
                val s = TrackingSession.state.value
                if (s.status != TrackingSession.Status.IDLE) {
                    ticks++
                    steps?.flush() // get steps held back while the screen is off
                    voice?.onTick(s)
                    if (ticks % 5 == 0) {
                        val paused = when {
                            !s.locationEnabled -> " · Location is off"
                            s.status == TrackingSession.Status.PAUSED -> " · Paused"
                            s.autoPaused -> " · Auto-paused"
                            else -> ""
                        }
                        val text = "${Fmt.distance(s.distanceM)} · ${Fmt.duration(s.elapsedMs())}$paused"
                        manager.notify(NOTIFICATION_ID, buildNotification(text))
                    }
                    // Every minute, write a GPS health line to the log.
                    if (ticks % 60 == 0) {
                        AppLog.d(
                            "GPS",
                            "${Fmt.distance(s.distanceM)}, accuracy ${s.lastAccuracy?.toInt() ?: "-"} m, " +
                                "speed ${"%.1f".format(java.util.Locale.US, s.currentSpeedMps ?: 0.0)} m/s, " +
                                "distance from ${s.source.label}, steps ${if (s.stepsActive) s.steps.toString() else "off"}. " +
                                TrackingSession.gpsSummary(s),
                        )
                    }
                }
                delay(1_000)
            }
        }
    }

    private fun buildNotification(text: String): Notification {
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_route)
            .setContentTitle("Recording activity")
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    private fun createChannel() {
        val channel = NotificationChannel(CHANNEL_ID, "Recording", NotificationManager.IMPORTANCE_LOW)
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        AppLog.i(TAG, "App swiped away from recent apps; service keeps running")
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        AppLog.i(TAG, "Foreground service stopped")
        if (updating) locationManager.removeUpdates(listener)
        updating = false
        steps?.stop()
        steps = null
        voice?.shutdown()
        voice = null
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
