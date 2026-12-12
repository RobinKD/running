package com.running.tracker.ui

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import com.running.tracker.data.ImportResult
import com.running.tracker.data.Importer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.running.tracker.update.UpdatePrompt
import com.running.tracker.update.Updates
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.running.tracker.data.ActivityStore

private sealed interface Screen {
    data object Record : Screen
    data object History : Screen
    data object Log : Screen
    data class Detail(val id: String) : Screen
}

@Composable
fun RunningTheme(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val dark = isSystemInDarkTheme()
    val scheme = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
            if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        dark -> darkColorScheme(primary = Color(0xFF4DB6AC))
        else -> lightColorScheme(primary = Color(0xFF00897B))
    }
    MaterialTheme(colorScheme = scheme, content = content)
}

@Composable
fun RunningApp(store: ActivityStore) {
    var screen by remember { mutableStateOf<Screen>(Screen.Record) }
    val context = LocalContext.current

    // Look for a newer GitHub release once per app launch (silent if none or offline).
    LaunchedEffect(Unit) { Updates.check(context, manual = false) }
    UpdatePrompt()
    StartupNotice(onOpenLog = { screen = Screen.Log })

    // Import files shared to the app or opened with it from a file manager.
    var sharedImportResult by remember { mutableStateOf<ImportResult?>(null) }
    LaunchedEffect(Unit) {
        Importer.pending.collect { uris ->
            if (uris.isEmpty()) return@collect
            Importer.pending.value = emptyList()
            sharedImportResult = withContext(Dispatchers.IO) { Importer.run(context, store, uris) }
            screen = Screen.History
        }
    }
    sharedImportResult?.let { result ->
        ImportResultDialog(
            result,
            onDismiss = { sharedImportResult = null },
            onOpen = { id -> screen = Screen.Detail(id) },
        )
    }

    Scaffold(
        bottomBar = {
            if (screen !is Screen.Detail) {
                NavigationBar {
                    NavigationBarItem(
                        selected = screen == Screen.Record,
                        onClick = { screen = Screen.Record },
                        icon = { Icon(Icons.Filled.PlayArrow, contentDescription = null) },
                        label = { Text("Record") },
                    )
                    NavigationBarItem(
                        selected = screen == Screen.History,
                        onClick = { screen = Screen.History },
                        icon = { Icon(Icons.AutoMirrored.Filled.List, contentDescription = null) },
                        label = { Text("Activities") },
                    )
                    NavigationBarItem(
                        selected = screen == Screen.Log,
                        onClick = { screen = Screen.Log },
                        icon = { Icon(Icons.Filled.Info, contentDescription = null) },
                        label = { Text("Log") },
                    )
                }
            }
        },
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize()) {
            when (val s = screen) {
                Screen.Record -> RecordScreen(store, onSaved = { id -> screen = Screen.Detail(id) })
                Screen.History -> HistoryScreen(store, onOpen = { id -> screen = Screen.Detail(id) })
                Screen.Log -> LogScreen()
                is Screen.Detail -> {
                    BackHandler { screen = Screen.History }
                    DetailScreen(store, s.id, onBack = { screen = Screen.History })
                }
            }
        }
    }
}

/** A labelled number, used everywhere for stats. */
@Composable
fun StatTile(label: String, value: String, modifier: Modifier = Modifier, big: Boolean = false) {
    Column(modifier) {
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            value,
            fontSize = if (big) 44.sp else 24.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}
