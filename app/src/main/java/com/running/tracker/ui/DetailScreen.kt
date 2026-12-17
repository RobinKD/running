package com.running.tracker.ui

import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.running.tracker.data.ActivityStore
import com.running.tracker.log.AppLog
import com.running.tracker.model.ActivitySummary
import com.running.tracker.model.TrackPoint
import com.running.tracker.settings.Settings
import com.running.tracker.settings.Units
import com.running.tracker.stats.ProfilePoint
import com.running.tracker.stats.Split
import com.running.tracker.health.HealthData
import com.running.tracker.stats.Analysis
import com.running.tracker.stats.Fitness
import com.running.tracker.stats.Stats
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private class Loaded(val summary: ActivitySummary?, val points: List<TrackPoint>)

@Composable
fun DetailScreen(store: ActivityStore, id: String, onBack: () -> Unit, onOpenMap: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var loaded by remember(id) { mutableStateOf<Loaded?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }
    var chooseFormat by remember { mutableStateOf(false) }

    var load by remember(id) { mutableStateOf<Fitness.Load?>(null) }
    var health by remember(id) { mutableStateOf<HealthInfo?>(null) }
    LaunchedEffect(id) {
        loaded = withContext(Dispatchers.IO) { Loaded(store.summary(id), store.points(id)) }
        // Training load needs your other activities (fitness at the time).
        load = withContext(Dispatchers.IO) { Fitness.loads(store.list()).firstOrNull { it.activity.id == id } }
        // Health Connect data, only for the parts switched on in settings.
        val sum = loaded?.summary
        val hs = Settings.current
        if (sum != null && (hs.hcHeartRate || hs.hcWeight)) {
            health = withContext(Dispatchers.IO) {
                val hr = if (hs.hcHeartRate) HealthData.heartRate(context, sum.startTime, sum.endTime) else emptyList()
                HealthInfo(
                    heartRate = hr,
                    maxHr = if (hr.isNotEmpty()) maxOf(HealthData.maxHeartRate(context) ?: 0, hr.maxOf { it.second }) else null,
                    restingHr = if (hs.hcResting) HealthData.restingHeartRate(context, 30).lastOrNull { it.first <= sum.startTime }?.second else null,
                    weightKg = if (hs.hcWeight) HealthData.weightKg(context, sum.startTime) else null,
                )
            }
        }
    }

    val data = loaded
    if (data == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        return
    }
    val summary = data.summary
    if (summary == null) {
        Column(Modifier.padding(16.dp)) {
            Text("Activity not found")
            TextButton(onClick = onBack) { Text("Back") }
        }
        return
    }

    val points = data.points
    val units = Settings.current.units
    val profile = remember(points) { Stats.profile(points) }
    val splits = remember(profile, units) { Stats.splits(profile, Fmt.bigUnitM) }
    val usesPace = Fmt.usesPace(summary.type)
    val alts = remember(points) { points.mapNotNull { it.alt } }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
            }
            Column(Modifier.weight(1f)) {
                Text(summary.type.label, style = MaterialTheme.typography.headlineSmall)
                Text(Fmt.date(summary.startTime), style = MaterialTheme.typography.bodySmall)
            }
            // Overflow menu: export or delete this activity.
            Box {
                var menuOpen by remember { mutableStateOf(false) }
                IconButton(onClick = { menuOpen = true }) {
                    Icon(Icons.Filled.MoreVert, contentDescription = "More options")
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    if (points.size >= 2) DropdownMenuItem(
                        text = { Text("Export") },
                        leadingIcon = { Icon(Icons.Filled.Share, contentDescription = null) },
                        onClick = { menuOpen = false; chooseFormat = true },
                    )
                    DropdownMenuItem(
                        text = { Text("Delete") },
                        leadingIcon = { Icon(Icons.Filled.Delete, contentDescription = null) },
                        onClick = { menuOpen = false; confirmDelete = true },
                    )
                }
            }
        }

        Row {
            StatTile("Distance", Fmt.distance(summary.distanceM), Modifier.weight(1f))
            StatTile(
                if (usesPace) "Avg pace" else "Avg speed",
                Fmt.rate(summary.type, summary.distanceM, summary.movingTimeMs),
                Modifier.weight(1f),
            )
        }
        Row {
            StatTile("Moving time", Fmt.duration(summary.movingTimeMs), Modifier.weight(1f))
            StatTile("Elapsed time", Fmt.duration(summary.endTime - summary.startTime), Modifier.weight(1f))
        }
        Row {
            StatTile("Elevation gain", Fmt.elevation(summary.elevationGainM), Modifier.weight(1f))
            StatTile(
                "Max elevation",
                if (alts.isEmpty()) Measure("–", "") else Fmt.elevation(alts.max()),
                Modifier.weight(1f),
            )
        }

        ExtraStats(summary, profile, load)
        health?.let { HealthStats(summary, it) }

        if (points.size >= 2) {
            SectionTitle("Route")
            RouteSection(points, onOpenMap)

            SectionTitle("Charts")
            ActivityCharts(profile, summary.type, health?.heartRate ?: emptyList())
        } else {
            Text(
                "Imported without a GPS route, so there's no map, charts or splits: only the totals the other app recorded.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        if (splits.isNotEmpty()) {
            SectionTitle("Splits")
            SplitsTable(splits, usesPace)
        }

        if (summary.bestEfforts.isNotEmpty()) {
            SectionTitle("Best efforts")
            summary.bestEfforts.toSortedMap().forEach { (d, ms) ->
                Row {
                    Text(Stats.effortLabel(d), Modifier.weight(1f))
                    Text(Fmt.duration(ms).toString(), style = MaterialTheme.typography.titleSmall)
                }
            }
        }
    }

    if (chooseFormat) {
        ExportFormatDialog(
            onDismiss = { chooseFormat = false },
            onPick = { format ->
                chooseFormat = false
                scope.launch {
                    try {
                        val file = withContext(Dispatchers.IO) { store.export(summary, points, format) }
                        AppLog.i("Export", "${format.name} written: ${file.name}")
                        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
                        val send = Intent(Intent.ACTION_SEND)
                            .setType(format.mimeType)
                            .putExtra(Intent.EXTRA_STREAM, uri)
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        context.startActivity(Intent.createChooser(send, "Export ${format.name}"))
                    } catch (e: Exception) {
                        AppLog.e("Export", "${format.name} export failed", e)
                        Toast.makeText(context, "Export failed (see Log)", Toast.LENGTH_LONG).show()
                    }
                }
            },
        )
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete this activity?") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    store.delete(id)
                    AppLog.i("Store", "Deleted activity $id")
                    Toast.makeText(context, "Deleted", Toast.LENGTH_SHORT).show()
                    onBack()
                }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium)
}

