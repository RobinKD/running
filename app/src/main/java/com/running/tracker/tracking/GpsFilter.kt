package com.running.tracker.tracking

import android.location.Location
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Smooths GPS positions with a Kalman filter (constant-velocity model, one filter per axis)
 * and decides whether the user is moving.
 *
 * Why: GPS position errors wander by several metres even when standing still. Summing raw
 * positions inflates distance a lot on short or slow activities (+200% on a short walk in
 * simulation). Two things fix this:
 *  - The filter weighs each fix by its reported accuracy, so noise is averaged out.
 *  - The GPS Doppler speed (Location.speed) is far more precise than position differences.
 *    It is fused as a velocity measurement and used to detect standing still, so jitter
 *    while stopped adds no distance.
 * In simulation this brings the error down to ~3% on a short walk and ~1% on a 10 km run.
 */
class GpsFilter(
    /** Process noise: how quickly speed can change, in (m/s²)². Higher for rides. */
    private val accelVariance: Double,
) {
    class Output(
        val lat: Double,
        val lon: Double,
        /** False when standing still: the point should add no distance. */
        val moving: Boolean,
        /** True when the fix was rejected as an outlier (an impossible jump). */
        val outlier: Boolean,
        /** Filtered ground speed in m/s. */
        val speedMps: Double,
    )

    private class Axis {
        var p = 0.0 // position (m)
        var v = 0.0 // velocity (m/s)
        var p00 = 0.0
        var p01 = 0.0
        var p10 = 0.0
        var p11 = 0.0

        fun reset(pos: Double, posVar: Double) {
            p = pos; v = 0.0
            p00 = posVar; p01 = 0.0; p10 = 0.0; p11 = 4.0
        }

        fun predict(dt: Double, q: Double) {
            p += v * dt
            // P = F P F' + Q, with F = [[1, dt], [0, 1]]
            val n00 = p00 + dt * (p10 + p01) + dt * dt * p11
            val n01 = p01 + dt * p11
            val n10 = p10 + dt * p11
            p00 = n00 + q * dt * dt * dt * dt / 4
            p01 = n01 + q * dt * dt * dt / 2
            p10 = n10 + q * dt * dt * dt / 2
            p11 += q * dt * dt
        }

        fun innovationSd(r: Double) = sqrt(p00 + r)

        fun updatePosition(z: Double, r: Double) {
            val s = p00 + r
            val k0 = p00 / s
            val k1 = p10 / s
            val y = z - p
            p += k0 * y
            v += k1 * y
            val o00 = p00; val o01 = p01
            p00 = (1 - k0) * o00
            p01 = (1 - k0) * o01
            p10 -= k1 * o00
            p11 -= k1 * o01
        }

        fun updateVelocity(z: Double, r: Double) {
            val s = p11 + r
            val k0 = p01 / s
            val k1 = p11 / s
            val y = z - v
            p += k0 * y
            v += k1 * y
            val o10 = p10; val o11 = p11
            p00 -= k0 * o10
            p01 -= k0 * o11
            p10 = (1 - k1) * o10
            p11 = (1 - k1) * o11
        }
    }

    private val east = Axis()
    private val north = Axis()
    private var initialized = false
    private var lat0 = 0.0
    private var lon0 = 0.0
    private var metersPerDegLon = 0.0
    private var lastNanos = 0L
    private var outliersInRow = 0

    /** Forget the past, e.g. after a manual pause. The next fix restarts the filter. */
    fun reset() {
        initialized = false
        outliersInRow = 0
    }

    fun process(loc: Location, accuracy: Float): Output {
        val t = loc.elapsedRealtimeNanos
        val dt = (t - lastNanos) / 1e9
        if (!initialized || dt > MAX_GAP_S) return start(loc, accuracy)
        if (dt <= 0.0) return output(moving = false, outlier = false)

        val x = (loc.longitude - lon0) * metersPerDegLon
        val y = (loc.latitude - lat0) * METERS_PER_DEG_LAT
        val r = accuracy.toDouble() * accuracy / 2 // accuracy is a 68% radius; per-axis variance

        east.predict(dt, accelVariance)
        north.predict(dt, accelVariance)

        // Reject fixes that are wildly inconsistent with the predicted position.
        val ix = abs(x - east.p)
        val iy = abs(y - north.p)
        if (hypot(ix, iy) > OUTLIER_MIN_M &&
            (ix > OUTLIER_SIGMAS * east.innovationSd(r) || iy > OUTLIER_SIGMAS * north.innovationSd(r))
        ) {
            outliersInRow++
            if (outliersInRow >= OUTLIERS_BEFORE_RESET) return start(loc, accuracy) // the filter was wrong
            lastNanos = t
            return output(moving = false, outlier = true)
        }
        outliersInRow = 0

        east.updatePosition(x, r)
        north.updatePosition(y, r)

        val doppler: Double? = if (loc.hasSpeed()) loc.speed.toDouble() else null
        // With a weak signal the Doppler speed itself gets noisy: only call it movement when
        // it clearly exceeds its own reported uncertainty.
        val speedUncertainty = if (loc.hasSpeedAccuracy()) loc.speedAccuracyMetersPerSecond.toDouble() else 0.0
        val stopThreshold = maxOf(STOP_SPEED_MPS, 1.5 * speedUncertainty)
        val stoppedByDoppler = doppler != null && doppler < stopThreshold
        if (doppler != null) {
            if (stoppedByDoppler) {
                east.updateVelocity(0.0, STOPPED_VELOCITY_VAR)
                north.updateVelocity(0.0, STOPPED_VELOCITY_VAR)
            } else if (loc.hasBearing()) {
                val bearing = Math.toRadians(loc.bearing.toDouble())
                val speedSd = if (loc.hasSpeedAccuracy()) loc.speedAccuracyMetersPerSecond.toDouble() else 0.3
                val bearingSd = Math.toRadians(
                    if (loc.hasBearingAccuracy()) loc.bearingAccuracyDegrees.toDouble() else 10.0,
                )
                val rv = speedSd * speedSd + (doppler * bearingSd) * (doppler * bearingSd)
                east.updateVelocity(doppler * sin(bearing), rv)
                north.updateVelocity(doppler * cos(bearing), rv)
            }
        }
        lastNanos = t

        val speed = hypot(east.v, north.v)
        val moving = if (doppler != null) !stoppedByDoppler else speed >= STOP_SPEED_MPS
        return output(moving, outlier = false)
    }

    private fun start(loc: Location, accuracy: Float): Output {
        lat0 = loc.latitude
        lon0 = loc.longitude
        metersPerDegLon = METERS_PER_DEG_LAT * cos(Math.toRadians(lat0))
        val r = accuracy.toDouble() * accuracy / 2
        east.reset(0.0, r)
        north.reset(0.0, r)
        lastNanos = loc.elapsedRealtimeNanos
        initialized = true
        outliersInRow = 0
        return Output(loc.latitude, loc.longitude, moving = false, outlier = false, speedMps = 0.0)
    }

    private fun output(moving: Boolean, outlier: Boolean) = Output(
        lat = lat0 + north.p / METERS_PER_DEG_LAT,
        lon = lon0 + east.p / metersPerDegLon,
        moving = moving,
        outlier = outlier,
        speedMps = if (moving) hypot(east.v, north.v) else 0.0,
    )

    companion object {
        const val STOP_SPEED_MPS = 0.4
        private const val METERS_PER_DEG_LAT = 111_320.0
        private const val MAX_GAP_S = 15.0
        private const val OUTLIER_SIGMAS = 5.0
        private const val OUTLIER_MIN_M = 30.0
        private const val OUTLIERS_BEFORE_RESET = 5
        private const val STOPPED_VELOCITY_VAR = 0.05

        fun forActivity(type: com.running.tracker.model.ActivityType) = GpsFilter(
            when (type) {
                com.running.tracker.model.ActivityType.WALK -> 0.5
                com.running.tracker.model.ActivityType.RUN -> 1.0
                com.running.tracker.model.ActivityType.RIDE -> 2.5
            },
        )
    }
}
