@file:OptIn(ExperimentalMaterial3Api::class)

package com.running.tracker.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.running.tracker.data.ActivityStore
import com.running.tracker.model.ActivitySummary
import com.running.tracker.model.ActivityType
import com.running.tracker.settings.Settings
import com.running.tracker.stats.Fitness
import com.running.tracker.stats.Stats
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters
import java.util.Locale
import kotlin.math.roundToInt

private enum class Period(val label: String) { WEEKS("Weeks"), MONTHS("Months"), YEARS("Years") }
private enum class Metric(val label: String) { DISTANCE("Distance"), TIME("Time"), ELEVATION("Elevation"), COUNT("Activities") }

private class ProgressData(
    val all: List<ActivitySummary>,
    val loads: List<Fitness.Load>,
    val days: List<Fitness.Day>,
)

@Composable
fun ProgressScreen(store: ActivityStore) {
    val changes by store.changes.collectAsState()
    val units = Settings.state.collectAsState().value.units // read so the screen redraws when units change
    var data by remember { mutableStateOf<ProgressData?>(null) }
    var type by remember { mutableStateOf<ActivityType?>(null) }
    var period by remember { mutableStateOf(Period.WEEKS) }
    var metric by remember { mutableStateOf(Metric.DISTANCE) }

    LaunchedEffect(changes) {
        data = withContext(Dispatchers.IO) {
            store.backfill() // compute training load for activities saved by older versions
            val all = store.list()
            val loads = Fitness.loads(all)
            ProgressData(all, loads, Fitness.daily(loads))
        }
    }

    val d = data
    if (d == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        return
    }
    val zone = ZoneId.systemDefault()
    val filtered = d.all.filter { type == null || it.type == type }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text("Progress", style = MaterialTheme.typography.headlineMedium)
        if (d.all.isEmpty()) {
            Text("Record or import a few activities to see your progress here.")
            return@Column
        }

        ChipRow(listOf<ActivityType?>(null) + ActivityType.entries, type, { it?.label ?: "All" }) { type = it }

        // ---- Totals over time ----
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ChipRow(Period.entries.toList(), period, { it.label }) { period = it }
                ChipRow(Metric.entries.toList(), metric, { it.label }) { metric = it }
                val buckets = remember(filtered, period, zone, units) { buckets(filtered, period, zone) }
                val values = buckets.map { (_, list) -> metricValue(list, metric) }
                BarChart(
                    labels = buckets.map { it.first },
                    values = values,
                    yLabel = { metricAxisLabel(it, metric) },
                    yUnit = metricUnit(metric),
                    labelEvery = if (period == Period.WEEKS) 3 else if (period == Period.MONTHS) 2 else 1,
                )
                val current = values.lastOrNull() ?: 0.0
                val previous = values.dropLast(1).lastOrNull() ?: 0.0
                val periodName = when (period) {
                    Period.WEEKS -> "This week"
                    Period.MONTHS -> "This month"
                    Period.YEARS -> "This year"
                }
                Text(
                    "$periodName: ${metricText(current, metric)} · previous: ${metricText(previous, metric)}",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }

        // ---- Highlights ----
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Highlights", style = MaterialTheme.typography.titleMedium)
                val today = LocalDate.now(zone)
                val ytd = filtered.filter { it.date(zone).year == today.year }
                val lastYearSameTime = filtered.filter {
                    val dt = it.date(zone)
                    dt.year == today.year - 1 && dt.dayOfYear <= today.dayOfYear
                }
                Row {
                    StatTile("Year to date", Fmt.distance(ytd.sumOf { it.distanceM }), Modifier.weight(1f), compact = true)
                    StatTile("Same time last year", Fmt.distance(lastYearSameTime.sumOf { it.distanceM }), Modifier.weight(1f), compact = true)
                }
                Row {
                    StatTile("Weekly streak", Measure(weeklyStreak(filtered, zone).toString(), "weeks"), Modifier.weight(1f), compact = true)
                    StatTile(
                        "Longest",
                        filtered.maxByOrNull { it.distanceM }?.let { Fmt.distance(it.distanceM) } ?: Measure("–", ""),
                        Modifier.weight(1f),
                        compact = true,
                    )
                }
                Row {
                    StatTile("Activities", filtered.size.toString(), Modifier.weight(1f), compact = true)
                    StatTile("Total time", Fmt.duration(filtered.sumOf { it.movingTimeMs }), Modifier.weight(1f), compact = true)
                }
            }
        }

        RecoveryCard()
        FitnessCard(d)
        RunnerCard(d.all)
        PrProgressionCard(d.all, zone)
    }
}

