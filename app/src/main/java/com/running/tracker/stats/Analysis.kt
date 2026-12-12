package com.running.tracker.stats

import kotlin.math.max
import kotlin.math.pow

/** Per-activity metrics derived from the track profile. */
object Analysis {

    /**
     * Energy cost of running on a slope relative to flat ground (Minetti et al., 2002).
     * [grade] is rise/run (0.05 = 5%). Used for grade-adjusted pace.
     */
    fun gradeCostFactor(grade: Double): Double {
        val g = grade.coerceIn(-0.35, 0.35)
        val cost = 155.4 * g.pow(5) - 30.4 * g.pow(4) - 43.3 * g.pow(3) + 46.3 * g * g + 19.5 * g + 3.6
        return (cost / 3.6).coerceIn(0.5, 4.0)
    }

    /** Smoothed altitude (exponential moving average), or null where no altitude exists. */
    fun smoothedAltitude(profile: List<ProfilePoint>, alpha: Double = 0.2): List<Double?> {
        var s: Double? = null
        return profile.map { p ->
            p.alt?.let { a ->
                val v = s?.let { it + alpha * (a - it) } ?: a
                s = v
                v
            }
        }
    }

    /** Grade at each point, over a window of about ±[halfWindowM] metres (GPS altitude is noisy). */
    fun grades(profile: List<ProfilePoint>, halfWindowM: Double = 50.0): List<Double?> {
        val alt = smoothedAltitude(profile)
        val out = ArrayList<Double?>(profile.size)
        var lo = 0
        var hi = 0
        for (i in profile.indices) {
            val d = profile[i].distM
            while (lo < i && d - profile[lo].distM > halfWindowM) lo++
            if (hi < i) hi = i
            while (hi + 1 < profile.size && profile[hi + 1].distM - d <= halfWindowM) hi++
            val a0 = alt[lo]
            val a1 = alt[hi]
            val dd = profile[hi].distM - profile[lo].distM
            out += if (a0 != null && a1 != null && dd >= halfWindowM) ((a1 - a0) / dd).coerceIn(-0.35, 0.35) else null
        }
        return out
    }

    /**
     * Speed over a rolling window of [windowS] seconds of moving time, at each point.
     * With [gradeAdjusted], each stretch counts as the flat-ground speed of the same effort.
     */
    fun rollingSpeed(profile: List<ProfilePoint>, windowS: Double = 30.0, gradeAdjusted: Boolean = false): List<Double?> {
        val g = if (gradeAdjusted) grades(profile) else null
        // Effective (grade-adjusted) cumulative distance.
        val eff = DoubleArray(profile.size)
        for (i in 1 until profile.size) {
            val step = profile[i].distM - profile[i - 1].distM
            val factor = g?.get(i)?.let { gradeCostFactor(it) } ?: 1.0
            eff[i] = eff[i - 1] + step * factor
        }
        val windowMs = (windowS * 1000).toLong()
        val out = ArrayList<Double?>(profile.size)
        var j = 0
        for (i in profile.indices) {
            while (j + 1 < i && profile[i].movingMs - profile[j + 1].movingMs >= windowMs) j++
            val dt = profile[i].movingMs - profile[j].movingMs
            out += if (dt >= windowMs) (eff[i] - eff[j]) / (dt / 1000.0) else null
        }
        return out
    }

    /**
     * Intensity-weighted average speed: the 4th-power mean of 30 s grade-adjusted speeds,
     * like "normalized power" in cycling. Hard efforts count more than easy ones.
     */
    fun normalizedSpeed(profile: List<ProfilePoint>, gradeAdjusted: Boolean): Double? {
        val speeds = rollingSpeed(profile, 30.0, gradeAdjusted)
        var sum = 0.0
        var weight = 0.0
        for (i in 1 until profile.size) {
            val v = speeds[i] ?: continue
            val dt = (profile[i].movingMs - profile[i - 1].movingMs).toDouble()
            if (dt <= 0) continue
            sum += v.pow(4) * dt
            weight += dt
        }
        if (weight <= 0) {
            val last = profile.lastOrNull() ?: return null
            return if (last.movingMs > 0) last.distM / (last.movingMs / 1000.0) else null
        }
        return (sum / weight).pow(0.25)
    }

    /** Highest speed held for 10 s (single GPS fixes are too noisy for a true maximum). */
    fun maxSpeed(profile: List<ProfilePoint>): Double? =
        rollingSpeed(profile, 10.0).filterNotNull().maxOrNull()

    /** Steps per minute over rolling windows, at each point (null without step data). */
    fun cadence(profile: List<ProfilePoint>, windowS: Double = 30.0): List<Double?> {
        val windowMs = (windowS * 1000).toLong()
        val out = ArrayList<Double?>(profile.size)
        var j = 0
        for (i in profile.indices) {
            while (j + 1 < i && profile[i].time - profile[j + 1].time >= windowMs) j++
            val s0 = profile[j].steps
            val s1 = profile[i].steps
            val dt = profile[i].time - profile[j].time
            out += if (s0 != null && s1 != null && dt >= windowMs) (s1 - s0) * 60_000.0 / dt else null
        }
        return out
    }

    /** Average metres per step over rolling windows, at each point. */
    fun strideLength(profile: List<ProfilePoint>, windowS: Double = 30.0): List<Double?> {
        val windowMs = (windowS * 1000).toLong()
        val out = ArrayList<Double?>(profile.size)
        var j = 0
        for (i in profile.indices) {
            while (j + 1 < i && profile[i].time - profile[j + 1].time >= windowMs) j++
            val s0 = profile[j].steps
            val s1 = profile[i].steps
            val steps = if (s0 != null && s1 != null) s1 - s0 else 0
            out += if (steps >= 10) (profile[i].distM - profile[j].distM) / steps else null
        }
        return out
    }

    /** Average cadence over the moving time, in steps per minute. */
    fun averageCadence(steps: Int?, movingMs: Long): Double? =
        if (steps == null || steps <= 0 || movingMs <= 0) null else steps * 60_000.0 / movingMs

    fun averageStride(steps: Int?, distanceM: Double): Double? =
        if (steps == null || steps < 10) null else distanceM / steps

    fun safeMax(a: Double?, b: Double?): Double? = when {
        a == null -> b
        b == null -> a
        else -> max(a, b)
    }
}
