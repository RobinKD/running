@file:OptIn(ExperimentalMaterial3Api::class)

package com.running.tracker.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.running.tracker.model.ActivityType
import com.running.tracker.settings.ChartSmoothing
import com.running.tracker.settings.Settings
import com.running.tracker.settings.Units
import com.running.tracker.stats.Analysis
import com.running.tracker.stats.ProfilePoint
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt

private enum class ChartKind(val label: String) {
    PACE("Pace"),
    GAP("Grade-adjusted pace"),
    SPEED("Speed"),
    ELEVATION("Elevation"),
    GRADE("Grade"),
    CADENCE("Cadence"),
    STRIDE("Stride length"),
    HEART_RATE("Heart rate"),
}

private class ChartSeries(val xs: List<Double>, val ys: List<Double>, val low: Double, val high: Double)

/** Chart picker for one activity, with distance or time on the X axis. */
@Composable
fun ActivityCharts(profile: List<ProfilePoint>, type: ActivityType, heartRate: List<Pair<Long, Int>> = emptyList()) {
    if (profile.size < 3) {
        Text("Not enough points were recorded in this activity to draw charts.", style = MaterialTheme.typography.bodyMedium)
        return
    }
    val units = Settings.state.value.units
    val smoothing = Settings.state.value.chartSmoothing
    val hasAlt = remember(profile) { profile.count { it.alt != null } >= 3 }
    val hasSteps = remember(profile) { profile.count { it.steps != null } >= 3 && (profile.last().steps ?: 0) > 0 }
    val kinds = buildList {
        if (type != ActivityType.RIDE) add(ChartKind.PACE)
        if (type != ActivityType.RIDE && hasAlt) add(ChartKind.GAP)
        add(ChartKind.SPEED)
        if (hasAlt) { add(ChartKind.ELEVATION); add(ChartKind.GRADE) }
        if (hasSteps) { add(ChartKind.CADENCE); add(ChartKind.STRIDE) }
        if (heartRate.size >= 3) add(ChartKind.HEART_RATE)
    }
    // Only offer charts that have something to show.
    val available = remember(profile, units, smoothing, heartRate) {
        kinds.filter { buildSeries(profile, it, byTime = false, smoothing, heartRate) != null }
    }
    if (available.isEmpty()) {
        Text(
            if ((profile.lastOrNull()?.distM ?: 0.0) < 1.0) "No movement was recorded in this activity, so there's nothing to chart."
            else "This activity is too short to chart.",
            style = MaterialTheme.typography.bodyMedium,
        )
        return
    }
    var kind by remember { mutableStateOf(if (Fmt.usesPace(type) && type != ActivityType.RIDE) ChartKind.PACE else ChartKind.SPEED) }
    if (kind !in available) kind = available.first()
    var byTime by remember { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            available.forEach { k -> FilterChip(selected = k == kind, onClick = { kind = k }, label = { Text(k.label) }) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = !byTime, onClick = { byTime = false }, label = { Text("By distance") })
            FilterChip(selected = byTime, onClick = { byTime = true }, label = { Text("By time") })
        }
        val series = remember(profile, kind, byTime, units, smoothing, heartRate) { buildSeries(profile, kind, byTime, smoothing, heartRate) }
        if (series == null) {
            Text("Not enough data for this chart", style = MaterialTheme.typography.bodyMedium)
            return@Column
        }
        val xLabel: (Double) -> String = if (byTime) { x -> Fmt.clock((x * 60_000).toLong()) } else { x -> axisLabel(x) }
        val xUnit = if (byTime) "time" else Fmt.bigUnit
        when (kind) {
            ChartKind.PACE, ChartKind.GAP -> LineChart(
                xs = series.xs, ys = series.ys, xLabel = xLabel, yLabel = { Fmt.clock((it * 1000).toLong()) },
                xUnit = xUnit, yUnit = "min/${Fmt.bigUnit}", yStep = { timeStep(it) }, invertY = true,
                yMinOverride = series.low, yMaxOverride = series.high, minYRange = 30.0, fill = false,
            )
            ChartKind.SPEED -> LineChart(
                xs = series.xs, ys = series.ys, xLabel = xLabel, yLabel = { axisLabel(it) },
                xUnit = xUnit, yUnit = Fmt.speedUnit, yMinOverride = 0.0, yMaxOverride = series.high, minYRange = 5.0,
            )
            ChartKind.ELEVATION -> LineChart(
                xs = series.xs, ys = series.ys, xLabel = xLabel, yLabel = { axisLabel(it) },
                xUnit = xUnit, yUnit = Fmt.elevationUnit, minYRange = if (units == Units.IMPERIAL) 30.0 else 10.0,
                height = 150.dp,
            )
            ChartKind.GRADE -> LineChart(
                xs = series.xs, ys = series.ys, xLabel = xLabel, yLabel = { "${it.roundToInt()}%" },
                xUnit = xUnit, yUnit = "grade", minYRange = 6.0, fill = false,
                yMinOverride = series.low, yMaxOverride = series.high,
            )
            ChartKind.CADENCE -> LineChart(
                xs = series.xs, ys = series.ys, xLabel = xLabel, yLabel = { it.roundToInt().toString() },
                xUnit = xUnit, yUnit = "spm", minYRange = 20.0, fill = false,
                yMinOverride = series.low, yMaxOverride = series.high,
            )
            ChartKind.HEART_RATE -> LineChart(
                xs = series.xs, ys = series.ys, xLabel = xLabel, yLabel = { it.roundToInt().toString() },
                xUnit = xUnit, yUnit = "bpm", minYRange = 20.0, fill = false,
                yMinOverride = series.low, yMaxOverride = series.high,
            )
            ChartKind.STRIDE -> LineChart(
                xs = series.xs, ys = series.ys, xLabel = xLabel, yLabel = { String.format(Locale.US, "%.2f", it) },
                xUnit = xUnit, yUnit = if (units == Units.IMPERIAL) "ft" else "m", minYRange = 0.2, fill = false,
                yMinOverride = series.low, yMaxOverride = series.high,
            )
        }
        val avg = series.ys.average()
        Text(
            when (kind) {
                ChartKind.PACE, ChartKind.GAP -> "Average ${Fmt.pace(avg)}"
                ChartKind.SPEED -> "Average ${Fmt.decimals(avg, 1)} ${Fmt.speedUnit}"
                ChartKind.ELEVATION -> "Range ${series.ys.min().roundToInt()}–${series.ys.max().roundToInt()} ${Fmt.elevationUnit}"
                ChartKind.GRADE -> "Steepest ${series.ys.max().roundToInt()}% up, ${(-series.ys.min()).roundToInt()}% down"
                ChartKind.CADENCE -> "Average ${avg.roundToInt()} steps/min"
                ChartKind.HEART_RATE -> "Average ${avg.roundToInt()} bpm · max ${series.ys.max().roundToInt()} bpm"
                ChartKind.STRIDE -> "Average ${String.format(Locale.US, "%.2f", avg)} ${if (units == Units.IMPERIAL) "ft" else "m"}"
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

private fun axisLabel(v: Double): String = when {
    v == 0.0 -> "0"
    kotlin.math.abs(v) >= 10 -> v.roundToInt().toString()
    else -> String.format(Locale.US, "%.2f", v).trimEnd('0').trimEnd('.')
}

private const val MAX_POINTS = 300

/** Centred moving average over [radius] neighbours on each side (0 = unchanged). */
private fun smooth(pts: List<Pair<Double, Double>>, radius: Int): List<Pair<Double, Double>> {
    if (radius <= 0 || pts.size < 3) return pts
    return pts.indices.map { i ->
        val from = maxOf(0, i - radius)
        val to = minOf(pts.lastIndex, i + radius)
        var sum = 0.0
        for (k in from..to) sum += pts[k].second
        pts[i].first to sum / (to - from + 1)
    }
}

private fun buildSeries(
    profile: List<ProfilePoint>,
    kind: ChartKind,
    byTime: Boolean,
    smoothing: ChartSmoothing,
    heartRate: List<Pair<Long, Int>> = emptyList(),
): ChartSeries? {
    if (kind == ChartKind.HEART_RATE) return finishSeries(heartRatePoints(profile, heartRate, byTime), kind, smoothing)
    // Averaging window from the smoothing setting, shorter for short activities so they still get a chart.
    val totalS = (profile.lastOrNull()?.movingMs ?: 0L) / 1000.0
    val window = minOf(smoothing.windowS, (totalS / 8).coerceAtLeast(5.0))
    val cadenceWindow = minOf(
        maxOf(smoothing.windowS, 10.0),
        ((profile.last().time - profile.first().time) / 1000.0 / 8).coerceAtLeast(10.0),
    )
    val raw: List<Double?> = when (kind) {
        ChartKind.PACE -> Analysis.rollingSpeed(profile, window).map { v -> v?.takeIf { it >= 0.3 }?.let { Fmt.bigUnitM / it } }
        ChartKind.GAP -> Analysis.rollingSpeed(profile, window, gradeAdjusted = true).map { v -> v?.takeIf { it >= 0.3 }?.let { Fmt.bigUnitM / it } }
        ChartKind.SPEED -> Analysis.rollingSpeed(profile, window).map { v -> v?.let { Fmt.speedValue(it) } }
        ChartKind.ELEVATION -> Analysis.smoothedAltitude(profile).map { a -> a?.let { Fmt.elevationValue(it) } }
        ChartKind.GRADE -> Analysis.grades(profile).map { g -> g?.let { it * 100 } }
        ChartKind.CADENCE -> Analysis.cadence(profile, cadenceWindow).map { c -> c?.takeIf { it > 20 } }
        ChartKind.STRIDE -> Analysis.strideLength(profile, cadenceWindow).map { s ->
            s?.let { if (Settings.current.units == Units.IMPERIAL) it * 3.28084 else it }
        }
        ChartKind.HEART_RATE -> emptyList() // handled above
    }
    val pts = profile.indices.mapNotNull { i ->
        val y = raw[i] ?: return@mapNotNull null
        val x = if (byTime) profile[i].movingMs / 60_000.0 else Fmt.inBigUnit(profile[i].distM)
        x to y
    }.distinctBy { it.first }
    return finishSeries(pts, kind, smoothing)
}

/** Places heart-rate samples (time, bpm) on the activity's distance or moving-time axis. */
private fun heartRatePoints(profile: List<ProfilePoint>, heartRate: List<Pair<Long, Int>>, byTime: Boolean): List<Pair<Double, Double>> {
    if (profile.size < 2) return emptyList()
    val times = profile.map { it.time }
    return heartRate.mapNotNull { (t, bpm) ->
        if (t < times.first() || t > times.last() || bpm !in 30..250) return@mapNotNull null
        var i = times.binarySearch(t)
        if (i < 0) i = (-i - 1).coerceAtMost(times.lastIndex)
        val p = profile[i]
        (if (byTime) p.movingMs / 60_000.0 else Fmt.inBigUnit(p.distM)) to bpm.toDouble()
    }.distinctBy { it.first }
}

private fun finishSeries(pts: List<Pair<Double, Double>>, kind: ChartKind, smoothing: ChartSmoothing): ChartSeries? {
    if (pts.size < 2) return null
    val downsampled = if (pts.size <= MAX_POINTS) pts else {
        val step = pts.size.toDouble() / MAX_POINTS
        List(MAX_POINTS) { pts[(it * step).toInt()] } + pts.last()
    }
    val sampled = smooth(downsampled, if (kind == ChartKind.ELEVATION) smoothing.radius / 2 else smoothing.radius)
    // Ignore the most extreme 5% so one bad GPS stretch doesn't squash the chart.
    val sorted = sampled.map { it.second }.sorted()
    val low = sorted[(sorted.size * 0.05).toInt()]
    val high = sorted[((sorted.size - 1) * 0.95).toInt()]
    return ChartSeries(sampled.map { it.first }, sampled.map { it.second }, low, max(high, low + 1e-6))
}