// ---------------------------------------------------------------- fitness

@Composable
private fun FitnessCard(d: ProgressData) {
    val last = d.days.lastOrNull() ?: return
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Fitness & training load", style = MaterialTheme.typography.titleMedium)
            Row {
                StatTile("Fitness", last.fitness.roundToInt().toString(), Modifier.weight(1f), compact = true)
                StatTile("Fatigue", last.fatigue.roundToInt().toString(), Modifier.weight(1f), compact = true)
                StatTile("Form", (if (last.form > 0) "+" else "") + last.form.roundToInt(), Modifier.weight(1f), compact = true)
            }
            Text(Fitness.formLabel(last.form), style = MaterialTheme.typography.bodyMedium)

            val recent = d.days.takeLast(90)
            if (recent.size >= 2) {
                val first = recent.first().date
                LineChart(
                    xs = recent.map { ChronoUnit.DAYS.between(first, it.date).toDouble() },
                    ys = recent.map { it.fitness },
                    ys2 = recent.map { it.fatigue },
                    legend = listOf("Fitness (6 weeks)", "Fatigue (1 week)"),
                    xLabel = { first.plusDays(it.toLong()).format(DateTimeFormatter.ofPattern("d MMM", Locale.getDefault())) },
                    yLabel = { it.roundToInt().toString() },
                    xUnit = "", yUnit = "load",
                    yMinOverride = 0.0, minYRange = 20.0, fill = false,
                )
            }
            val week = d.loads.filter { it.activity.startTime >= System.currentTimeMillis() - 7 * 86_400_000L }
            Text(
                "Load this week: ${week.sumOf { it.load }.roundToInt()} over ${week.size} activit${if (week.size == 1) "y" else "ies"}",
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                "Estimated from pace and terrain, without heart rate. Each activity scores its duration × intensity², " +
                    "where intensity compares your effort to your threshold pace (100 ≈ one hour all-out). " +
                    "Fitness is your load averaged over 6 weeks, Fatigue over 1 week, Form is the difference.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** VO2max estimate, threshold pace and race predictions from recent run efforts. */
@Composable
private fun RunnerCard(all: List<ActivitySummary>) {
    val vdot = Fitness.vdotAt(all, System.currentTimeMillis()) ?: return
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Running fitness", style = MaterialTheme.typography.titleMedium)
            Row {
                StatTile("VO2max estimate", Measure(String.format(Locale.US, "%.1f", vdot), ""), Modifier.weight(1f), compact = true)
                StatTile("Threshold pace", Fmt.pace(Fmt.bigUnitM / Fitness.thresholdSpeed(vdot)), Modifier.weight(1f), compact = true)
            }
            Text("Level: ${Fitness.vdotLevel(vdot)}", style = MaterialTheme.typography.bodyMedium)
            Text("Race predictions", style = MaterialTheme.typography.titleSmall)
            listOf(5_000 to "5K", 10_000 to "10K", 21_097 to "Half marathon", 42_195 to "Marathon").forEach { (m, name) ->
                val sec = Fitness.predictSeconds(vdot, m.toDouble())
                Row {
                    Text(name, Modifier.weight(1f))
                    Text(Fmt.clock((sec * 1000).toLong()), Modifier.weight(0.7f), style = MaterialTheme.typography.titleSmall)
                    Text(Fmt.pace(sec / (m / Fmt.bigUnitM)).toString(), style = MaterialTheme.typography.bodySmall)
                }
            }
            Text(
                "Based on your best run efforts of the last 90 days (Jack Daniels' VDOT). " +
                    "Efforts inside training runs are usually slower than races, so this tends to underestimate.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** Best time per month for a chosen distance. */
@Composable
private fun PrProgressionCard(all: List<ActivitySummary>, zone: ZoneId) {
    val runs = all.filter { it.type != ActivityType.RIDE }
    val distances = listOf(1_000, 5_000, 10_000, 21_097).filter { d -> runs.any { it.bestEfforts.containsKey(d) } }
    if (distances.isEmpty()) return
    var selected by remember { mutableStateOf(distances.first()) }
    if (selected !in distances) selected = distances.first()

    val monthly = runs.mapNotNull { a -> a.bestEfforts[selected]?.let { a.date(zone).withDayOfMonth(1) to it } }
        .groupBy({ it.first }, { it.second })
        .mapValues { (_, v) -> v.min() }
        .toSortedMap()

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Best efforts by month", style = MaterialTheme.typography.titleMedium)
            ChipRow(distances, selected, { Stats.effortLabel(it) }) { selected = it }
            if (monthly.size >= 2) {
                val first = monthly.firstKey()
                LineChart(
                    xs = monthly.keys.map { ChronoUnit.MONTHS.between(first, it).toDouble() },
                    ys = monthly.values.map { it / 1000.0 },
                    xLabel = { first.plusMonths(it.toLong()).format(DateTimeFormatter.ofPattern("MMM yy", Locale.getDefault())) },
                    yLabel = { Fmt.clock((it * 1000).toLong()) },
                    xUnit = "", yUnit = "time",
                    yStep = { timeStep(it) }, invertY = true, fill = false, minYRange = 30.0,
                )
            }
            monthly.entries.toList().takeLast(6).reversed().forEach { (month, ms) ->
                Row {
                    Text(month.format(DateTimeFormatter.ofPattern("MMMM yyyy", Locale.getDefault())), Modifier.weight(1f))
                    Text(Fmt.clock(ms), style = MaterialTheme.typography.titleSmall)
                }
            }
            val pr = monthly.values.minOrNull()
            if (pr != null) Text("Personal record: ${Fmt.clock(pr)}", style = MaterialTheme.typography.bodyMedium)
        }
    }
}

// ---------------------------------------------------------------- helpers

@Composable
private fun <T> ChipRow(options: List<T>, selected: T, label: (T) -> String, onSelect: (T) -> Unit) {
    Row(
        Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        options.forEach { o ->
            FilterChip(selected = o == selected, onClick = { onSelect(o) }, label = { Text(label(o)) })
        }
    }
}

private fun ActivitySummary.date(zone: ZoneId): LocalDate = Instant.ofEpochMilli(startTime).atZone(zone).toLocalDate()

private fun buckets(list: List<ActivitySummary>, period: Period, zone: ZoneId): List<Pair<String, List<ActivitySummary>>> {
    val today = LocalDate.now(zone)
    return when (period) {
        Period.WEEKS -> {
            val thisWeek = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
            val fmt = DateTimeFormatter.ofPattern("d MMM", Locale.getDefault())
            (11 downTo 0).map { i ->
                val start = thisWeek.minusWeeks(i.toLong())
                start.format(fmt) to list.filter { val d = it.date(zone); !d.isBefore(start) && d.isBefore(start.plusWeeks(1)) }
            }
        }
        Period.MONTHS -> {
            val thisMonth = today.withDayOfMonth(1)
            val fmt = DateTimeFormatter.ofPattern("MMM", Locale.getDefault())
            (11 downTo 0).map { i ->
                val start = thisMonth.minusMonths(i.toLong())
                start.format(fmt) to list.filter { val d = it.date(zone); !d.isBefore(start) && d.isBefore(start.plusMonths(1)) }
            }
        }
        Period.YEARS -> {
            val firstYear = list.minOfOrNull { it.date(zone).year } ?: today.year
            (firstYear..today.year).map { y -> y.toString() to list.filter { it.date(zone).year == y } }
        }
    }
}

private fun metricValue(list: List<ActivitySummary>, m: Metric): Double = when (m) {
    Metric.DISTANCE -> Fmt.inBigUnit(list.sumOf { it.distanceM })
    Metric.TIME -> list.sumOf { it.movingTimeMs } / 3_600_000.0
    Metric.ELEVATION -> Fmt.elevationValue(list.sumOf { it.elevationGainM })
    Metric.COUNT -> list.size.toDouble()
}

private fun metricUnit(m: Metric) = when (m) {
    Metric.DISTANCE -> Fmt.bigUnit
    Metric.TIME -> "h"
    Metric.ELEVATION -> Fmt.elevationUnit
    Metric.COUNT -> ""
}

private fun metricAxisLabel(v: Double, m: Metric): String = when {
    m == Metric.COUNT || v >= 10 || v == 0.0 -> v.roundToInt().toString()
    else -> String.format(Locale.US, "%.1f", v)
}

private fun metricText(v: Double, m: Metric): String = when (m) {
    Metric.DISTANCE -> Fmt.distance(v * Fmt.bigUnitM).toString()
    Metric.TIME -> Fmt.duration((v * 3_600_000).toLong()).toString()
    Metric.ELEVATION -> "${v.roundToInt()} ${Fmt.elevationUnit}"
    Metric.COUNT -> v.roundToInt().toString()
}

/** Consecutive weeks (ending this week or last week) with at least one activity. */
private fun weeklyStreak(list: List<ActivitySummary>, zone: ZoneId): Int {
    val weeks = list.map { it.date(zone).with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)) }.toSet()
    var week = LocalDate.now(zone).with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
    if (week !in weeks) week = week.minusWeeks(1) // this week may not have started yet
    var n = 0
    while (week in weeks) {
        n++
        week = week.minusWeeks(1)
    }
    return n
}

