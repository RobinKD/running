package com.running.tracker.ui

import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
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
fun DetailScreen(store: ActivityStore, id: String, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var loaded by remember(id) { mutableStateOf<Loaded?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }
    var chooseFormat by remember { mutableStateOf(false) }

    LaunchedEffect(id) {
        loaded = withContext(Dispatchers.IO) { Loaded(store.summary(id), store.points(id)) }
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
            Column {
                Text(summary.type.label, style = MaterialTheme.typography.headlineSmall)
                Text(Fmt.date(summary.startTime), style = MaterialTheme.typography.bodySmall)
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

        SectionTitle("Route")
        RouteView(points, Modifier.fillMaxWidth().height(240.dp))

        val rate = remember(profile, units, usesPace) { rateSeries(profile, usesPace) }
        if (rate != null) {
            SectionTitle(if (usesPace) "Pace" else "Speed")
            if (usesPace) {
                LineChart(
                    xs = rate.xs, ys = rate.ys,
                    xLabel = { axisNumber(it) }, yLabel = { Fmt.clock((it * 1000).toLong()) },
                    xUnit = Fmt.bigUnit, yUnit = "/${Fmt.bigUnit}",
                    yStep = { timeStep(it) }, invertY = true,
                    yMinOverride = rate.low, yMaxOverride = rate.high, minYRange = 30.0,
                    fill = false,
                )
            } else {
                LineChart(
                    xs = rate.xs, ys = rate.ys,
                    xLabel = { axisNumber(it) }, yLabel = { axisNumber(it) },
                    xUnit = Fmt.bigUnit, yUnit = Fmt.speedUnit,
                    yMinOverride = 0.0, yMaxOverride = rate.high, minYRange = 5.0,
                )
            }
        }

        val elevation = remember(profile, units) { elevationSeries(profile) }
        SectionTitle("Elevation")
        if (elevation == null) {
            Text("No elevation data", style = MaterialTheme.typography.bodyMedium)
        } else {
            LineChart(
                xs = elevation.xs, ys = elevation.ys,
                xLabel = { axisNumber(it) }, yLabel = { axisNumber(it) },
                xUnit = Fmt.bigUnit, yUnit = Fmt.elevationUnit,
                minYRange = if (units == Units.IMPERIAL) 30.0 else 10.0,
                height = 150.dp,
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

        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(onClick = { chooseFormat = true }) { Text("Export") }
            OutlinedButton(onClick = { confirmDelete = true }) { Text("Delete") }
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

private class Series(val xs: List<Double>, val ys: List<Double>, val low: Double, val high: Double)

private const val MAX_CHART_POINTS = 300

private fun <T> downsample(list: List<T>): List<T> {
    if (list.size <= MAX_CHART_POINTS) return list
    val step = list.size.toDouble() / MAX_CHART_POINTS
    return List(MAX_CHART_POINTS) { list[(it * step).toInt()] } + list.last()
}

/** Pace (s per km/mi) or speed (km/h or mph) over distance, averaged over ~100 m windows. */
private fun rateSeries(profile: List<ProfilePoint>, pace: Boolean): Series? {
    if (profile.size < 3) return null
    val window = 100.0
    val pts = ArrayList<Pair<Double, Double>>()
    var j = 0
    for (i in profile.indices) {
        while (j + 1 < i && profile[i].distM - profile[j + 1].distM >= window) j++
        val dd = profile[i].distM - profile[j].distM
        val dt = (profile[i].movingMs - profile[j].movingMs) / 1000.0
        if (dd >= window && dt > 0) {
            val mps = dd / dt
            pts += Fmt.inBigUnit(profile[i].distM) to (if (pace) Fmt.bigUnitM / mps else Fmt.speedValue(mps))
        }
    }
    if (pts.size < 2) return null
    val sampled = downsample(pts)
    // Ignore the most extreme 5% so one bad GPS stretch doesn't squash the chart.
    val sorted = sampled.map { it.second }.sorted()
    val low = sorted[(sorted.size * 0.05).toInt()]
    val high = sorted[((sorted.size - 1) * 0.95).toInt()]
    return Series(sampled.map { it.first }, sampled.map { it.second }, low, max(high, low + 1))
}

/** Smoothed altitude over distance. */
private fun elevationSeries(profile: List<ProfilePoint>): Series? {
    var smoothed: Double? = null
    val pts = profile.mapNotNull { p ->
        p.alt?.let { a ->
            val v = smoothed?.let { it + 0.2 * (a - it) } ?: a
            smoothed = v
            Fmt.inBigUnit(p.distM) to Fmt.elevationValue(v)
        }
    }
    if (pts.size < 2 || pts.last().first <= pts.first().first) return null
    val sampled = downsample(pts)
    val ys = sampled.map { it.second }
    return Series(sampled.map { it.first }, ys, ys.min(), ys.max())
}

/** Draws the GPS track scaled to fit, with start/end markers and a scale bar. */
@Composable
private fun RouteView(points: List<TrackPoint>, modifier: Modifier) {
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
