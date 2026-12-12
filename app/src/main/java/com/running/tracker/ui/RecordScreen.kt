package com.running.tracker.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.running.tracker.BuildConfig
import com.running.tracker.data.ActivityStore
import com.running.tracker.log.AppLog
import com.running.tracker.update.Updates
import com.running.tracker.model.ActivityType
import com.running.tracker.tracking.TrackingService
import com.running.tracker.tracking.TrackingSession
import com.running.tracker.tracking.TrackingSession.Status
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun RecordScreen(store: ActivityStore, onSaved: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by TrackingSession.state.collectAsState()

    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            now = System.currentTimeMillis()
            delay(500)
        }
    }

    var selectedType by remember { mutableStateOf(ActivityType.RUN) }
    var showFinishDialog by remember { mutableStateOf(false) }

    fun begin() {
        TrackingSession.start(selectedType)
        TrackingService.start(context)
    }

    val permissions = buildList {
        add(Manifest.permission.ACCESS_FINE_LOCATION)
        add(Manifest.permission.ACCESS_COARSE_LOCATION)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) add(Manifest.permission.POST_NOTIFICATIONS)
    }.toTypedArray()

    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { result ->
        AppLog.i("Permissions", "Result: " + result.entries.joinToString { "${it.key.substringAfterLast('.')}=${it.value}" })
        if (result[Manifest.permission.ACCESS_FINE_LOCATION] == true) {
            begin()
        } else {
            Toast.makeText(context, "Precise location is needed to record", Toast.LENGTH_LONG).show()
        }
    }

    fun onStartClicked() {
        val granted = ContextCompat.checkSelfPermission(
            context, Manifest.permission.ACCESS_FINE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED
        if (granted) begin() else launcher.launch(permissions)
    }

    fun finish(save: Boolean) {
        val finished = TrackingSession.finish()
        TrackingService.stop(context)
        if (finished == null) return
        if (!save) {
            AppLog.i("Session", "Activity discarded")
            return
        }
        if (finished.points.size < 2) {
            AppLog.w("Session", "Not saved: only ${finished.points.size} GPS point(s) recorded")
            Toast.makeText(context, "Too short to save", Toast.LENGTH_SHORT).show()
            return
        }
        scope.launch {
            try {
                val summary = withContext(Dispatchers.IO) { store.save(finished) }
                AppLog.i("Store", "Saved activity ${summary.id} (${finished.points.size} points)")
                onSaved(summary.id)
            } catch (e: Exception) {
                AppLog.e("Store", "Saving the activity failed", e)
                Toast.makeText(context, "Couldn't save the activity (see Log)", Toast.LENGTH_LONG).show()
            }
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        if (state.status == Status.IDLE) {
            Text("New activity", style = MaterialTheme.typography.headlineMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ActivityType.entries.forEach { type ->
                    if (type == selectedType) {
                        Button(onClick = {}) { Text(type.label) }
                    } else {
                        OutlinedButton(onClick = { selectedType = type }) { Text(type.label) }
                    }
                }
            }
            Button(
                onClick = { onStartClicked() },
                modifier = Modifier.fillMaxWidth().height(64.dp),
            ) { Text("Start", style = MaterialTheme.typography.titleLarge) }

            Card {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Recording stops when the screen is off?", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "Some phones (Samsung, Xiaomi, Huawei…) close apps in the background. " +
                            "Set Running to \"Unrestricted\" / \"Don't optimise\" in battery settings.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    TextButton(onClick = {
                        context.startActivity(
                            Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        )
                    }) { Text("Open battery settings") }
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Running v${BuildConfig.VERSION_NAME}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = { scope.launch { Updates.check(context, manual = true) } }) {
                    Text("Check for updates")
                }
            }
        } else {
            LiveStats(state, now)

            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (state.status == Status.RECORDING) {
                    OutlinedButton(
                        onClick = { TrackingSession.pause() },
                        modifier = Modifier.weight(1f).height(56.dp),
                    ) { Text("Pause") }
                } else {
                    Button(
                        onClick = { TrackingSession.resume() },
                        modifier = Modifier.weight(1f).height(56.dp),
                    ) { Text("Resume") }
                }
                Button(
                    onClick = { showFinishDialog = true },
                    modifier = Modifier.weight(1f).height(56.dp),
                ) { Text("Finish") }
            }
        }
    }

    if (showFinishDialog) {
        AlertDialog(
            onDismissRequest = { showFinishDialog = false },
            title = { Text("Finish activity?") },
            confirmButton = {
                TextButton(onClick = { showFinishDialog = false; finish(save = true) }) { Text("Save") }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = { showFinishDialog = false; finish(save = false) }) { Text("Discard") }
                    TextButton(onClick = { showFinishDialog = false }) { Text("Cancel") }
                }
            },
        )
    }
}

@Composable
private fun LiveStats(state: TrackingSession.State, now: Long) {
    val elapsed = state.elapsedMs(now)
    val isRide = state.type == ActivityType.RIDE

    Column(verticalArrangement = Arrangement.spacedBy(20.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (state.status == Status.PAUSED) "${state.type.label} · Paused" else state.type.label,
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.weight(1f),
            )
            Text(
                state.lastAccuracy?.let { "GPS ±${it.toInt()} m" } ?: "Waiting for GPS…",
                style = MaterialTheme.typography.labelLarge,
                color = when {
                    state.lastAccuracy == null -> MaterialTheme.colorScheme.error
                    (state.lastAccuracy ?: 0f) > 15f -> MaterialTheme.colorScheme.tertiary
                    else -> MaterialTheme.colorScheme.primary
                },
            )
        }
        StatTile("Time", Fmt.duration(elapsed), big = true)
        StatTile("Distance (km)", Fmt.km(state.distanceM), big = true)
        Row {
            if (isRide) {
                StatTile("Speed (km/h)", Fmt.speedKmh(state.currentSpeedMps), Modifier.weight(1f))
                StatTile("Avg speed", Fmt.speedKmh(state.distanceM, elapsed), Modifier.weight(1f))
            } else {
                StatTile("Pace (/km)", Fmt.paceFromSpeed(state.currentSpeedMps), Modifier.weight(1f))
                StatTile("Avg pace", Fmt.pace(Fmt.paceSecPerKm(state.distanceM, elapsed)), Modifier.weight(1f))
            }
        }
        StatTile("Elevation gain", Fmt.meters(state.elevationGainM))
        GpsDiagnostics(state, now)
        Spacer(Modifier.height(4.dp))
    }
}

@Composable
private fun GpsDiagnostics(state: TrackingSession.State, now: Long) {
    var expanded by remember { mutableStateOf(false) }
    val g = state.gps
    Card {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("GPS diagnostics", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "Hide" else "Show") }
            }
            if (expanded) {
                val sinceFix = if (g.lastFixAt > 0) "${(now - g.lastFixAt) / 1000} s ago" else "none yet"
                DiagRow("Last fix", sinceFix)
                DiagRow("Accuracy", state.lastAccuracy?.let { "${it.toInt()} m" } ?: "–")
                DiagRow("Fixes received", g.received.toString())
                DiagRow("Kept in track", g.kept.toString())
                DiagRow("Rejected: low accuracy", g.rejectedAccuracy.toString())
                DiagRow("Rejected: standing still", g.rejectedJitter.toString())
                DiagRow("Rejected: impossible jump", g.rejectedSpeed.toString())
                DiagRow("Longest gap", "${g.longestGapMs / 1000} s")
            }
        }
    }
}

@Composable
private fun DiagRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}
