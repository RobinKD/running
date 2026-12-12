package com.running.tracker.update

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.running.tracker.BuildConfig
import com.running.tracker.log.AppLog
import com.running.tracker.tracking.TrackingSession
import kotlinx.coroutines.launch
import java.io.File

/** Shows the "update available" dialog when there is one, but never during a recording. */
@Composable
fun UpdatePrompt() {
    val release by Updates.available.collectAsState()
    val session by TrackingSession.state.collectAsState()
    val r = release ?: return
    if (session.status != TrackingSession.Status.IDLE) return
    UpdateDialog(r)
}

@Composable
private fun UpdateDialog(release: Release) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var downloading by remember(release) { mutableStateOf(false) }
    var progress by remember(release) { mutableFloatStateOf(0f) }
    var apk by remember(release) { mutableStateOf<File?>(null) }
    var error by remember(release) { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = { if (!downloading) Updates.dismiss() },
        title = { Text("Update available") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Version ${release.version} is out. You have ${BuildConfig.VERSION_NAME}.")
                if (release.notes.isNotBlank()) {
                    Text(
                        plainNotes(release.notes).take(2000),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier
                            .heightIn(max = 220.dp)
                            .verticalScroll(rememberScrollState()),
                    )
                }
                when {
                    downloading && progress >= 0f ->
                        LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                    downloading ->
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    apk != null ->
                        Text("Downloaded. If Android asks, allow Running to install apps, then tap Install again.")
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            val file = apk
            when {
                release.apkUrl == null ->
                    TextButton(onClick = { Updates.openReleasePage(context, release) }) { Text("Open on GitHub") }
                file != null ->
                    TextButton(onClick = { Updates.install(context, file) }) { Text("Install") }
                else -> TextButton(
                    enabled = !downloading,
                    onClick = {
                        downloading = true
                        error = null
                        scope.launch {
                            try {
                                val downloaded = Updates.download(context, release) { progress = it }
                                apk = downloaded
                                AppLog.i("Update", "Downloaded ${downloaded.name} (${downloaded.length() / 1024} KB)")
                                Updates.install(context, downloaded)
                            } catch (e: Exception) {
                                AppLog.e("Update", "Downloading ${release.version} failed", e)
                                error = "Download failed: ${e.message ?: e.javaClass.simpleName}"
                            } finally {
                                downloading = false
                            }
                        }
                    },
                ) { Text(if (downloading) "Downloading…" else "Update") }
            }
        },
        dismissButton = {
            if (!downloading) {
                TextButton(onClick = { Updates.skip(context, release) }) { Text("Skip version") }
                TextButton(onClick = { Updates.dismiss() }) { Text("Later") }
            }
        },
    )
}

/** Turns GitHub Markdown release notes into readable plain text for the dialog. */
internal fun plainNotes(markdown: String): String =
    markdown.lines()
        .filterNot { it.trim().startsWith("**Full Changelog**") }
        .joinToString("\n") { line ->
            var l = line.trimEnd()
            l = l.replace(Regex("""^#{1,6}\s*"""), "")                       // headings
            l = l.replace(Regex("""^(\s*)[-*+]\s+"""), "$1• ")              // bullets
            l = l.replace(Regex("""\[([^\]]+)]\([^)]+\)"""), "$1")          // links -> text
            l = l.replace("**", "").replace("__", "").replace("`", "")
            l
        }
        .replace(Regex("""\n{3,}"""), "\n\n")
        .trim()

