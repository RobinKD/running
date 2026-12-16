package com.running.tracker.stats

import com.running.tracker.model.ActivityType
import com.running.tracker.model.TrackPoint
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Distances on the WGS84 ellipsoid (the Earth model GPS uses), with the local north-south and
 * east-west radii of curvature. A sphere makes east-west distances ~0.3% too short in Europe.
 * Accurate for the short steps between GPS points (well under 1 mm per km).
 */
object Geo {
    private const val A = 6_378_137.0              // WGS84 equatorial radius (m)
    private const val E2 = 6.69437999014e-3        // WGS84 first eccentricity squared

    fun distanceM(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val phi = Math.toRadians((lat1 + lat2) / 2)
        val s = sin(phi)
        val w = 1 - E2 * s * s
        val northSouthRadius = A * (1 - E2) / (w * sqrt(w))
        val eastWestRadius = A / sqrt(w)
        var dLon = lon2 - lon1
        if (dLon > 180) dLon -= 360 else if (dLon < -180) dLon += 360
        val dy = Math.toRadians(lat2 - lat1) * northSouthRadius
        val dx = Math.toRadians(dLon) * eastWestRadius * cos(phi)
        return sqrt(dx * dx + dy * dy)
    }

    fun distanceM(a: TrackPoint, b: TrackPoint): Double = distanceM(a.lat, a.lon, b.lat, b.lon)
}

/**
 * Elevation gain from noisy GPS altitude: smooth with an exponential moving average,
 * then only count climbs once they exceed [thresholdM] (hysteresis), so jitter doesn't add up.
 */
class ElevationGain(
    private val thresholdM: Double = 3.0,
    private val alpha: Double = 0.25,
) {
    private var smoothed: Double? = null
    private var reference: Double? = null

    var gainM: Double = 0.0
        private set
    var lossM: Double = 0.0
        private set

    fun add(altitude: Double) {
        val s = smoothed?.let { it + alpha * (altitude - it) } ?: altitude
        smoothed = s
        val ref = reference
        if (ref == null) {
            reference = s
            return
        }
        if (s - ref >= thresholdM) {
            gainM += s - ref
            reference = s
        } else if (ref - s >= thresholdM) {
            lossM += ref - s
            reference = s
        }
    }
}

/** Cumulative distance, moving time and steps at each track point. */
data class ProfilePoint(
    val distM: Double,
    val movingMs: Long,
    val alt: Double?,
    val steps: Int? = null,
    /** Wall-clock time in ms (for time-based charts). */
    val time: Long = 0L,
)

data class Split(val index: Int, val distanceM: Double, val movingMs: Long, val elevDeltaM: Double?)

object Stats {
    /** Below this speed between two fixes, the time is treated as stopped. */
    const val MOVING_SPEED_MPS = 0.5

    /**
     * Cumulative distance and moving time along the track. Uses the distance measured live
     * (GPS + step counter) when every point has it, otherwise the GPS positions.
     */
    fun profile(points: List<TrackPoint>): List<ProfilePoint> {
        val out = ArrayList<ProfilePoint>(points.size)
        val stored = points.isNotEmpty() && points.all { it.dist != null }
        var dist = 0.0
        var moving = 0L
        for (i in points.indices) {
            val p = points[i]
            if (i > 0) {
                val q = points[i - 1]
                val step = when {
                    stored -> (p.dist!! - q.dist!!).coerceAtLeast(0.0)
                    q.segment == p.segment -> Geo.distanceM(q, p)
                    else -> 0.0
                }
                val dt = p.time - q.time
                dist += step
                if (dt > 0 && step / (dt / 1000.0) >= MOVING_SPEED_MPS) moving += dt
            }
            out += ProfilePoint(if (stored) p.dist!! else dist, moving, p.alt, p.steps, p.time)
        }
        return out
    }

    fun splits(profile: List<ProfilePoint>, splitM: Double = 1000.0): List<Split> {
        if (profile.size < 2) return emptyList()
        val result = ArrayList<Split>()
        var startDist = 0.0
        var startTime = 0.0
        var startAlt = profile.first().alt
        var next = splitM
        for (i in 1 until profile.size) {
            val a = profile[i - 1]
            val b = profile[i]
            while (b.distM >= next) {
                val span = b.distM - a.distM
                val f = if (span > 0) (next - a.distM) / span else 1.0
                val t = a.movingMs + f * (b.movingMs - a.movingMs)
                val alt = interpolate(a.alt, b.alt, f)
                result += Split(result.size + 1, splitM, (t - startTime).toLong(), delta(startAlt, alt))
                startDist = next
                startTime = t
                startAlt = alt
                next += splitM
            }
        }
        val last = profile.last()
        val remaining = last.distM - startDist
        if (remaining >= 50.0) {
            result += Split(
                result.size + 1, remaining,
                (last.movingMs - startTime).toLong(), delta(startAlt, last.alt),
            )
        }
        return result
    }

    /** Fastest time to cover [targetM] anywhere in the activity (two-pointer sweep). */
    fun bestEffortMs(profile: List<ProfilePoint>, targetM: Double): Long? {
        if (profile.size < 2 || profile.last().distM < targetM) return null
        var best = Long.MAX_VALUE
        var i = 0
        for (j in profile.indices) {
            while (i + 1 < j && profile[j].distM - profile[i + 1].distM >= targetM) i++
            val dd = profile[j].distM - profile[i].distM
            if (dd >= targetM) {
                val dt = profile[j].movingMs - profile[i].movingMs
                // Scale down slightly when the window overshoots the target distance.
                val estimate = (dt * targetM / dd).toLong()
                if (estimate in 1 until best) best = estimate
            }
        }
        return best.takeIf { it != Long.MAX_VALUE }
    }

    fun effortDistances(type: ActivityType): List<Int> = when (type) {
        ActivityType.RIDE -> listOf(10_000, 20_000, 40_000, 100_000)
        else -> listOf(400, 1_000, 1_609, 5_000, 10_000, 21_097, 42_195)
    }

    fun effortLabel(meters: Int): String = when (meters) {
        400 -> "400 m"
        1_609 -> "1 mile"
        21_097 -> "Half marathon"
        42_195 -> "Marathon"
        else -> "${meters / 1000}K"
    }

    private fun interpolate(a: Double?, b: Double?, f: Double): Double? =
        if (a != null && b != null) a + (b - a) * f else b ?: a

    private fun delta(from: Double?, to: Double?): Double? =
        if (from != null && to != null) to - from else null

    fun minOf(a: Long?, b: Long?): Long? = when {
        a == null -> b
        b == null -> a
        else -> min(a, b)
    }
}
