package com.running.tracker.tracking

import android.location.Location
import com.running.tracker.log.AppLog
import com.running.tracker.model.ActivityType
import com.running.tracker.model.TrackPoint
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
        val rejectedJitter: Int = 0,
        val rejectedSpeed: Int = 0,
        val lastFixAt: Long = 0L,
        val longestGapMs: Long = 0L,
    )

    data class State(
        val status: Status = Status.IDLE,
        val type: ActivityType = ActivityType.RUN,
        val startTime: Long = 0L,
        val accumulatedMs: Long = 0L,
        val resumedAt: Long = 0L,
        val distanceM: Double = 0.0,
        val elevationGainM: Double = 0.0,
        val currentSpeedMps: Double? = null,
        val lastAccuracy: Float? = null,
        val pointCount: Int = 0,
        val gps: GpsStats = GpsStats(),
    ) {
        /** Time spent recording, excluding pauses. */
        fun elapsedMs(now: Long = System.currentTimeMillis()): Long =
            accumulatedMs + if (status == Status.RECORDING) now - resumedAt else 0L
    }

    class Finished(
        val type: ActivityType,
        val startTime: Long,
        val endTime: Long,
        val points: List<TrackPoint>,
    )

    // Filtering thresholds
    private const val MAX_ACCURACY_M = 25f   // drop fixes worse than this
    private const val MIN_STEP_M = 2.0       // ignore jitter while standing still
    private const val MAX_SPEED_MPS = 35.0   // ignore teleporting jumps
    private const val SPEED_WINDOW_MS = 30_000L
    private const val GAP_WARNING_MS = 15_000L

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private val points = ArrayList<TrackPoint>()
    private var segment = 0
    private var elevation = ElevationGain()
    private val recent = ArrayDeque<Pair<Long, Double>>() // (time, cumulative distance)
    private var poorAccuracy = false

    @Synchronized
    fun start(type: ActivityType) {
        points.clear()
        recent.clear()
        segment = 0
        poorAccuracy = false
        elevation = ElevationGain()
        val now = System.currentTimeMillis()
        _state.value = State(status = Status.RECORDING, type = type, startTime = now, resumedAt = now)
        AppLog.setRecording(true)
        AppLog.i(TAG, "Recording started (${type.label})")
    }

    @Synchronized
    fun pause() {
        val s = _state.value
        if (s.status != Status.RECORDING) return
        recent.clear()
        _state.value = s.copy(
            status = Status.PAUSED,
            accumulatedMs = s.elapsedMs(),
            currentSpeedMps = null,
        )
        AppLog.i(TAG, "Paused at ${km(s.distanceM)}")
    }

    @Synchronized
    fun resume() {
        val s = _state.value
        if (s.status != Status.PAUSED) return
        segment++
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
        recent.clear()
        _state.value = State()
        AppLog.setRecording(false)
        return result
    }

    fun gpsSummary(s: State = _state.value): String = with(s.gps) {
        "GPS fixes received $received, kept $kept, rejected: accuracy $rejectedAccuracy, " +
            "jitter $rejectedJitter, speed $rejectedSpeed; longest gap ${longestGapMs / 1000} s"
    }

    @Synchronized
    fun onLocation(loc: Location) {
        val s = _state.value
        val acc = if (loc.hasAccuracy()) loc.accuracy else null
        if (s.status != Status.RECORDING) {
            _state.value = s.copy(lastAccuracy = acc)
            return
        }

        val now = System.currentTimeMillis()
        var gps = s.gps
        val gap = if (gps.lastFixAt > 0) now - gps.lastFixAt else 0L
        if (gap > GAP_WARNING_MS) {
            AppLog.w("GPS", "Fix back after ${gap / 1000} s without any location update")
        }
        gps = gps.copy(
            received = gps.received + 1,
            lastFixAt = now,
            longestGapMs = max(gps.longestGapMs, gap),
        )

        if (acc == null || acc > MAX_ACCURACY_M) {
            if (!poorAccuracy) {
                poorAccuracy = true
                AppLog.w("GPS", "Accuracy too low (${acc?.toInt() ?: "unknown"} m), ignoring fixes")
            }
            _state.value = s.copy(lastAccuracy = acc, gps = gps.copy(rejectedAccuracy = gps.rejectedAccuracy + 1))
            return
        }
        if (poorAccuracy) {
            poorAccuracy = false
            AppLog.i("GPS", "Accuracy OK again (${acc.toInt()} m)")
        }

        val p = TrackPoint(
            lat = loc.latitude,
            lon = loc.longitude,
            alt = if (loc.hasAltitude()) loc.altitude else null,
            time = now,
            accuracy = acc,
            segment = segment,
        )

        var dist = s.distanceM
        var accept = true
        val prev = points.lastOrNull()
        if (prev != null && prev.segment == segment) {
            val d = Geo.distanceM(prev, p)
            val dt = max(now - prev.time, 1L) / 1000.0
            when {
                d < MIN_STEP_M -> {
                    accept = false
                    gps = gps.copy(rejectedJitter = gps.rejectedJitter + 1)
                }
                d / dt > MAX_SPEED_MPS -> {
                    accept = false
                    gps = gps.copy(rejectedSpeed = gps.rejectedSpeed + 1)
                    AppLog.w(
                        "GPS",
                        String.format(Locale.US, "Rejected jump of %.0f m in %.1f s (accuracy %d m)", d, dt, acc.toInt()),
                    )
                }
                else -> dist += d
            }
        }

        var gain = s.elevationGainM
        if (accept) {
            points.add(p)
            gps = gps.copy(kept = gps.kept + 1)
            p.alt?.let {
                elevation.add(it)
                gain = elevation.gainM
            }
        }

        // Current pace: distance covered over the last ~30 s (decays to 0 when standing still).
        recent.addLast(now to dist)
        while (recent.size > 1 && now - recent.first().first > SPEED_WINDOW_MS) recent.removeFirst()
        val (t0, d0) = recent.first()
        val window = (now - t0) / 1000.0
        val speed = if (window >= 5.0) (dist - d0) / window else s.currentSpeedMps

        _state.value = s.copy(
            distanceM = dist,
            elevationGainM = gain,
            currentSpeedMps = speed,
            lastAccuracy = acc,
            pointCount = points.size,
            gps = gps,
        )
    }

    private fun km(m: Double) = String.format(Locale.US, "%.2f km", m / 1000)
}