/** Axis label: no decimals for big numbers, up to 2 for small ones. */
private fun axisNumber(v: Double): String = when {
    v == 0.0 -> "0"
    kotlin.math.abs(v) >= 10 -> v.roundToInt().toString()
    else -> String.format(Locale.US, "%.2f", v).trimEnd('0').trimEnd('.')
}

/** Route on an OpenStreetMap map (tap to explore), or the simple drawing when maps are off or offline. */
@Composable
private fun RouteSection(points: List<TrackPoint>, onOpenMap: () -> Unit) {
    val styleUrl = Settings.state.value.mapStyle.url
    var failed by remember { mutableStateOf(false) }
    if (styleUrl == null || failed || points.size < 2) {
        RouteView(points, Modifier.fillMaxWidth().height(240.dp))
        if (failed) {
            Text("Map unavailable (offline?), showing the simple drawing.", style = MaterialTheme.typography.bodySmall)
        }
        return
    }
    Box(
        Modifier
            .fillMaxWidth()
            .height(260.dp)
            .clip(RoundedCornerShape(12.dp)),
    ) {
        RouteMap(points, styleUrl, Modifier.matchParentSize(), onFailed = { failed = true })
        // Transparent layer: taps open the full-screen map, drags scroll the page.
        Box(Modifier.matchParentSize().clickable(onClick = onOpenMap))
        Text(
            "Tap to explore",
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(8.dp)
                .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.8f), RoundedCornerShape(6.dp))
                .padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

/** Draws the GPS track scaled to fit, with start/end markers and a scale bar. */
@Composable
internal fun RouteView(points: List<TrackPoint>, modifier: Modifier) {
    val line = MaterialTheme.colorScheme.primary
    val bg = MaterialTheme.colorScheme.surfaceVariant
    val ink = MaterialTheme.colorScheme.onSurfaceVariant
    val measurer = rememberTextMeasurer()
    val labelStyle = TextStyle(fontSize = 10.sp, color = ink)
    Canvas(
        modifier
            .clip(RoundedCornerShape(12.dp))
            .background(bg),
    ) {
        if (points.size < 2) return@Canvas
        val k = cos(Math.toRadians(points.map { it.lat }.average()))
        val xs = points.map { it.lon * k }
        val ys = points.map { it.lat }
        val minX = xs.min()
        val maxY = ys.max()
        val spanX = (xs.max() - minX).coerceAtLeast(1e-9)
        val spanY = (maxY - ys.min()).coerceAtLeast(1e-9)
        val pad = 16.dp.toPx()
        val w = size.width - 2 * pad
        val h = size.height - 2 * pad
        val scale = min(w / spanX, h / spanY) // pixels per degree
        val offX = pad + (w - spanX * scale) / 2
        val offY = pad + (h - spanY * scale) / 2
        fun at(i: Int) = Offset(
            (offX + (xs[i] - minX) * scale).toFloat(),
            (offY + (maxY - ys[i]) * scale).toFloat(),
        )

        val path = Path()
        for (i in points.indices) {
            val o = at(i)
            if (i == 0 || points[i].segment != points[i - 1].segment) path.moveTo(o.x, o.y)
            else path.lineTo(o.x, o.y)
        }
        drawPath(
            path, line,
            style = Stroke(width = 4.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
        drawCircle(Color(0xFF2E7D32), radius = 6.dp.toPx(), center = at(0))
        drawCircle(Color(0xFFC62828), radius = 6.dp.toPx(), center = at(points.lastIndex))

        // Scale bar: a round distance about a quarter of the width.
        val metersPerPx = 111_320.0 / scale
        val imperial = Settings.current.units == Units.IMPERIAL
        val unitM = if (imperial) 0.3048 else 1.0 // feet or metres
        val targetUnits = size.width / 4 * metersPerPx / unitM
        var barUnits = niceStep(targetUnits, 1)
        var label: String
        if (imperial && barUnits * unitM >= Fmt.METERS_PER_MILE / 4) {
            val miles = niceStep(targetUnits * unitM / Fmt.METERS_PER_MILE, 1)
            barUnits = miles * Fmt.METERS_PER_MILE / unitM
            label = "${axisNumber(miles)} mi"
        } else if (!imperial && barUnits >= 1000) {
            label = "${axisNumber(barUnits / 1000)} km"
        } else {
            label = "${axisNumber(barUnits)} ${if (imperial) "ft" else "m"}"
        }
        val barPx = (barUnits * unitM / metersPerPx).toFloat()
        val y = size.height - 10.dp.toPx()
        val x0 = 10.dp.toPx()
        drawLine(ink, Offset(x0, y), Offset(x0 + barPx, y), strokeWidth = 2.dp.toPx())
        drawLine(ink, Offset(x0, y - 4.dp.toPx()), Offset(x0, y), strokeWidth = 2.dp.toPx())
        drawLine(ink, Offset(x0 + barPx, y - 4.dp.toPx()), Offset(x0 + barPx, y), strokeWidth = 2.dp.toPx())
        val t = measurer.measure(label, labelStyle)
        drawText(t, topLeft = Offset(x0 + 2.dp.toPx(), y - t.size.height - 4.dp.toPx()))
    }
}

@Composable
private fun SplitsTable(splits: List<Split>, usesPace: Boolean) {
    val values = splits.map { s ->
        val secPerUnit = (s.movingMs / 1000.0) / (s.distanceM / Fmt.bigUnitM)
        s to secPerUnit
    }
    val fastest = values.filter { it.second > 0 }.minOfOrNull { it.second } ?: 1.0

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row {
            Text(Fmt.bigUnit, Modifier.width(48.dp), style = MaterialTheme.typography.labelMedium)
            Text(if (usesPace) "Pace" else Fmt.speedUnit, Modifier.width(64.dp), style = MaterialTheme.typography.labelMedium)
            Text("", Modifier.weight(1f))
            Text("Elev", Modifier.width(64.dp), style = MaterialTheme.typography.labelMedium)
        }
        values.forEach { (s, secPerUnit) ->
            val full = s.distanceM >= Fmt.bigUnitM - 1.0
            val label = if (full) s.index.toString() else String.format(Locale.US, "%.2f", Fmt.inBigUnit(s.distanceM))
            val value = if (usesPace) Fmt.pace(secPerUnit).value
            else Fmt.decimals(if (secPerUnit > 0) Fmt.speedValue(Fmt.bigUnitM / secPerUnit) else 0.0, 1)
            val fraction = if (secPerUnit > 0) (fastest / secPerUnit).toFloat().coerceIn(0.05f, 1f) else 0.05f

            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(label, Modifier.width(48.dp))
                Text(value, Modifier.width(64.dp))
                Box(Modifier.weight(1f).height(14.dp)) {
                    Box(
                        Modifier
                            .fillMaxHeight()
                            .fillMaxWidth(fraction)
                            .clip(RoundedCornerShape(4.dp))
                            .background(MaterialTheme.colorScheme.primary),
                    )
                }
                Text(
                    s.elevDeltaM?.let {
                        val e = Fmt.elevationValue(it).roundToInt()
                        String.format(Locale.US, "%+d %s", e, Fmt.elevationUnit)
                    } ?: "–",
                    Modifier.width(64.dp).padding(start = 8.dp),
                )
            }
        }
    }
}

/** Secondary stats: steps, cadence, stride, grade-adjusted pace, descent, max speed, training load. */
@Composable
private fun ExtraStats(summary: ActivitySummary, profile: List<ProfilePoint>, load: Fitness.Load?) {
    val tiles = buildList<Pair<String, Measure>> {
        summary.steps?.let { steps ->
            add("Steps" to Measure(steps.toString(), ""))
            Analysis.averageCadence(steps, summary.movingTimeMs)?.let { add("Avg cadence" to Measure(it.roundToInt().toString(), "spm")) }
            Analysis.averageStride(steps, summary.distanceM)?.let { add("Avg stride" to Fmt.stride(it)) }
        }
        if (summary.type != com.running.tracker.model.ActivityType.RIDE && profile.any { it.alt != null }) {
            val gap = Analysis.rollingSpeed(profile, 30.0, gradeAdjusted = true).filterNotNull()
            if (gap.isNotEmpty()) add("Grade-adjusted pace" to Fmt.pace(Fmt.paceSecFromSpeed(gap.average())))
        }
        summary.elevationLossM?.let { add("Elevation loss" to Fmt.elevation(it)) }
        summary.maxSpeedMps?.let {
            add((if (Fmt.usesPace(summary.type)) "Best pace (10 s)" else "Max speed (10 s)") to Fmt.rateFromSpeed(summary.type, it))
        }
        load?.let {
            add("Training load" to Measure(it.load.roundToInt().toString(), Fitness.intensityLabel(it.load).lowercase()))
            add("Intensity" to Measure("${(it.intensity * 100).roundToInt()}", "% of threshold"))
        }
    }
    tiles.chunked(2).forEach { row ->
        Row {
            row.forEach { (label, m) -> StatTile(label, m, Modifier.weight(1f), compact = true) }
            if (row.size == 1) Box(Modifier.weight(1f))
        }
    }
}

/** Full-screen map of an activity: pan, zoom, rotate. */
@Composable
fun MapScreen(store: ActivityStore, id: String, onBack: () -> Unit) {
    var points by remember(id) { mutableStateOf<List<TrackPoint>?>(null) }
    LaunchedEffect(id) { points = withContext(Dispatchers.IO) { store.points(id) } }
    val styleUrl = Settings.state.value.mapStyle.url ?: com.running.tracker.settings.MapStyle.LIBERTY.url!!
    var failed by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxSize()) {
        val pts = points
        when {
            pts == null -> CircularProgressIndicator(Modifier.align(Alignment.Center))
            failed -> RouteView(pts, Modifier.fillMaxSize())
            else -> RouteMap(pts, styleUrl, Modifier.fillMaxSize(), interactive = true, onFailed = { failed = true })
        }
        IconButton(
            onClick = onBack,
            modifier = Modifier
                .padding(8.dp)
                .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.85f), RoundedCornerShape(50)),
        ) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
    }
}

