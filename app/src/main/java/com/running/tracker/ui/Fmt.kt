package com.running.tracker.ui

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

object Fmt {
    fun duration(ms: Long): String {
        val total = (ms / 1000).coerceAtLeast(0)
        val h = total / 3600
        val m = (total % 3600) / 60
        val s = total % 60
        return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s)
        else String.format(Locale.US, "%d:%02d", m, s)
    }

    fun km(meters: Double): String = String.format(Locale.US, "%.2f", meters / 1000.0)

    /** Seconds per km, or null when there isn't enough data. */
    fun paceSecPerKm(meters: Double, ms: Long): Double? =
        if (meters < 10.0 || ms <= 0) null else (ms / 1000.0) / (meters / 1000.0)

    fun pace(secPerKm: Double?): String {
        if (secPerKm == null || !secPerKm.isFinite() || secPerKm <= 0 || secPerKm >= 3600) return "--:--"
        val total = secPerKm.roundToInt()
        return String.format(Locale.US, "%d:%02d", total / 60, total % 60)
    }

    fun paceFromSpeed(mps: Double?): String =
        pace(if (mps == null || mps < 0.3) null else 1000.0 / mps)

    fun speedKmh(meters: Double, ms: Long): String =
        if (ms <= 0) "0.0" else String.format(Locale.US, "%.1f", meters / (ms / 1000.0) * 3.6)

    fun speedKmh(mps: Double?): String =
        String.format(Locale.US, "%.1f", (mps ?: 0.0) * 3.6)

    fun meters(m: Double): String = "${m.roundToInt()} m"

    private val dateFormat = DateTimeFormatter.ofPattern("EEE d MMM yyyy · HH:mm", Locale.getDefault())

    fun date(ms: Long): String =
        dateFormat.format(Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()))
}
