package com.running.tracker.ui

import com.running.tracker.model.ActivityType
import com.running.tracker.settings.Settings
import com.running.tracker.settings.SpeedDisplay
import com.running.tracker.settings.Units
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** A formatted number and its unit, kept apart so screens can style them differently. */
data class Measure(val value: String, val unit: String) {
    override fun toString(): String = if (unit.isEmpty()) value else "$value $unit"
}

/**
 * Formats values using the unit settings. Times and distances use the largest common
 * unit that keeps the value at 1 or more (45 s, 12:34 min, 1:02:34 h; 850 m, 1.234 km),
 * while keeping second and metre precision.
 */
object Fmt {
    const val METERS_PER_MILE = 1609.344
    private const val FEET_PER_METER = 3.28084

    private val imperial get() = Settings.current.units == Units.IMPERIAL

    /** Length of the big distance unit (1 km or 1 mile) in metres; also the split length. */
    val bigUnitM: Double get() = if (imperial) METERS_PER_MILE else 1000.0
    val bigUnit: String get() = if (imperial) "mi" else "km"

    // ---- Distance ----

    fun distance(meters: Double): Measure {
        val m = meters.coerceAtLeast(0.0)
        return if (imperial) {
            val miles = m / METERS_PER_MILE
            if (miles < 1.0) Measure((m * FEET_PER_METER).roundToLong().toString(), "ft")
            else Measure(decimals(miles, if (miles < 100) 3 else 1), "mi")
        } else {
            if (m < 1000.0) Measure(m.roundToLong().toString(), "m")
            else Measure(decimals(m / 1000.0, if (m < 100_000) 3 else 1), "km")
        }
    }

    /** Distance in the big unit only (axis labels, split labels). */
    fun inBigUnit(meters: Double): Double = meters / bigUnitM

    // ---- Elevation ----

    fun elevation(meters: Double): Measure =
        if (imperial) Measure((meters * FEET_PER_METER).roundToLong().toString(), "ft")
        else Measure(meters.roundToLong().toString(), "m")

    fun elevationValue(meters: Double): Double = if (imperial) meters * FEET_PER_METER else meters
    val elevationUnit: String get() = if (imperial) "ft" else "m"

    /** Stride length: metres, or feet and inches style decimal feet in imperial. */
    fun stride(meters: Double): Measure =
        if (imperial) Measure(decimals(meters * FEET_PER_METER, 2), "ft") else Measure(decimals(meters, 2), "m")

    // ---- Time ----

    fun duration(ms: Long): Measure {
        val total = (ms / 1000).coerceAtLeast(0)
        val h = total / 3600
        val m = (total % 3600) / 60
        val s = total % 60
        return when {
            h > 0 -> Measure(String.format(Locale.US, "%d:%02d:%02d", h, m, s), "h")
            m > 0 -> Measure(String.format(Locale.US, "%d:%02d", m, s), "min")
            else -> Measure(s.toString(), "s")
        }
    }

    /** Clock-style h:mm:ss or m:ss without a unit, for tables. */
    fun clock(ms: Long): String {
        val total = (ms / 1000).coerceAtLeast(0)
        val h = total / 3600
        val m = (total % 3600) / 60
        val s = total % 60
        return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s)
        else String.format(Locale.US, "%d:%02d", m, s)
    }

    // ---- Pace & speed ----

    /** Seconds per big unit (km or mile), or null when it can't be computed. */
    fun paceSec(meters: Double, ms: Long): Double? =
        if (meters < 10.0 || ms <= 0) null else (ms / 1000.0) / (meters / bigUnitM)

    fun paceSecFromSpeed(mps: Double?): Double? =
        if (mps == null || mps < 0.3) null else bigUnitM / mps

    fun pace(secPerUnit: Double?): Measure {
        val unit = "min/$bigUnit"
        if (secPerUnit == null || !secPerUnit.isFinite() || secPerUnit <= 0 || secPerUnit >= 3600) {
            return Measure("--:--", unit)
        }
        val total = secPerUnit.roundToInt()
        return Measure(String.format(Locale.US, "%d:%02d", total / 60, total % 60), unit)
    }

    fun speedValue(mps: Double): Double = if (imperial) mps * 3600 / METERS_PER_MILE else mps * 3.6
    val speedUnit: String get() = if (imperial) "mph" else "km/h"

    fun speed(mps: Double?): Measure = Measure(decimals(speedValue(mps ?: 0.0), 1), speedUnit)

    fun speed(meters: Double, ms: Long): Measure =
        speed(if (ms <= 0) 0.0 else meters / (ms / 1000.0))

    /** Pace or speed for an activity type, as chosen in settings. */
    fun rate(type: ActivityType, meters: Double, ms: Long): Measure =
        if (Settings.current.displayFor(type) == SpeedDisplay.PACE) pace(paceSec(meters, ms)) else speed(meters, ms)

    fun rateFromSpeed(type: ActivityType, mps: Double?): Measure =
        if (Settings.current.displayFor(type) == SpeedDisplay.PACE) pace(paceSecFromSpeed(mps)) else speed(mps)

    fun usesPace(type: ActivityType): Boolean = Settings.current.displayFor(type) == SpeedDisplay.PACE

    // ---- Dates ----

    private val dateFormat = DateTimeFormatter.ofPattern("EEE d MMM yyyy · HH:mm", Locale.getDefault())

    fun date(ms: Long): String =
        dateFormat.format(Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()))

    fun decimals(v: Double, n: Int): String = String.format(Locale.US, "%.${n}f", v)
}
