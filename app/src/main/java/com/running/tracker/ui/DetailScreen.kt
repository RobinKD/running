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
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.running.tracker.data.ActivityStore
import com.running.tracker.log.AppLog
import com.running.tracker.model.ActivitySummary
import com.running.tracker.model.ActivityType
import com.running.tracker.model.TrackPoint
import com.running.tracker.stats.ProfilePoint
import com.running.tracker.stats.Split
import com.running.tracker.stats.Stats
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.cos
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
    val profile = remember(points) { Stats.profile(points) }
    val splits = remember(profile) { Stats.splits(profile) }
    val isRide = summary.type == ActivityType.RIDE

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
            StatTile("Distance", "${Fmt.km(summary.distanceM)} km", Modifier.weight(1f))
            if (isRide) {
                StatTile("Avg speed", "${Fmt.speedKmh(summary.distanceM, summary.movingTimeMs)} km/h", Modifier.weight(1f))
            } else {
                StatTile("Avg pace", "${Fmt.pace(Fmt.paceSecPerKm(summary.distanceM, summary.movingTimeMs))} /km", Modifier.weight(1f))
            }
        }
        Row {
            StatTile("Moving time", Fmt.duration(summary.movingTimeMs), Modifier.weight(1f))
            StatTile("Elapsed time", Fmt.duration(summary.endTime - summary.startTime), Modifier.weight(1f))
        }
        Row {
            StatTile("Elevation gain", Fmt.meters(summary.elevationGainM), Modifier.weight(1f))
            val alts = points.mapNotNull { it.alt }
            StatTile(
                "Max elevation",
                if (alts.isEmpty()) "–" else Fmt.meters(alts.max()),
                Modifier.weight(1f),
            )
        }

        SectionTitle("Route")
        RouteView(points, Modifier.fillMaxWidth().height(240.dp))

        SectionTitle("Elevation")
        ElevationChart(profile, Modifier.fillMaxWidth().height(120.dp))

        if (splits.isNotEmpty()) {
            SectionTitle("Splits")
            SplitsTable(splits, isRide)
        }

        if (summary.bestEfforts.isNotEmpty()) {
            SectionTitle("Best efforts")
            summary.bestEfforts.toSortedMap().forEach { (d, ms) ->
                Row {
                    Text(Stats.effortLabel(d), Modifier.weight(1f))
                    Text(Fmt.duration(ms), style = MaterialTheme.typography.titleSmall)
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

/** Draws the GPS track scaled to fit, without a map background. */
@Composable
private fun RouteView(points: List<TrackPoint>, modifier: Modifier) {
    val line = MaterialTheme.colorScheme.primary
    val bg = MaterialTheme.colorScheme.surfaceVariant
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
        val scale = min(w / spanX, h / spanY)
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
    }
}

@Composable
private fun ElevationChart(profile: List<ProfilePoint>, modifier: Modifier) {
    // Smooth the raw GPS altitude for display.
    val series = remember(profile) {
        var s: Double? = null
        profile.mapNotNull { p ->
            p.alt?.let { a ->
                val v = s?.let { it + 0.2 * (a - it) } ?: a
                s = v
                p.distM to v
            }
        }
    }
    if (series.size < 2) {
        Text("No elevation data", style = MaterialTheme.typography.bodyMedium)
        return
    }
    val minAlt = series.minOf { it.second }
    val maxAlt = series.maxOf { it.second }
    val fill = MaterialTheme.colorScheme.primary.copy(alpha = 0.25f)
    val line = MaterialTheme.colorScheme.primary
    val bg = MaterialTheme.colorScheme.surfaceVariant

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Canvas(modifier.clip(RoundedCornerShape(12.dp)).background(bg)) {
            val maxD = series.last().first.coerceAtLeast(1.0)
            val span = (maxAlt - minAlt).coerceAtLeast(10.0)
            val base = minAlt - (span - (maxAlt - minAlt)) / 2
            fun x(d: Double) = (d / maxD * size.width).toFloat()
            fun y(a: Double) = (size.height - (a - base) / span * size.height * 0.85 - size.height * 0.05).toFloat()

            val top = Path()
            series.forEachIndexed { i, (d, a) ->
                if (i == 0) top.moveTo(x(d), y(a)) else top.lineTo(x(d), y(a))
            }
            val area = Path().apply {
                addPath(top)
                lineTo(x(series.last().first), size.height)
                lineTo(x(series.first().first), size.height)
                close()
            }
            drawPath(area, fill)
            drawPath(top, line, style = Stroke(width = 2.dp.toPx()))
        }
        Text(
            "Min ${minAlt.roundToInt()} m · Max ${maxAlt.roundToInt()} m",
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

@Composable
private fun SplitsTable(splits: List<Split>, isRide: Boolean) {
    val values = splits.map { s ->
        val secPerKm = (s.movingMs / 1000.0) / (s.distanceM / 1000.0)
        s to secPerKm
    }
    val fastest = values.filter { it.second > 0 }.minOfOrNull { it.second } ?: 1.0

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row {
            Text("Km", Modifier.width(48.dp), style = MaterialTheme.typography.labelMedium)
            Text(if (isRide) "km/h" else "Pace", Modifier.width(64.dp), style = MaterialTheme.typography.labelMedium)
            Text("", Modifier.weight(1f))
            Text("Elev", Modifier.width(56.dp), style = MaterialTheme.typography.labelMedium)
        }
        values.forEach { (s, secPerKm) ->
            val label = if (s.distanceM >= 999.0) s.index.toString()
            else String.format(Locale.US, "%.2f", s.distanceM / 1000)
            val value = if (isRide) {
                String.format(Locale.US, "%.1f", if (secPerKm > 0) 3600.0 / secPerKm else 0.0)
            } else Fmt.pace(secPerKm)
            val fraction = if (secPerKm > 0) (fastest / secPerKm).toFloat().coerceIn(0.05f, 1f) else 0.05f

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
                    s.elevDeltaM?.let { "%+d m".format(Locale.US, it.roundToInt()) } ?: "–",
                    Modifier.width(56.dp).padding(start = 8.dp),
                )
            }
        }
    }
}
