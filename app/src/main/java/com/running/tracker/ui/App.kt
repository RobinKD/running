package com.running.tracker.ui

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.running.tracker.data.ActivityStore
import com.running.tracker.data.ImportResult
import com.running.tracker.data.Importer
import com.running.tracker.friends.DeepLinks
import com.running.tracker.settings.Settings
import com.running.tracker.settings.ThemeMode
import com.running.tracker.update.UpdatePrompt
import com.running.tracker.update.Updates
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private sealed interface Screen {
    data object Record : Screen
    data object History : Screen
    data object Progress : Screen
    data object Friends : Screen
    data class Friend(val id: String) : Screen
    data object Nearby : Screen
    data object Settings : Screen
    data object Log : Screen
    data class Detail(val id: String) : Screen
    data class Map(val id: String) : Screen
    data object LiveMap : Screen
}

@Composable
fun RunningTheme(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val settings by Settings.state.collectAsState()
    val dark = when (settings.theme) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    val scheme = when {
        settings.dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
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

    // Look for a newer GitHub release once per app launch (silent if none, offline or disabled).
    LaunchedEffect(Unit) { Updates.check(context, manual = false) }
    UpdatePrompt()
    StartupNotice(onOpenLog = { screen = Screen.Log })

    // Health Connect asked Running to explain how it uses health data.
    val showRationale by com.running.tracker.health.HealthRationale.show.collectAsState()
    if (showRationale) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { com.running.tracker.health.HealthRationale.show.value = false },
            title = { Text("How Running uses health data") },
            text = { Text(com.running.tracker.health.HealthRationale.TEXT) },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = { com.running.tracker.health.HealthRationale.show.value = false }) { Text("OK") }
            },
        )
    }

    // Friend links (running://friend, running://request) open the Friends tab, which handles them.
    val friendLink by DeepLinks.pending.collectAsState()
    LaunchedEffect(friendLink) { if (friendLink != null) screen = Screen.Friends }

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

    val isSubScreen = screen is Screen.Detail || screen is Screen.Map || screen == Screen.Log || screen == Screen.LiveMap ||
        screen is Screen.Friend || screen == Screen.Nearby
    Scaffold(
        bottomBar = {
            if (!isSubScreen) {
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
                        selected = screen == Screen.Progress,
                        onClick = { screen = Screen.Progress },
                        icon = { Icon(Icons.Filled.Star, contentDescription = null) },
                        label = { Text("Progress") },
                    )
                    NavigationBarItem(
                        selected = screen == Screen.Friends,
                        onClick = { screen = Screen.Friends },
                        icon = { Icon(Icons.Filled.Person, contentDescription = null) },
                        label = { Text("Friends") },
                    )
                    NavigationBarItem(
                        selected = screen == Screen.Settings,
                        onClick = { screen = Screen.Settings },
                        icon = { Icon(Icons.Filled.Settings, contentDescription = null) },
                        label = { Text("Settings") },
                    )
                }
            }
        },
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize()) {
            when (val s = screen) {
                Screen.Record -> RecordScreen(
                    store,
                    onSaved = { id -> screen = Screen.Detail(id) },
                    onOpenLiveMap = { screen = Screen.LiveMap },
                )
                Screen.LiveMap -> {
                    BackHandler { screen = Screen.Record }
                    LiveMapScreen(onBack = { screen = Screen.Record })
                }
                Screen.History -> HistoryScreen(store, onOpen = { id -> screen = Screen.Detail(id) })
                Screen.Progress -> ProgressScreen(store)
                Screen.Friends -> FriendsScreen(
                    store,
                    onOpenFriend = { id -> screen = Screen.Friend(id) },
                    onOpenNearby = { screen = Screen.Nearby },
                )
                is Screen.Friend -> {
                    BackHandler { screen = Screen.Friends }
                    FriendScreen(store, s.id, onBack = { screen = Screen.Friends })
                }
                Screen.Nearby -> {
                    BackHandler { screen = Screen.Friends }
                    NearbyScreen(store, onBack = { screen = Screen.Friends })
                }
                Screen.Settings -> SettingsScreen(onOpenLog = { screen = Screen.Log })
                Screen.Log -> {
                    BackHandler { screen = Screen.Settings }
                    LogScreen(onBack = { screen = Screen.Settings })
                }
                is Screen.Map -> {
                    BackHandler { screen = Screen.Detail(s.id) }
                    MapScreen(store, s.id, onBack = { screen = Screen.Detail(s.id) })
                }
                is Screen.Detail -> {
                    BackHandler { screen = Screen.History }
                    DetailScreen(store, s.id, onBack = { screen = Screen.History }, onOpenMap = { screen = Screen.Map(s.id) })
                }
            }
        }
    }
}

/** A labelled value, used everywhere for stats. */
@Composable
fun StatTile(label: String, value: String, modifier: Modifier = Modifier, big: Boolean = false, compact: Boolean = false) {
    StatTile(label, Measure(value, ""), modifier, big, compact)
}

/** A labelled value with its unit shown smaller, e.g. "12:34 min" or "5.123 km". */
@Composable
fun StatTile(label: String, measure: Measure, modifier: Modifier = Modifier, big: Boolean = false, compact: Boolean = false) {
    val valueSize = when {
        big -> 44.sp
        compact -> 18.sp
        else -> 24.sp
    }
    Column(modifier) {
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(verticalAlignment = Alignment.Bottom) {
            Text(
                measure.value,
                fontSize = valueSize,
                maxLines = 1,
                fontWeight = FontWeight.SemiBold,
            )
            if (measure.unit.isNotEmpty()) {
                Text(
                    measure.unit,
                    fontSize = if (big) 18.sp else if (compact) 11.sp else 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    modifier = Modifier.padding(start = 3.dp, bottom = if (big) 8.dp else 3.dp),
                )
            }
        }
    }
}
