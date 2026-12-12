package com.running.tracker.tracking

import android.location.Location
import com.running.tracker.log.AppLog
import com.running.tracker.model.ActivityType
import com.running.tracker.model.TrackPoint
import com.running.tracker.settings.Settings
import com.running.tracker.stats.ElevationGain
import com.running.tracker.stats.Geo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale
import kotlin.math.max

/** In-memory state of the recording in progress. Shared by the service and the UI. */
object TrackingSession {

    private const val TAG = "Session"

    enum class Status { IDLE, RECORDING, PAUSED }

    /** Counters that explain what the GPS filter did; shown in the diagnostics card and the log. */
    data class GpsStats(
        val received: Int = 0,
        val kept: Int = 0,
        val rejectedAccuracy: Int = 0,
        val stationary: Int = 0,
        val outliers: Int = 0,
        val lastFixAt: Long = 0L,
        val longestGapMs: Long = 0L,
    )

    data class State(
        val status: Status = Status.IDLE,
        val type: ActivityType = ActivityType.RUN,
        val startTime: Long = 0L,
        val accumulatedMs: Long = 0L,
        val resumedAt: Long = 0L,
        /** When auto-pause kicked in (0 = not auto-paused). Only meaningful while RECORDING. */
        val autoPausedSince: Long = 0L,
        val distanceM: Double = 0.0,
        val elevationGainM: Double = 0.0,
        val currentSpeedMps: Double? = null,
        val lastAccuracy: Float? = null,
        val locationEnabled: Boolean = true,
        val pointCount: Int = 0,
        val gps: GpsStats = GpsStats(),
    ) {
        val autoPaused: Boolean get() = status == Status.RECORDING && autoPausedSince > 0L

        /** Time spent recording, excluding manual and automatic pauses. */
        fun elapsedMs(now: Long = System.currentTimeMillis()): Long = when (status) {
            Status.RECORDING -> accumulatedMs + (now - resumedAt) -
                (if (autoPausedSince > 0L) now - autoPausedSince else 0L)
            else -> accumulatedMs
        }
    }

    class Finished(
        val type: ActivityType,
        val startTime: Long,
        val endTime: Long,
        val points: List<TrackPoint>,
    )

    private const val GAP_WARNING_MS = 15_000L
    private const val AUTO_PAUSE_AFTER_MS = 5_000L
    private const val SPEED_SMOOTHING = 0.3

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private val points = ArrayList<TrackPoint>()
    private var segment = 0
    private var elevation = ElevationGain()
    private var filter = GpsFilter.forActivity(ActivityType.RUN)
    private var poorAccuracy = false
    private var inOutlierStreak = false
    private var stoppedSince = 0L

    @Synchronized
    fun start(type: ActivityType) {
        points.clear()
        segment = 0
        poorAccuracy = false
        inOutlierStreak = false
        stoppedSince = 0L
        elevation = ElevationGain()
        filter = GpsFilter.forActivity(type)
        val now = System.currentTimeMillis()
        _state.value = State(status = Status.RECORDING, type = type, startTime = now, resumedAt = now)
        AppLog.setRecording(true)
        AppLog.i(TAG, "Recording started (${type.label})")
    }

    @Synchronized
    fun pause() {
        val s = _state.value
        if (s.status != Status.RECORDING) return
        _state.value = s.copy(
            status = Status.PAUSED,
            accumulatedMs = s.elapsedMs(),
            autoPausedSince = 0L,
            currentSpeedMps = null,
        )
        AppLog.i(TAG, "Paused at ${km(s.distanceM)}")
    }

    @Synchronized
    fun resume() {
        val s = _state.value
        if (s.status != Status.PAUSED) return
        segment++ // no distance across a manual pause: you may have moved
        filter.reset()
        stoppedSince = 0L
        _state.value = s.copy(status = Status.RECORDING, resumedAt = System.currentTimeMillis())
        AppLog.i(TAG, "Resumed")
    }

    @Synchronized
    fun finish(): Finished? {
        val s = _state.value
        if (s.status == Status.IDLE) return null
        val result = Finished(s.type, s.startTime, System.currentTimeMillis(), points.toList())
        AppLog.i(TAG, "Recording finished: ${km(s.distanceM)}, ${s.elapsedMs() / 1000} s, ${gpsSummary(s)}")
        points.clear()
        _state.value = State()
        AppLog.setRecording(false)
        return result
    }

    @Synchronized
    fun setLocationEnabled(enabled: Boolean) {
        val s = _state.value
        if (s.locationEnabled != enabled) _state.value = s.copy(locationEnabled = enabled)
    }

