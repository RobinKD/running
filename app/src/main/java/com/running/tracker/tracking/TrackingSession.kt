package com.running.tracker.tracking

import android.location.Location
import com.running.tracker.log.AppLog
import com.running.tracker.model.ActivityType
import com.running.tracker.model.TrackPoint
import com.running.tracker.settings.Gait
import com.running.tracker.settings.Settings
import com.running.tracker.stats.ElevationGain
import com.running.tracker.stats.Geo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale
import kotlin.math.max

/**
 * In-memory state of the recording in progress. Shared by the service and the UI.
 *
 * Distance for runs and walks combines GPS and the step counter:
 *  - no steps for a few seconds → you're standing still, no distance (whatever the GPS says);
 *  - stepping with a good GPS fix → GPS distance, and the stride length is learned from it,
 *    separately for the running and walking gaits (told apart by cadence);
 *  - stepping with a poor or missing GPS fix → steps × the learned stride for the current gait.
 * Rides, and phones without a step counter, use GPS only.
 */
object TrackingSession {

    private const val TAG = "Session"

    enum class Status { IDLE, RECORDING, PAUSED }

    /** Where the distance is currently coming from (shown in diagnostics). */
    enum class Source(val label: String) { WAITING("Waiting for GPS"), GPS("GPS"), STEPS("Steps"), STOPPED("Not moving") }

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
        // Step counter
        val stepsActive: Boolean = false,
        val steps: Int = 0,
        val cadenceSpm: Double? = null,
        /** Stride currently used for distance from steps. */
        val strideM: Double = 0.0,
        val strideRunM: Double = 0.0,
        val strideWalkM: Double = 0.0,
        val stepDistanceM: Double = 0.0,
        val source: Source = Source.WAITING,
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
    /** No new step for this long = not moving (allows for steps the sensor delivers late). */
    private const val STEP_IDLE_MS = 6_000L
    /** GPS speed this clear overrides a silent step counter (it may be batching or miss slow steps). */
    private const val CLEAR_GPS_SPEED_MPS = 1.0
    /** With steps available, GPS distance is only trusted at this accuracy or better. */
    private const val GOOD_ACCURACY_M = 20f
    /** Stride is only learned from fixes at least this accurate. */
    private const val LEARN_ACCURACY_M = 12f
    /** In step mode, store a track point at least this often (for charts and the map). */
    private const val STEP_POINT_INTERVAL_MS = 3_000L
    /** Steps count as distance on their own when no GPS fix arrived for this long. */
    private const val NO_FIX_MS = 3_000L
    private const val CADENCE_WINDOW_MS = 20_000L
    /** Longest time between fixes over which speed × time is trusted; beyond, positions are used. */
    private const val MAX_SPEED_GAP_S = 5.0

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private val points = ArrayList<TrackPoint>()
    private var segment = 0
    private var elevation = ElevationGain()
    private var filter = GpsFilter.forActivity(ActivityType.RUN)
    private var poorAccuracy = false
    private var inOutlierStreak = false
    private var stoppedSince = 0L

    // Step counter
    private var stepsTotal = 0
    private var stepsCounted = 0          // steps already turned into distance (or ignored while paused)
    private var lastStepAt = 0L
    private val stepHistory = ArrayDeque<Pair<Long, Int>>()
    private var reanchor = false          // next GPS point: don't add the jump, steps covered it
    private var strideWindowM = 0.0
    private var strideWindowSteps = 0
    private var strideWindowStart = 0L
    private var runSamples = 0
    private var walkSamples = 0
    private var lastSource = Source.WAITING

    // GPS speed integration: distance = chip speed × time between fixes (see onLocation).
    private var lastFixNanos = 0L
    private var lastDopplerMps: Double? = null

