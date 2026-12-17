package com.running.tracker.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.health.connect.client.PermissionController
import com.running.tracker.data.ActivityStore
import com.running.tracker.data.ImportResult
import com.running.tracker.health.HealthData
import com.running.tracker.health.HealthImport
import com.running.tracker.log.AppLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * "Import from Health Connect": asks for access if needed, lists running, cycling and walking
 * workouts from other apps, and imports the ones you tick.
 */
@Composable
fun HealthImportDialog(store: ActivityStore, onDone: (ImportResult?) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var found by remember { mutableStateOf<HealthImport.Found?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var working by remember { mutableStateOf(true) }
    val selected = remember { mutableStateListOf<String>() }

    fun load() {
        working = true
        scope.launch {
            val f = runCatching { withContext(Dispatchers.IO) { HealthImport.find(context, store) } }
                .onFailure { AppLog.w("HealthImport", "Couldn't read Health Connect", it) }
                .getOrNull()
            if (f == null) {
                message = "Couldn't read workouts from Health Connect. Running needs access to exercise data."
            } else {
                found = f
                selected.clear()
                selected += f.candidates.filter { !it.alreadyHave }.map { it.key }
            }
            working = false
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        PermissionController.createRequestPermissionResultContract(),
    ) { granted ->
        if (HealthImport.EXERCISE in granted) load() else {
            working = false
            message = "Running wasn't given access to your workouts in Health Connect."
        }
    }

    LaunchedEffect(Unit) {
        when (HealthData.availability(context)) {
            HealthData.Availability.AVAILABLE -> {
                val granted = HealthData.granted(context)
                if (HealthImport.EXERCISE in granted) load() else permissionLauncher.launch(HealthImport.PERMISSIONS)
            }
            HealthData.Availability.NEEDS_INSTALL_OR_UPDATE -> {
                working = false
                message = "Install or update Health Connect from the Play Store first (Settings → Health Connect)."
            }
            HealthData.Availability.UNAVAILABLE -> {
                working = false
                message = "Health Connect isn't available on this phone."
            }
        }
    }

    val f = found
    AlertDialog(
        onDismissRequest = { if (!working) onDone(null) },
        title = { Text("Import from Health Connect") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                when {
                    working -> Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator()
                        Text(if (f == null) "Reading your workouts…" else "Importing…")
                    }
                    message != null -> Text(message!!)
                    f != null && f.candidates.isEmpty() -> Text(
                        "No running, cycling or walking workouts from other apps in Health Connect." +
                            if (f.otherKinds > 0) " (${f.otherKinds} workouts of other kinds aren't supported.)" else "",
                    )
                    f != null -> {
                        if (!f.routesAllowed) {
                            Note("Routes aren't allowed, so workouts import without a map. You can allow them in Health Connect → App permissions → Running.")
                        }
                        if (!f.historyAllowed) {
                            Note("Only about the last 30 days are visible. Allow \"past data\" for Running in Health Connect to see older workouts.")
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("${selected.size} of ${f.candidates.size} selected", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                            TextButton(onClick = {
                                selected.clear()
                                selected += f.candidates.filter { !it.alreadyHave }.map { it.key }
                            }) { Text("New only") }
                            TextButton(onClick = { selected.clear() }) { Text("None") }
                        }
                        LazyColumn(Modifier.heightIn(max = 360.dp)) {
                            items(f.candidates, key = { it.key }) { c ->
                                val on = c.key in selected
                                Row(
                                    Modifier
                                        .fillMaxWidth()
                                        .clickable { if (on) selected.remove(c.key) else selected.add(c.key) }
                                        .padding(vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Checkbox(checked = on, onCheckedChange = { if (it) selected.add(c.key) else selected.remove(c.key) })
                                    Column(Modifier.weight(1f)) {
                                        val dist = c.distanceM?.takeIf { it > 0 }?.let { " · ${Fmt.distance(it)}" } ?: ""
                                        Text(
                                            "${c.title?.takeIf { it.isNotBlank() } ?: c.type.label}$dist · ${Fmt.duration(c.movingMs)}",
                                            style = MaterialTheme.typography.bodyMedium,
                                        )
                                        val detail = buildList {
                                            add(Fmt.date(c.startMs))
                                            add(c.source)
                                            add(
                                                when (c.routeStatus) {
                                                    HealthImport.RouteStatus.ROUTE -> "with route"
                                                    HealthImport.RouteStatus.NO_ROUTE -> "no route"
                                                    HealthImport.RouteStatus.NOT_ALLOWED -> "route not allowed"
                                                },
                                            )
                                            if (c.alreadyHave) add("already in your activities")
                                        }.joinToString(" · ")
                                        Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (f != null && f.candidates.isNotEmpty() && message == null) {
                TextButton(
                    enabled = !working && selected.isNotEmpty(),
                    onClick = {
                        working = true
                        val chosen = f.candidates.filter { it.key in selected }
                        scope.launch {
                            val result = withContext(Dispatchers.IO) { HealthImport.import(store, chosen) }
                            onDone(result)
                        }
                    },
                ) { Text("Import ${selected.size}") }
            }
        },
        dismissButton = {
            TextButton(enabled = !working, onClick = { onDone(null) }) { Text("Close") }
        },
    )
}

@Composable
private fun Note(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