    fun gpsSummary(s: State = _state.value): String = with(s.gps) {
        "GPS fixes received $received, kept $kept, rejected: accuracy $rejectedAccuracy, " +
            "standing still $stationary, outliers $outliers; longest gap ${longestGapMs / 1000} s"
    }

    @Synchronized
    fun onLocation(loc: Location) {
        var s = _state.value
        val acc = if (loc.hasAccuracy()) loc.accuracy else null
        if (s.status != Status.RECORDING) {
            _state.value = s.copy(lastAccuracy = acc, locationEnabled = true)
            return
        }

        val now = System.currentTimeMillis()
        var gps = s.gps
        val gap = if (gps.lastFixAt > 0) now - gps.lastFixAt else 0L
        if (gap > GAP_WARNING_MS) {
            AppLog.w("GPS", "Fix back after ${gap / 1000} s without any location update")
        }
        gps = gps.copy(received = gps.received + 1, lastFixAt = now, longestGapMs = max(gps.longestGapMs, gap))

        // 1. Accuracy filter (threshold from settings).
        val maxAccuracy = Settings.current.maxAccuracyM.toFloat()
        if (acc == null || acc > maxAccuracy) {
            if (!poorAccuracy) {
                poorAccuracy = true
                AppLog.w("GPS", "Accuracy too low (${acc?.toInt() ?: "unknown"} m > ${maxAccuracy.toInt()} m), ignoring fixes")
            }
            _state.value = s.copy(
                lastAccuracy = acc,
                locationEnabled = true,
                gps = gps.copy(rejectedAccuracy = gps.rejectedAccuracy + 1),
            )
            return
        }
        if (poorAccuracy) {
            poorAccuracy = false
            AppLog.i("GPS", "Accuracy OK again (${acc.toInt()} m)")
        }

        // 2. Kalman filter + Doppler-based standing-still detection.
        val out = filter.process(loc, acc)
        if (out.outlier) {
            if (!inOutlierStreak) {
                inOutlierStreak = true
                AppLog.w("GPS", "Ignoring fixes far from the expected position (accuracy ${acc.toInt()} m)")
            }
            _state.value = s.copy(lastAccuracy = acc, locationEnabled = true, gps = gps.copy(outliers = gps.outliers + 1))
            return
        }
        inOutlierStreak = false

        val alt = if (loc.hasAltitude()) loc.altitude else null
        val smoothedSpeed = (s.currentSpeedMps ?: out.speedMps) * (1 - SPEED_SMOOTHING) + out.speedMps * SPEED_SMOOTHING

        if (!out.moving) {
            gps = gps.copy(stationary = gps.stationary + 1)
            // Keep a start point so the track and stats start where you are.
            if (points.isEmpty()) addPoint(TrackPoint(out.lat, out.lon, alt, now, acc, segment), gps)
            if (stoppedSince == 0L) stoppedSince = now
            s = _state.value
            if (Settings.current.autoPause && !s.autoPaused && now - stoppedSince >= AUTO_PAUSE_AFTER_MS) {
                s = s.copy(autoPausedSince = max(stoppedSince, s.resumedAt))
                AppLog.i(TAG, "Auto-paused (standing still)")
            }
            _state.value = s.copy(
                currentSpeedMps = smoothedSpeed,
                lastAccuracy = acc,
                locationEnabled = true,
                gps = gps,
                pointCount = points.size,
            )
            return
        }

        // Moving.
        stoppedSince = 0L
        if (s.autoPaused) s = autoResume(s, now)
        _state.value = s
        addPoint(TrackPoint(out.lat, out.lon, alt, now, acc, segment), gps.copy(kept = gps.kept + 1))
        _state.value = _state.value.copy(currentSpeedMps = smoothedSpeed, lastAccuracy = acc, locationEnabled = true)
    }

    private fun autoResume(s: State, now: Long): State {
        AppLog.i(TAG, "Auto-resumed")
        return s.copy(
            accumulatedMs = s.accumulatedMs + (s.autoPausedSince - s.resumedAt),
            resumedAt = now,
            autoPausedSince = 0L,
        )
    }

    private fun addPoint(p: TrackPoint, gps: GpsStats) {
        val s = _state.value
        var dist = s.distanceM
        val prev = points.lastOrNull()
        if (prev != null && prev.segment == p.segment) dist += Geo.distanceM(prev, p)
        points.add(p)
        p.alt?.let { elevation.add(it) }
        _state.value = s.copy(
            distanceM = dist,
            elevationGainM = elevation.gainM,
            pointCount = points.size,
            gps = gps,
        )
    }

    private fun km(m: Double) = String.format(Locale.US, "%.3f km", m / 1000)
}