    @Synchronized
    fun start(type: ActivityType) {
        points.clear()
        segment = 0
        poorAccuracy = false
        inOutlierStreak = false
        stoppedSince = 0L
        elevation = ElevationGain()
        filter = GpsFilter.forActivity(type)
        stepsTotal = 0
        stepsCounted = 0
        lastStepAt = 0L
        stepHistory.clear()
        reanchor = false
        strideWindowM = 0.0
        strideWindowSteps = 0
        strideWindowStart = 0L
        runSamples = 0
        walkSamples = 0
        lastSource = Source.WAITING
        lastFixNanos = 0L
        lastDopplerMps = null
        val now = System.currentTimeMillis()
        _state.value = State(
            status = Status.RECORDING, type = type, startTime = now, resumedAt = now,
            strideM = Settings.current.strideFor(type),
            strideRunM = Settings.current.strideRunM,
            strideWalkM = Settings.current.strideWalkM,
        )
        AppLog.setRecording(true)
        AppLog.i(TAG, "Recording started (${type.label})")
    }

    /** Called by the service once it knows whether the step counter works. */
    @Synchronized
    fun setStepsActive(active: Boolean) {
        val s = _state.value
        if (s.stepsActive != active) _state.value = s.copy(stepsActive = active)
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
        stepsCounted = stepsTotal // steps taken while paused don't count
        reanchor = false
        lastFixNanos = 0L
        lastDopplerMps = null
        _state.value = s.copy(status = Status.RECORDING, resumedAt = System.currentTimeMillis())
        AppLog.i(TAG, "Resumed")
    }

    @Synchronized
    fun finish(): Finished? {
        val s = _state.value
        if (s.status == Status.IDLE) return null
        val now = System.currentTimeMillis()
        // If the last stretch was measured with steps only, close the track with the final distance.
        val last = points.lastOrNull()
        if (last != null && s.distanceM > (last.dist ?: 0.0) + 0.5) {
            points += last.copy(time = now, dist = s.distanceM, steps = stepsTotal)
        }
        val result = Finished(s.type, s.startTime, now, points.toList())
        AppLog.i(
            TAG,
            "Recording finished: ${km(s.distanceM)} (of which ${km(s.stepDistanceM)} from steps), " +
                "${s.steps} steps, ${s.elapsedMs() / 1000} s, ${gpsSummary(s)}",
        )
        saveLearnedStride(s)
        points.clear()
        _state.value = State()
        AppLog.setRecording(false)
        return result
    }

    private fun saveLearnedStride(s: State) {
        if (s.type == ActivityType.RIDE) return
        val saveRun = runSamples >= 3
        val saveWalk = walkSamples >= 3
        if (!saveRun && !saveWalk) return
        Settings.update {
            it.copy(
                strideRunM = if (saveRun) s.strideRunM else it.strideRunM,
                strideWalkM = if (saveWalk) s.strideWalkM else it.strideWalkM,
            )
        }
        AppLog.i(
            "Steps",
            String.format(
                Locale.US, "Learned stride: running %.2f m (%d samples), walking %.2f m (%d samples)",
                s.strideRunM, runSamples, s.strideWalkM, walkSamples,
            ),
        )
    }

    @Synchronized
    fun setLocationEnabled(enabled: Boolean) {
        val s = _state.value
        if (s.locationEnabled != enabled) _state.value = s.copy(locationEnabled = enabled)
    }

    /** Copy of the track recorded so far (for the live map). */
    @Synchronized
    fun trackSnapshot(): List<TrackPoint> = points.toList()

    fun gpsSummary(s: State = _state.value): String = with(s.gps) {
        "GPS fixes received $received, kept $kept, rejected: accuracy $rejectedAccuracy, " +
            "standing still $stationary, outliers $outliers; longest gap ${longestGapMs / 1000} s"
    }

    // ---------------------------------------------------------------- steps

