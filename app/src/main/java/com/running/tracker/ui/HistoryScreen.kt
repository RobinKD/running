package com.running.tracker.ui

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.running.tracker.data.ActivityStore
import com.running.tracker.data.ImportResult
import com.running.tracker.data.Importer
import com.running.tracker.log.AppLog
import com.running.tracker.model.ActivitySummary
import com.running.tracker.model.ActivityType
import com.running.tracker.stats.Stats
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters

@Composable
fun HistoryScreen(store: ActivityStore, onOpen: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val changes by store.changes.collectAsState()
    var loaded by remember { mutableStateOf<List<ActivitySummary>?>(null) }
    var busy by remember { mutableStateOf<String?>(null) }
    var importResult by remember { mutableStateOf<ImportResult?>(null) }
    var healthImport by remember { mutableStateOf(false) }

    LaunchedEffect(changes) {
        loaded = withContext(Dispatchers.IO) { store.list() }
    }

    // Any file type is allowed: many phones don't label .gpx/.tcx files with a proper type.
    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        busy = "Importing…"
        scope.launch {
            importResult = withContext(Dispatchers.IO) { Importer.run(context, store, uris) }
            busy = null
        }
    }

    val exportAllLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip"),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        busy = "Exporting…"
        scope.launch {
            val message = try {
                val count = withContext(Dispatchers.IO) {
                    context.contentResolver.openOutputStream(uri)?.use { store.exportAll(it) }
                        ?: error("couldn't open the destination")
                }
                AppLog.i("Export", "Exported $count activities to a ZIP")
                "Exported $count activities"
            } catch (e: Exception) {
                AppLog.e("Export", "Export all failed", e)
                "Export failed (see Log)"
            }
            busy = null
            Toast.makeText(context, message, Toast.LENGTH_LONG).show()
        }
    }

    val list = loaded
    if (list == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
    } else {
        LazyColumn(
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item { Text("Activities", style = MaterialTheme.typography.headlineMedium) }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    // Import: from a file, or from other apps through Health Connect.
                    androidx.compose.foundation.layout.Box {
                        var importMenu by remember { mutableStateOf(false) }
                        OutlinedButton(enabled = busy == null, onClick = { importMenu = true }) { Text("Import") }
                        androidx.compose.material3.DropdownMenu(expanded = importMenu, onDismissRequest = { importMenu = false }) {
                            androidx.compose.material3.DropdownMenuItem(
                                text = { Text("GPX / TCX / ZIP file") },
                                onClick = { importMenu = false; importLauncher.launch(arrayOf("*/*")) },
                            )
                            if (com.running.tracker.health.HealthData.availability(context) != com.running.tracker.health.HealthData.Availability.UNAVAILABLE) {
                                androidx.compose.material3.DropdownMenuItem(
                                    text = { Text("From Health Connect") },
                                    onClick = { importMenu = false; healthImport = true },
                                )
                            }
                        }
                    }
                    OutlinedButton(
                        enabled = busy == null && list.isNotEmpty(),
                        onClick = {
                            val date = LocalDate.now().format(DateTimeFormatter.BASIC_ISO_DATE)
                            exportAllLauncher.launch("running-activities-$date.zip")
                        },
                    ) { Text("Export all") }
                }
            }
            busy?.let { label ->
                item {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        Text(label)
                    }
                }
            }
            if (list.isEmpty()) {
                item { Text("No activities yet. Record your first one, or import GPX/TCX files.") }
            } else {
                item { TotalsCard(list) }
                item { RecordsCard(list) }
                items(list, key = { it.id }) { a -> ActivityRow(a, onClick = { onOpen(a.id) }) }
            }
        }
    }

    importResult?.let { result ->
        ImportResultDialog(result, onDismiss = { importResult = null }, onOpen = onOpen)
    }
    if (healthImport) {
        HealthImportDialog(store) { result ->
            healthImport = false
            importResult = result
        }
    }
}

@Composable
private fun TotalsCard(list: List<ActivitySummary>) {
    val zone = ZoneId.systemDefault()
    val today = LocalDate.now(zone)
    val weekStart = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        .atStartOfDay(zone).toInstant().toEpochMilli()
    val monthStart = today.withDayOfMonth(1).atStartOfDay(zone).toInstant().toEpochMilli()

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            TotalsRow("This week", list.filter { it.startTime >= weekStart })
            TotalsRow("This month", list.filter { it.startTime >= monthStart })
            TotalsRow("All time", list)
        }
    }
}

@Composable
private fun TotalsRow(title: String, group: List<ActivitySummary>) {
    Column {
        Text(title, style = MaterialTheme.typography.titleSmall)
        Row {
            StatTile("Distance", Fmt.distance(group.sumOf { it.distanceM }), Modifier.weight(1.3f), compact = true)
            StatTile("Time", Fmt.duration(group.sumOf { it.movingTimeMs }), Modifier.weight(1f), compact = true)
            StatTile("Climb", Fmt.elevation(group.sumOf { it.elevationGainM }), Modifier.weight(1f), compact = true)
            StatTile("#", group.size.toString(), Modifier.weight(0.5f), compact = true)
        }
    }
}

@Composable
private fun RecordsCard(list: List<ActivitySummary>) {
    val runs = list.filter { it.type != ActivityType.RIDE }
    if (runs.isEmpty()) return
    val bests = Stats.effortDistances(ActivityType.RUN).mapNotNull { d ->
        runs.mapNotNull { it.bestEfforts[d] }.minOrNull()?.let { d to it }
    }
    val longest = runs.maxOf { it.distanceM }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Personal records (run & walk)", style = MaterialTheme.typography.titleSmall)
            bests.forEach { (d, ms) ->
                Row {
                    Text(Stats.effortLabel(d), Modifier.weight(1f))
                    Text(Fmt.duration(ms).toString(), style = MaterialTheme.typography.titleSmall)
                }
            }
            Row {
                Text("Longest", Modifier.weight(1f))
                Text(Fmt.distance(longest).toString(), style = MaterialTheme.typography.titleSmall)
            }
        }
    }
}

@Composable
private fun ActivityRow(a: ActivitySummary, onClick: () -> Unit) {
    Card(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(a.type.label, style = MaterialTheme.typography.titleMedium)
            Text(
                Fmt.date(a.startTime),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row {
                StatTile("Distance", Fmt.distance(a.distanceM), Modifier.weight(1f), compact = true)
                StatTile(
                    if (Fmt.usesPace(a.type)) "Pace" else "Speed",
                    Fmt.rate(a.type, a.distanceM, a.movingTimeMs),
                    Modifier.weight(1f),
                    compact = true,
                )
                StatTile("Time", Fmt.duration(a.movingTimeMs), Modifier.weight(1f), compact = true)
            }
        }
    }
}
