package com.running.tracker.ui

import android.Manifest
import android.os.Build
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
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.foundation.background
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.clickable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import com.running.tracker.data.ActivityStore
import com.running.tracker.health.HealthData
import com.running.tracker.log.AppLog
import com.running.tracker.model.ActivityType
import com.running.tracker.settings.Settings
import com.running.tracker.tracking.StepCounter
import com.running.tracker.tracking.TrackingService
import com.running.tracker.tracking.TrackingSession
import com.running.tracker.tracking.TrackingSession.Status
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun RecordScreen(store: ActivityStore, onSaved: (String) -> Unit, onOpenLiveMap: () -> Unit = {}) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by TrackingSession.state.collectAsState()
    val settings by Settings.state.collectAsState()

    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            now = System.currentTimeMillis()
            delay(500)
        }
    }

    var selectedType by remember { mutableStateOf(Settings.current.defaultType) }
    var showFinishDialog by remember { mutableStateOf(false) }
    var showPreciseDialog by remember { mutableStateOf(false) }

    // Keep the screen on while recording, if enabled in settings.
    val view = LocalView.current
    val keepOn = settings.keepScreenOn && state.status != Status.IDLE
    DisposableEffect(keepOn) {
        view.keepScreenOn = keepOn
        onDispose { view.keepScreenOn = false }
    }

    fun begin() {
        TrackingSession.start(selectedType)
        TrackingService.start(context)
    }

    // Start = 1. precise location permission, 2. location switched on, 3. record.
    val enableLocationThenBegin = rememberLocationEnabler(onEnabled = { begin() })
    val enableLocation = rememberLocationEnabler(onEnabled = {})

    val wantSteps = settings.useStepCounter && selectedType != ActivityType.RIDE &&
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && StepCounter.isAvailable(context)
    var askedSteps by remember { mutableStateOf(false) }
    val permissions = buildList {
        add(Manifest.permission.ACCESS_FINE_LOCATION)
        add(Manifest.permission.ACCESS_COARSE_LOCATION)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) add(Manifest.permission.POST_NOTIFICATIONS)
        if (wantSteps) add(Manifest.permission.ACTIVITY_RECOGNITION)
    }.toTypedArray()

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { result ->
        AppLog.i("Permissions", "Result: " + result.entries.joinToString { "${it.key.substringAfterLast('.')}=${it.value}" })
        when {
            // Never start recording here: granting a permission isn't tapping Start.
            // Turn location on if needed; the user then starts when the GPS is ready.
            result[Manifest.permission.ACCESS_FINE_LOCATION] == true ->
                if (isLocationEnabled(context)) {
                    Toast.makeText(context, "Location allowed. Tap Start when you're ready.", Toast.LENGTH_SHORT).show()
                } else {
                    enableLocation()
                }
            result[Manifest.permission.ACCESS_COARSE_LOCATION] == true -> showPreciseDialog = true
            else -> Toast.makeText(context, "Location permission is needed to record", Toast.LENGTH_LONG).show()
        }
    }

    /** Asks for the permissions recording needs. Never starts a recording by itself. */
    fun requestPermissions() {
        askedSteps = true
        permissionLauncher.launch(permissions)
    }

    fun onStartClicked() {
        val needSteps = wantSteps && !askedSteps && !StepCounter.hasPermission(context)
        if (hasPreciseLocation(context) && !needSteps) {
            enableLocationThenBegin() // starts right away, or after the user turns location on
        } else {
            requestPermissions() // then the user taps Start again
        }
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
            Toast.makeText(context, "No movement recorded, nothing to save", Toast.LENGTH_LONG).show()
            return
        }
        scope.launch {
            try {
                val summary = withContext(Dispatchers.IO) { store.save(finished) }
                AppLog.i("Store", "Saved activity ${summary.id} (${finished.points.size} points)")
                // Also save it to Health Connect, if switched on.
                if (Settings.current.hcWrite) {
                    launch(Dispatchers.IO) {
                        val weight = if (Settings.current.hcWeight) HealthData.weightKg(context, summary.startTime) else null
                        HealthData.writeActivity(context, summary, weight?.let { HealthData.calories(summary, it) })
                    }
                }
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
            val preview = rememberGpsPreview(active = true, now = now)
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
            GpsStatusCard(preview, onTurnOn = { enableLocation() }, onGrant = { requestPermissions() })
            Button(
                onClick = { onStartClicked() },
                modifier = Modifier.fillMaxWidth().height(64.dp),
            ) { Text("Start", style = MaterialTheme.typography.titleLarge) }
        } else {
            if (!state.locationEnabled) {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "Location is off. Nothing is being recorded.",
                            modifier = Modifier.weight(1f),
                            color = MaterialTheme.colorScheme.onErrorContainer,
                        )
                        TextButton(onClick = { enableLocation() }) { Text("Turn on") }
                    }
                }
            }
            LiveStats(state, now, onOpenLiveMap)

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

    if (showPreciseDialog) {
        AlertDialog(
            onDismissRequest = { showPreciseDialog = false },
            title = { Text("Precise location needed") },
            text = {
                Text(
                    "Running only has approximate location, which is accurate to about 2 km. " +
                        "In the app permissions, open Location and turn on \"Use precise location\".",
                )
            },
            confirmButton = {
                TextButton(onClick = { showPreciseDialog = false; openAppPermissionSettings(context) }) {
                    Text("Open settings")
                }
            },
            dismissButton = { TextButton(onClick = { showPreciseDialog = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun GpsStatusCard(preview: GpsPreview, onTurnOn: () -> Unit, onGrant: () -> Unit) {
    val (text, color, action) = when {
        !preview.permission -> Triple("Location permission needed", MaterialTheme.colorScheme.onSurfaceVariant, "Allow" to onGrant)
        !preview.enabled -> Triple("Location is off", MaterialTheme.colorScheme.error, "Turn on" to onTurnOn)
        preview.accuracy == null -> Triple("Searching for GPS…", MaterialTheme.colorScheme.tertiary, null)
        preview.accuracy > Settings.current.maxAccuracyM ->
            Triple("Weak GPS signal (±${preview.accuracy.toInt()} m)", MaterialTheme.colorScheme.tertiary, null)
        else -> Triple("GPS ready (±${preview.accuracy.toInt()} m)", MaterialTheme.colorScheme.primary, null)
    }
    Card {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(text, color = color, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            if (action != null) TextButton(onClick = action.second) { Text(action.first) }
            else Spacer(Modifier.height(48.dp))
        }
    }
}

@Composable
private fun LiveStats(state: TrackingSession.State, now: Long, onOpenLiveMap: () -> Unit) {
    val elapsed = state.elapsedMs(now)
    val usesPace = Fmt.usesPace(state.type)

    Column(verticalArrangement = Arrangement.spacedBy(20.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            val status = when {
                state.status == Status.PAUSED -> " · Paused"
                state.autoPaused -> " · Auto-paused"
                else -> ""
            }
            Text(
                state.type.label + status,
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
        StatTile("Distance", Fmt.distance(state.distanceM), big = true)
        Row {
            StatTile(if (usesPace) "Pace" else "Speed", Fmt.rateFromSpeed(state.type, state.currentSpeedMps), Modifier.weight(1f))
            StatTile(if (usesPace) "Avg pace" else "Avg speed", Fmt.rate(state.type, state.distanceM, elapsed), Modifier.weight(1f))
        }
        Row {
            StatTile("Elevation gain", Fmt.elevation(state.elevationGainM), Modifier.weight(1f))
            if (state.stepsActive) {
                StatTile("Cadence", Measure(state.cadenceSpm?.let { "%.0f".format(it) } ?: "–", "spm"), Modifier.weight(1f))
            }
        }
        LiveMap(state, onOpenLiveMap)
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
                DiagRow("Distance from", state.source.label)
                DiagRow("Last fix", sinceFix)
                DiagRow("Accuracy", state.lastAccuracy?.let { "${it.toInt()} m" } ?: "–")
                DiagRow("Fixes received", g.received.toString())
                DiagRow("Kept in track (moving)", g.kept.toString())
                DiagRow("Standing still (no distance)", g.stationary.toString())
                DiagRow("Rejected: low accuracy", g.rejectedAccuracy.toString())
                DiagRow("Rejected: outliers", g.outliers.toString())
                DiagRow("Longest gap", "${g.longestGapMs / 1000} s")
                if (state.stepsActive) {
                    DiagRow("Steps", state.steps.toString())
                    DiagRow("Stride now", Fmt.stride(state.strideM).toString())
                    DiagRow("Learned stride: running", Fmt.stride(state.strideRunM).toString())
                    DiagRow("Learned stride: walking", Fmt.stride(state.strideWalkM).toString())
                    DiagRow("Distance from steps", Fmt.distance(state.stepDistanceM).toString())
                } else {
                    DiagRow("Step counter", "Off")
                }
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

/** Live OpenStreetMap map following your position (can be turned off in settings). */
@Composable
private fun LiveMap(state: TrackingSession.State, onOpen: () -> Unit) {
    val settings = Settings.state.collectAsState().value
    val styleUrl = settings.mapStyle.url
    var failed by remember { mutableStateOf(false) }
    if (!settings.liveMap || styleUrl == null || failed) return
    val points = remember(state.pointCount, state.status) { TrackingSession.trackSnapshot() }
    androidx.compose.foundation.layout.Box(
        Modifier
            .fillMaxWidth()
            .height(220.dp)
            .clip(androidx.compose.foundation.shape.RoundedCornerShape(12.dp)),
    ) {
        RouteMap(points, styleUrl, Modifier.fillMaxSize(), follow = true, onFailed = { failed = true })
        // Tap opens the full-screen map (pinch to zoom); drags still scroll the page.
        androidx.compose.foundation.layout.Box(Modifier.fillMaxSize().clickable(onClick = onOpen))
        Text(
            "Tap to expand",
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(8.dp)
                .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.8f), androidx.compose.foundation.shape.RoundedCornerShape(6.dp))
                .padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

/** Full-screen live map while recording: pinch to zoom, pan freely, "Follow me" to re-centre. */
@Composable
fun LiveMapScreen(onBack: () -> Unit) {
    val state by TrackingSession.state.collectAsState()
    val styleUrl = Settings.state.collectAsState().value.mapStyle.url ?: com.running.tracker.settings.MapStyle.LIBERTY.url!!
    var follow by remember { mutableStateOf(true) }
    var failed by remember { mutableStateOf(false) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            now = System.currentTimeMillis()
            delay(1000)
        }
    }
    LaunchedEffect(state.status) { if (state.status == Status.IDLE) onBack() }
    val points = remember(state.pointCount, state.status) { TrackingSession.trackSnapshot() }

    androidx.compose.foundation.layout.Box(Modifier.fillMaxSize()) {
        if (failed) {
            Text("Map unavailable (offline?)", Modifier.align(Alignment.Center))
        } else {
            RouteMap(
                points, styleUrl, Modifier.fillMaxSize(),
                interactive = true, follow = follow,
                onFailed = { failed = true }, onUserGesture = { follow = false },
            )
        }
        androidx.compose.material3.IconButton(
            onClick = onBack,
            modifier = Modifier
                .padding(8.dp)
                .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.85f), androidx.compose.foundation.shape.RoundedCornerShape(50)),
        ) {
            androidx.compose.material3.Icon(
                androidx.compose.material.icons.Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back",
            )
        }
        Card(
            Modifier
                .align(Alignment.BottomCenter)
                .padding(12.dp)
                .fillMaxWidth(),
        ) {
            Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                StatTile("Time", Fmt.duration(state.elapsedMs(now)), Modifier.weight(1f), compact = true)
                StatTile("Distance", Fmt.distance(state.distanceM), Modifier.weight(1f), compact = true)
                if (!follow) {
                    Button(onClick = { follow = true }) { Text("Follow me") }
                }
            }
        }
    }
}