    @Synchronized
    fun onSteps(total: Int) {
        if (total <= stepsTotal) return
        val now = System.currentTimeMillis()
        if (lastStepAt == 0L) AppLog.i("Steps", "Step counter is delivering steps")
        stepsTotal = total
        lastStepAt = now
        stepHistory.addLast(now to total)
        while (stepHistory.size > 2 && now - stepHistory.first().first > CADENCE_WINDOW_MS) stepHistory.removeFirst()
        val (t0, s0) = stepHistory.first()
        val cadence = if (now - t0 >= 5_000) (total - s0) * 60_000.0 / (now - t0) else null

        var s = _state.value.copy(steps = total, cadenceSpm = cadence)
        // Indoors / no GPS: steps alone give the distance.
        if (s.status == Status.RECORDING && usesSteps(s) && now - s.gps.lastFixAt > NO_FIX_MS) {
            stoppedSince = 0L
            if (s.autoPaused) s = autoResume(s, now)
            s = addStepDistance(s)
            val last = points.lastOrNull()
            if (last != null && now - last.time >= STEP_POINT_INTERVAL_MS) {
                s = addPoint(s, last.copy(time = now, alt = null, dist = s.distanceM, steps = total, segment = segment), 0.0)
            }
        }
        _state.value = s
    }

    private fun usesSteps(s: State) = s.stepsActive && s.type != ActivityType.RIDE

    private fun addStepDistance(s: State): State {
        val delta = stepsTotal - stepsCounted
        stepsCounted = stepsTotal
        if (delta <= 0) return s
        val stride = strideForCadence(s)
        val d = delta * stride
        reanchor = true
        setSource(Source.STEPS)
        val speed = s.cadenceSpm?.let { it * stride / 60.0 }
        return s.copy(
            strideM = stride,
            distanceM = s.distanceM + d,
            stepDistanceM = s.stepDistanceM + d,
            currentSpeedMps = speed ?: s.currentSpeedMps,
            source = Source.STEPS,
        )
    }

    // ---------------------------------------------------------------- GPS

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
        val accurate = acc != null && acc <= maxAccuracy
        if (!accurate) {
            if (!poorAccuracy) {
                poorAccuracy = true
                AppLog.w("GPS", "Accuracy too low (${acc?.toInt() ?: "unknown"} m > ${maxAccuracy.toInt()} m), ignoring fixes")
            }
            gps = gps.copy(rejectedAccuracy = gps.rejectedAccuracy + 1)
        } else if (poorAccuracy) {
            poorAccuracy = false
            AppLog.i("GPS", "Accuracy OK again (${acc?.toInt()} m)")
        }

        // 2. Kalman filter + Doppler-based standing-still detection.
        val out = if (accurate && acc != null) filter.process(loc, acc) else null
        if (out?.outlier == true) {
            if (!inOutlierStreak) {
                inOutlierStreak = true
                AppLog.w("GPS", "Ignoring fixes far from the expected position (accuracy ${acc?.toInt()} m)")
            }
            gps = gps.copy(outliers = gps.outliers + 1)
        } else if (out != null) {
            inOutlierStreak = false
        }
        val good = out != null && !out.outlier
        val gpsMoving = good && out!!.moving

        // 3. Decide where the distance comes from.
        val withSteps = usesSteps(s)
        // The step counter only gets the last word once it has proven it works in this
        // recording, and never against a clear, accurate GPS movement.
        val stepsAlive = withSteps && lastStepAt > 0
        val stepping = stepsAlive && now - lastStepAt <= STEP_IDLE_MS
        val gpsGood = gpsMoving && (acc ?: Float.MAX_VALUE) <= GOOD_ACCURACY_M
        val gpsClearlyMoving = gpsGood && (out?.speedMps ?: 0.0) >= CLEAR_GPS_SPEED_MPS
        val source = when {
            stepping && gpsGood -> Source.GPS
            stepping -> Source.STEPS
            stepsAlive && !gpsClearlyMoving -> Source.STOPPED // phone still: ignore GPS drift
            !good -> null // no usable fix: nothing to update
            gpsMoving -> Source.GPS
            else -> Source.STOPPED
        }
        s = s.copy(lastAccuracy = acc, locationEnabled = true, gps = gps)
        val alt = if (loc.hasAltitude()) loc.altitude else null
        // Time since the previous fix that was used, and the chip's speed for this one.
        val fixNanos = loc.elapsedRealtimeNanos
        val dtS = if (lastFixNanos > 0L) (fixNanos - lastFixNanos) / 1e9 else 0.0
        val doppler = if (loc.hasSpeed()) loc.speed.toDouble().coerceIn(0.0, 35.0) else null
        val previousDoppler = lastDopplerMps
        if (source != null) {
            lastFixNanos = fixNanos
            lastDopplerMps = if (source == Source.GPS) doppler else 0.0
        }

