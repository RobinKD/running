package com.running.tracker.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.running.tracker.data.ActivityStore
import com.running.tracker.data.ImportResult

@Composable
fun ImportResultDialog(result: ImportResult, onDismiss: () -> Unit, onOpen: ((String) -> Unit)? = null) {
    val single = result.imported.singleOrNull()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                when {
                    result.friendUpdates.isNotEmpty() && result.imported.isEmpty() -> "Received from a friend"
                    result.imported.isEmpty() && result.failures.isNotEmpty() -> "Import failed"
                    result.imported.isEmpty() -> "Nothing new to import"
                    else -> "Import complete"
                },
            )
        },
        text = {
            Column(
                Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                result.friendUpdates.forEach { Text(it) }
                val n = result.imported.size
                if (n > 0) Text("Imported $n activit${if (n == 1) "y" else "ies"}.")
                if (result.duplicates > 0) {
                    Text("${result.duplicates} already in your activities, skipped.")
                }
                if (result.failures.isNotEmpty()) {
                    Text("Couldn't import:", style = MaterialTheme.typography.titleSmall)
                    result.failures.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
                }
            }
        },
        confirmButton = {
            if (single != null && onOpen != null) {
                TextButton(onClick = { onDismiss(); onOpen(single.id) }) { Text("Open") }
            } else {
                TextButton(onClick = onDismiss) { Text("OK") }
            }
        },
        dismissButton = {
            if (single != null && onOpen != null) {
                TextButton(onClick = onDismiss) { Text("Close") }
            }
        },
    )
}

@Composable
fun ExportFormatDialog(onPick: (ActivityStore.Format) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Export as") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = { onPick(ActivityStore.Format.GPX) }) {
                    Text("GPX: works almost everywhere (Strava, Komoot, maps)")
                }
                TextButton(onClick = { onPick(ActivityStore.Format.TCX) }) {
                    Text("TCX: Garmin Connect, TrainingPeaks")
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
