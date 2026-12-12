package com.running.tracker.stats

import com.running.tracker.model.ActivitySummary
import com.running.tracker.model.ActivityType
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Fitness estimates from pace alone (no heart rate):
 *  - VO2max estimate (Jack Daniels' VDOT) from your best efforts,
 *  - threshold pace derived from it,
 *  - training load per activity, like TSS: hours × intensity² × 100, where intensity is the
 *    intensity-weighted, grade-adjusted speed divided by threshold speed,
 *  - Fitness (42-day average load), Fatigue (7-day average) and Form (Fitness − Fatigue).
 */
object Fitness {

    // ---- Daniels' running formulas ----

    /** Oxygen cost (ml/kg/min) of running at [vMetersPerMin]. */
    private fun vo2Cost(vMetersPerMin: Double) = -4.60 + 0.182258 * vMetersPerMin + 0.000104 * vMetersPerMin * vMetersPerMin

    /** Fraction of VO2max sustainable for [minutes]. */
    private fun sustainableFraction(minutes: Double) =
        0.8 + 0.1894393 * exp(-0.012778 * minutes) + 0.2989558 * exp(-0.1932605 * minutes)

    /** VDOT for covering [meters] in [seconds]. */
    fun vdot(meters: Double, seconds: Double): Double {
        val minutes = seconds / 60.0
        return vo2Cost(meters / minutes) / sustainableFraction(minutes)
    }

    /** Speed (m/s) at which oxygen cost equals [fraction] of [vdot]. */
    private fun speedAtFraction(vdot: Double, fraction: Double): Double {
        val a = 0.000104
        val b = 0.182258
        val c = -4.60 - fraction * vdot
        val vPerMin = (-b + sqrt(b * b - 4 * a * c)) / (2 * a)
        return vPerMin / 60.0
    }

    /** Threshold (≈ 1-hour race) speed in m/s for a VDOT. */
    fun thresholdSpeed(vdot: Double): Double = speedAtFraction(vdot, 0.88)

    /** Predicted race time in seconds for [meters] at [vdot]. */
    fun predictSeconds(vdot: Double, meters: Double): Double {
        var lo = meters / 10.0  // 10 m/s: faster than anyone
        var hi = meters / 0.5
        repeat(60) {
            val mid = (lo + hi) / 2
            if (vdot(meters, mid) > vdot) lo = mid else hi = mid
        }
        return (lo + hi) / 2
    }

    // ---- Per-activity estimates ----

    private const val VDOT_WINDOW_DAYS = 90L
    private const val DEFAULT_VDOT = 35.0          // until you have runs to estimate from
    private const val DEFAULT_RIDE_THRESHOLD = 7.0  // m/s ≈ 25 km/h

    /** Best VDOT from run efforts of 1 mile or more in the 90 days before [beforeMs]. */
    fun vdotAt(activities: List<ActivitySummary>, beforeMs: Long): Double? {
        val from = beforeMs - VDOT_WINDOW_DAYS * 86_400_000L
        return activities.asSequence()
            .filter { it.type == ActivityType.RUN && it.startTime in from..beforeMs }
            .flatMap { a -> a.bestEfforts.asSequence().filter { it.key >= 1_609 } }
            .map { (d, ms) -> vdot(d.toDouble(), ms / 1000.0) }
            .filter { it in 15.0..90.0 }
            .maxOrNull()
    }

    /** Ride threshold speed: about 95% of your best 20 km speed in the last 90 days. */
    private fun rideThresholdAt(activities: List<ActivitySummary>, beforeMs: Long): Double? {
        val from = beforeMs - VDOT_WINDOW_DAYS * 86_400_000L
        return activities.asSequence()
            .filter { it.type == ActivityType.RIDE && it.startTime in from..beforeMs }
            .mapNotNull { a -> (a.bestEfforts[20_000] ?: a.bestEfforts[10_000]?.let { it * 2 })?.let { 20_000.0 / (it / 1000.0) } }
            .maxOrNull()
            ?.times(0.95)
    }

    class Load(val activity: ActivitySummary, val intensity: Double, val load: Double)

    /** Training load of every activity, oldest first, each judged against your fitness at the time. */
    fun loads(activities: List<ActivitySummary>): List<Load> {
        val sorted = activities.sortedBy { it.startTime }
        return sorted.map { a ->
            val norm = a.normSpeedMps
                ?: if (a.movingTimeMs > 0) a.distanceM / (a.movingTimeMs / 1000.0) else 0.0
            val threshold = when (a.type) {
                ActivityType.RIDE -> rideThresholdAt(sorted, a.startTime) ?: DEFAULT_RIDE_THRESHOLD
                else -> thresholdSpeed(vdotAt(sorted, a.startTime) ?: DEFAULT_VDOT)
            }
            val intensity = (norm / threshold).coerceIn(0.0, 1.5)
            val hours = a.movingTimeMs / 3_600_000.0
            Load(a, intensity, hours * intensity.pow(2) * 100.0)
        }
    }

    class Day(val date: LocalDate, val load: Double, val fitness: Double, val fatigue: Double) {
        val form: Double get() = fitness - fatigue
    }

    /** Daily Fitness/Fatigue/Form from the first activity to today. */
    fun daily(loads: List<Load>, today: LocalDate = LocalDate.now()): List<Day> {
        if (loads.isEmpty()) return emptyList()
        val zone = ZoneId.systemDefault()
        val byDay = loads.groupBy { Instant.ofEpochMilli(it.activity.startTime).atZone(zone).toLocalDate() }
            .mapValues { (_, l) -> l.sumOf { it.load } }
        val start = byDay.keys.min()
        val kFit = 1 - exp(-1.0 / 42)
        val kFat = 1 - exp(-1.0 / 7)
        var fit = 0.0
        var fat = 0.0
        val out = ArrayList<Day>()
        var d = start
        while (!d.isAfter(today)) {
            val load = byDay[d] ?: 0.0
            fit += (load - fit) * kFit
            fat += (load - fat) * kFat
            out += Day(d, load, fit, fat)
            d = d.plusDays(1)
        }
        return out
    }

    /** A plain-language reading of Form. */
    fun formLabel(form: Double): String = when {
        form > 15 -> "Very fresh: you may be losing fitness"
        form > 5 -> "Fresh: good moment for a race or hard session"
        form > -10 -> "Balanced"
        form > -25 -> "Productive training: some fatigue"
        else -> "Very tired: risk of overreaching, consider rest"
    }

    fun intensityLabel(load: Double): String = when {
        load < 25 -> "Easy"
        load < 60 -> "Moderate"
        load < 110 -> "Hard"
        else -> "Very hard"
    }

    /** VO2max-style score shown to the user (VDOT), with a rough fitness level. */
    fun vdotLevel(vdot: Double): String = when {
        vdot < 30 -> "Beginner"
        vdot < 40 -> "Recreational"
        vdot < 50 -> "Trained"
        vdot < 60 -> "Well trained"
        else -> "Elite"
    }

}