/** Last night's sleep, HRV and resting heart rate vs. your usual (Health Connect). */
@Composable
private fun RecoveryCard() {
    val context = androidx.compose.ui.platform.LocalContext.current
    val hs = Settings.state.collectAsState().value
    if (!hs.hcRecovery) return
    var r by remember { mutableStateOf<com.running.tracker.health.HealthData.Recovery?>(null) }
    LaunchedEffect(hs.hcRecovery, hs.hcResting) {
        r = withContext(Dispatchers.IO) { com.running.tracker.health.HealthData.recovery(context, hs.hcResting) }
    }
    val rec = r ?: return
    if (rec.lastSleep == null && rec.lastHrvMs == null && rec.lastRestingHr == null) return
    fun hm(d: java.time.Duration) = "${d.toHours()} h ${String.format(Locale.US, "%02d", d.toMinutes() % 60)}"
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Recovery", style = MaterialTheme.typography.titleMedium)
            Row {
                rec.lastSleep?.let { StatTile("Last night's sleep", hm(it), Modifier.weight(1f), compact = true) }
                rec.lastHrvMs?.let { StatTile("HRV", Measure(it.roundToInt().toString(), "ms"), Modifier.weight(1f), compact = true) }
                rec.lastRestingHr?.let { StatTile("Resting HR", Measure(it.toString(), "bpm"), Modifier.weight(1f), compact = true) }
            }
            // Plain-language reading against the previous two weeks.
            val notes = buildList {
                val sleep = rec.lastSleep
                val avgSleep = rec.averageSleep
                if (sleep != null && avgSleep != null) {
                    add(if (sleep < avgSleep.minusMinutes(45)) "Shorter sleep than usual (${hm(avgSleep)})" else "Sleep close to your usual (${hm(avgSleep)})")
                }
                val hrv = rec.lastHrvMs
                val avgHrv = rec.averageHrvMs
                if (hrv != null && avgHrv != null) {
                    add(if (hrv < avgHrv * 0.85) "HRV below your usual (${avgHrv.roundToInt()} ms): take it easy" else "HRV normal for you (${avgHrv.roundToInt()} ms)")
                }
                val rhr = rec.lastRestingHr
                val avgRhr = rec.averageRestingHr
                if (rhr != null && avgRhr != null && rhr >= avgRhr + 5) add("Resting heart rate higher than usual ($avgRhr bpm)")
            }
            notes.forEach { Text("• $it", style = MaterialTheme.typography.bodyMedium) }
            Text(
                "From Health Connect (your watch or health apps). A guide, not medical advice.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