/** Health Connect data for one activity. */
private class HealthInfo(
    val heartRate: List<Pair<Long, Int>>,
    val maxHr: Int?,
    val restingHr: Int?,
    val weightKg: Double?,
)

/** Heart rate (average, max, time in zones) and calories, from Health Connect. */
@Composable
private fun HealthStats(summary: ActivitySummary, h: HealthInfo) {
    val hr = h.heartRate
    val tiles = buildList<Pair<String, Measure>> {
        if (hr.size >= 3) {
            add("Avg heart rate" to Measure(hr.map { it.second }.average().roundToInt().toString(), "bpm"))
            add("Max heart rate" to Measure(hr.maxOf { it.second }.toString(), "bpm"))
        }
        h.weightKg?.let { add("Calories (estimate)" to Measure(HealthData.calories(summary, it).roundToInt().toString(), "kcal")) }
    }
    tiles.chunked(2).forEach { row ->
        Row {
            row.forEach { (label, m) -> StatTile(label, m, Modifier.weight(1f), compact = true) }
            if (row.size == 1) Box(Modifier.weight(1f))
        }
    }
    val maxHr = h.maxHr
    if (hr.size >= 3 && maxHr != null) {
        // Time in each zone: each sample counts until the next one (gaps capped at 30 s).
        val seconds = DoubleArray(5)
        hr.zipWithNext().forEach { (a, b) ->
            val dt = ((b.first - a.first) / 1000.0).coerceIn(0.0, 30.0)
            seconds[HealthData.zone(a.second, maxHr, h.restingHr) - 1] += dt
        }
        val total = seconds.sum().coerceAtLeast(1.0)
        SectionTitle("Heart-rate zones")
        HealthData.zoneNames.forEachIndexed { i, name ->
            val f = (seconds[i] / total).toFloat()
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(name, Modifier.width(120.dp), style = MaterialTheme.typography.bodySmall)
                Box(Modifier.weight(1f).height(14.dp)) {
                    Box(
                        Modifier
                            .fillMaxHeight()
                            .fillMaxWidth(f.coerceAtLeast(0.01f))
                            .clip(RoundedCornerShape(4.dp))
                            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.4f + 0.12f * i)),
                    )
                }
                Text(
                    Fmt.clock((seconds[i] * 1000).toLong()),
                    Modifier.width(64.dp).padding(start = 8.dp),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        Text(
            "Max heart rate $maxHr bpm" + (h.restingHr?.let { ", resting $it bpm (zones use your heart-rate reserve)" } ?: " (zones as % of max)"),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