        when (source) {
            null -> { _state.value = s; return }

            Source.STOPPED, Source.WAITING -> {
                stepsCounted = stepsTotal // a few shuffles while standing don't add distance
                s = s.copy(gps = gps.copy(stationary = gps.stationary + 1))
                if (points.isEmpty() && good) {
                    s = addPoint(s, TrackPoint(out!!.lat, out.lon, alt, now, acc ?: 0f, segment, s.distanceM, stepsTotal), 0.0)
                }
                if (stoppedSince == 0L) stoppedSince = now
                if (Settings.current.autoPause && !s.autoPaused && now - stoppedSince >= AUTO_PAUSE_AFTER_MS) {
                    s = s.copy(autoPausedSince = max(stoppedSince, s.resumedAt))
                    AppLog.i(TAG, "Auto-paused (standing still)")
                }
                setSource(Source.STOPPED)
                val speed = (s.currentSpeedMps ?: 0.0) * (1 - SPEED_SMOOTHING)
                val cadence = if (now - lastStepAt > STEP_IDLE_MS) null else s.cadenceSpm
                _state.value = s.copy(currentSpeedMps = speed, cadenceSpm = cadence, source = Source.STOPPED)
            }

            Source.GPS -> {
                stoppedSince = 0L
                if (s.autoPaused) s = autoResume(s, now)
                val o = out!!
                val prev = points.lastOrNull()
                // Distance: the GPS chip's speed (Doppler, precise) × time since the last fix, averaged
                // with the previous reading. Adding up smoothed positions instead cuts corners
                // (-1 to -4% on routes with many turns, worse with longer GPS intervals).
                // Positions are only used across gaps, or when the chip reports no speed.
                val step = when {
                    prev == null || prev.segment != segment -> 0.0
                    reanchor -> 0.0 // the steps already measured this stretch
                    doppler != null && dtS > 0.0 && dtS <= MAX_SPEED_GAP_S ->
                        (if (previousDoppler != null) (previousDoppler + doppler) / 2 else doppler) * dtS
                    else -> Geo.distanceM(prev.lat, prev.lon, o.lat, o.lon)
                }
                val stepsDelta = stepsTotal - stepsCounted
                if (stepsAlive && !reanchor) s = learnStride(s, step, stepsDelta, now, acc)
                stepsCounted = stepsTotal
                reanchor = false
                setSource(Source.GPS)
                val dist = s.distanceM + step
                s = s.copy(gps = s.gps.copy(kept = s.gps.kept + 1))
                s = addPoint(s, TrackPoint(o.lat, o.lon, alt, now, acc ?: 0f, segment, dist, stepsTotal), step)
                val speed = (s.currentSpeedMps ?: o.speedMps) * (1 - SPEED_SMOOTHING) + o.speedMps * SPEED_SMOOTHING
                _state.value = s.copy(currentSpeedMps = speed, source = Source.GPS)
            }

            Source.STEPS -> {
                stoppedSince = 0L
                if (s.autoPaused) s = autoResume(s, now)
                s = addStepDistance(s)
                // Keep recording points (best known position + step distance) so charts and the map work.
                val lat = if (good) out!!.lat else points.lastOrNull()?.lat
                val lon = if (good) out!!.lon else points.lastOrNull()?.lon
                val lastTime = points.lastOrNull()?.time ?: 0L
                if (lat != null && lon != null && now - lastTime >= STEP_POINT_INTERVAL_MS) {
                    s = addPoint(s, TrackPoint(lat, lon, alt, now, acc ?: 0f, segment, s.distanceM, stepsTotal), 0.0)
                }
                _state.value = s
            }
        }
    }

    private fun strideForCadence(s: State): Double = when {
        s.cadenceSpm == null -> if (s.type == ActivityType.WALK) s.strideWalkM else s.strideRunM
        s.cadenceSpm >= Gait.SPLIT_SPM -> s.strideRunM
        else -> s.strideWalkM
    }

    /**
     * Learns metres per step from short stretches (≥ 40 m, ≥ 30 steps) with an accurate GPS fix.
     * Each stretch is classified by its cadence: clearly running, clearly walking, or ignored.
     * Samples far from the current estimate (e.g. a stretch mixing running and walking) are rejected.
     */
    private fun learnStride(s: State, gpsStepM: Double, steps: Int, now: Long, acc: Float?): State {
        if (steps <= 0) return s
        if ((acc ?: Float.MAX_VALUE) > LEARN_ACCURACY_M) { // only learn from precise fixes
            strideWindowM = 0.0
            strideWindowSteps = 0
            strideWindowStart = 0L
            return s
        }
        if (strideWindowStart == 0L) strideWindowStart = now
        strideWindowM += gpsStepM
        strideWindowSteps += steps
        if (strideWindowM < 40.0 || strideWindowSteps < 30) return s

        val minutes = (now - strideWindowStart) / 60_000.0
        val cadence = if (minutes > 0) strideWindowSteps / minutes else 0.0
        val sample = strideWindowM / strideWindowSteps
        strideWindowM = 0.0
        strideWindowSteps = 0
        strideWindowStart = now
        // The live cadence must agree with the stretch's cadence, otherwise the gait changed mid-way.
        val live = s.cadenceSpm ?: cadence
        if (kotlin.math.abs(live - cadence) > 15) return s

        return when {
            cadence >= Gait.RUN_MIN_SPM && sample in 0.6..2.2 -> {
                if (runSamples >= 3 && kotlin.math.abs(sample - s.strideRunM) > 0.3 * s.strideRunM) return s
                val alpha = if (runSamples < 3) 0.5 else 0.2
                runSamples++
                s.copy(strideRunM = s.strideRunM + alpha * (sample - s.strideRunM))
            }
            cadence in 40.0..Gait.WALK_MAX_SPM && sample in 0.35..1.2 -> {
                if (walkSamples >= 3 && kotlin.math.abs(sample - s.strideWalkM) > 0.3 * s.strideWalkM) return s
                val alpha = if (walkSamples < 3) 0.5 else 0.2
                walkSamples++
                s.copy(strideWalkM = s.strideWalkM + alpha * (sample - s.strideWalkM))
            }
            else -> s // between gaits, or implausible: ignore
        }
    }

    private fun setSource(source: Source) {
        if (source != lastSource) {
            if (source == Source.STEPS || lastSource == Source.STEPS) {
                AppLog.d("Steps", "Distance source: ${source.label}")
            }
            lastSource = source
        }
    }

    private fun autoResume(s: State, now: Long): State {
        AppLog.i(TAG, "Auto-resumed")
        return s.copy(
            accumulatedMs = s.accumulatedMs + (s.autoPausedSince - s.resumedAt),
            resumedAt = now,
            autoPausedSince = 0L,
        )
    }

    private fun addPoint(s: State, p: TrackPoint, step: Double): State {
        points.add(p)
        p.alt?.let { elevation.add(it) }
        return s.copy(
            distanceM = p.dist ?: (s.distanceM + step),
            elevationGainM = elevation.gainM,
            pointCount = points.size,
        )
    }

    private fun km(m: Double) = String.format(Locale.US, "%.3f km", m / 1000)
}
