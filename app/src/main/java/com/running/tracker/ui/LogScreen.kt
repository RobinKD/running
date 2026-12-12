package com.running.tracker.ui

import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.running.tracker.log.AppLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun LogScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var entries by remember { mutableStateOf<List<AppLog.Entry>?>(null) }
    var problemsOnly by remember { mutableStateOf(false) }
    var reload by remember { mutableIntStateOf(0) }
    var confirmClear by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()

    LaunchedEffect(reload) {
        entries = withContext(Dispatchers.IO) { AppLog.readEntries() }
    }

    val all = entries
    val shown = when {
        all == null -> null
        problemsOnly -> all.filter { it.level == AppLog.Level.WARN || it.level == AppLog.Level.ERROR }
        else -> all
    }

    // Newest entries are at the bottom: jump there whenever the list changes.
    LaunchedEffect(shown?.size) {
        if (!shown.isNullOrEmpty()) listState.scrollToItem(shown.lastIndex)
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
            }
            Text("Log", style = MaterialTheme.typography.headlineMedium)
        }
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedButton(onClick = { reload++ }) { Text("Refresh") }
            OutlinedButton(onClick = { scope.launch { shareLog(context) } }) { Text("Share") }
            OutlinedButton(onClick = { confirmClear = true }) { Text("Clear") }
            Checkbox(checked = problemsOnly, onCheckedChange = { problemsOnly = it })
            Text("Problems only")
        }

        when {
            shown == null ->
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            shown.isEmpty() ->
                Text(if (problemsOnly) "No warnings or errors." else "The log is empty.", Modifier.padding(top = 16.dp))
            else -> LazyColumn(
                state = listState,
                contentPadding = PaddingValues(vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                items(shown) { entry ->
                    Text(
                        entry.text,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        lineHeight = 14.sp,
                        color = when (entry.level) {
                            AppLog.Level.ERROR -> MaterialTheme.colorScheme.error
                            AppLog.Level.WARN -> MaterialTheme.colorScheme.tertiary
                            AppLog.Level.DEBUG -> MaterialTheme.colorScheme.onSurfaceVariant
                            AppLog.Level.INFO -> MaterialTheme.colorScheme.onSurface
                        },
                    )
                }
            }
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Clear the log?") },
            confirmButton = {
                TextButton(onClick = {
                    confirmClear = false
                    AppLog.clear()
                    reload++
                }) { Text("Clear") }
            },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancel") } },
        )
    }
}

/** Exports the log with device info and opens the share sheet (email, messages, Drive…). */
suspend fun shareLog(context: Context) {
    try {
        val file = withContext(Dispatchers.IO) { AppLog.exportFile(context) }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
        val send = Intent(Intent.ACTION_SEND)
            .setType("text/plain")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .putExtra(Intent.EXTRA_SUBJECT, "Running log")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        context.startActivity(Intent.createChooser(send, "Share log"))
    } catch (e: Exception) {
        AppLog.e("Log", "Couldn't export the log", e)
        Toast.makeText(context, "Couldn't export the log", Toast.LENGTH_LONG).show()
    }
}

/** On launch, tells the user if the app crashed or a recording was cut off last time. */
@Composable
fun StartupNotice(onOpenLog: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var crash by remember { mutableStateOf(AppLog.lastCrash()) }
    var interrupted by remember { mutableStateOf(AppLog.recordingWasInterrupted) }

    fun close() {
        AppLog.clearCrash()
        AppLog.clearInterruptedNotice()
        crash = null
        interrupted = false
    }

    if (crash == null && !interrupted) return

    AlertDialog(
        onDismissRequest = { close() },
        title = { Text(if (crash != null) "Running crashed last time" else "Recording was interrupted") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (interrupted) {
                    Text(
                        "Your last recording stopped because Android closed Running in the background, " +
                            "and that activity could not be saved. Setting Running's battery usage to " +
                            "\"Unrestricted\" usually prevents this.",
                    )
                }
                crash?.let {
                    Text("The error details were saved to the log. Sharing the log helps fix it.")
                    Text(
                        it.lineSequence().take(4).joinToString("\n"),
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { close(); onOpenLog() }) { Text("View log") }
        },
        dismissButton = {
            Row {
                TextButton(onClick = {
                    scope.launch {
                        shareLog(context)
                        close()
                    }
                }) { Text("Share log") }
                TextButton(onClick = { close() }) { Text("OK") }
            }
        },
    )
}
