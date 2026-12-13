package com.running.tracker.ui

import android.content.Intent
import android.os.Build
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.running.tracker.BuildConfig
import com.running.tracker.model.ActivityType
import com.running.tracker.settings.DEFAULT_STRIDE_RUN
import com.running.tracker.settings.DEFAULT_STRIDE_WALK
import com.running.tracker.settings.ChartSmoothing
import com.running.tracker.settings.MapStyle
import com.running.tracker.settings.Settings
import com.running.tracker.settings.SpeedDisplay
import com.running.tracker.settings.ThemeMode
import com.running.tracker.settings.Units
import com.running.tracker.settings.VoiceInterval
import com.running.tracker.update.Updates
import kotlinx.coroutines.launch

@Composable
fun SettingsScreen(onOpenLog: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val s by Settings.state.collectAsState()

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(vertical = 16.dp),
    ) {
        Text(
            "Settings",
            style = MaterialTheme.typography.headlineMedium,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
        )

        Section("Units & display")
        ChoiceRow("Units", s.units, Units.entries, { it.label }) { v -> Settings.update { it.copy(units = v) } }
        ChoiceRow("Runs show", s.runDisplay, SpeedDisplay.entries, { rateLabel(it, s.units) }) { v -> Settings.update { it.copy(runDisplay = v) } }
        ChoiceRow("Walks show", s.walkDisplay, SpeedDisplay.entries, { rateLabel(it, s.units) }) { v -> Settings.update { it.copy(walkDisplay = v) } }
        ChoiceRow("Rides show", s.rideDisplay, SpeedDisplay.entries, { rateLabel(it, s.units) }) { v -> Settings.update { it.copy(rideDisplay = v) } }
        ChoiceRow("Theme", s.theme, ThemeMode.entries, { it.label }) { v -> Settings.update { it.copy(theme = v) } }
        ChoiceRow("Chart smoothing", s.chartSmoothing, ChartSmoothing.entries, { it.label }) { v ->
            Settings.update { it.copy(chartSmoothing = v) }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            SwitchRow("Wallpaper colours", "Use colours from your wallpaper (Android 12+)", s.dynamicColor) { v ->
                Settings.update { it.copy(dynamicColor = v) }
            }
        }

        Section("Map")
        ChoiceRow("Map style", s.mapStyle, MapStyle.entries, { it.label }) { v -> Settings.update { it.copy(mapStyle = v) } }
        if (s.mapStyle != MapStyle.OFF) {
            SwitchRow("Live map while recording", "Shows your route as you go (uses mobile data)", s.liveMap) { v ->
                Settings.update { it.copy(liveMap = v) }
            }
        }
        Text(
            "Maps © OpenStreetMap contributors, tiles by OpenFreeMap.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
        )

        Section("Recording")
        ChoiceRow("Default activity", s.defaultType, ActivityType.entries, { it.label }) { v ->
            Settings.update { it.copy(defaultType = v) }
        }
        ChoiceRow(
            "GPS update interval", s.gpsIntervalMs, listOf(1000L, 2000L, 5000L),
            { ms -> if (ms == 1000L) "Every second (most precise)" else "Every ${ms / 1000} seconds (saves battery)" },
        ) { v -> Settings.update { it.copy(gpsIntervalMs = v) } }
        ChoiceRow(
            "GPS accuracy filter", s.maxAccuracyM, listOf(10, 15, 25, 40, 60),
            { m -> "Ignore positions less accurate than $m m" + if (m == 25) " (recommended)" else "" },
        ) { v -> Settings.update { it.copy(maxAccuracyM = v) } }
        SwitchRow("Auto-pause", "Pause the timer when you stop moving", s.autoPause) { v ->
            Settings.update { it.copy(autoPause = v) }
        }
        SwitchRow("Keep screen on", "While recording", s.keepScreenOn) { v ->
            Settings.update { it.copy(keepScreenOn = v) }
        }
        SwitchRow(
            "Use step counter",
            "Runs and walks: cadence, stride, no distance while standing still, distance when GPS is weak",
            s.useStepCounter,
        ) { v -> Settings.update { it.copy(useStepCounter = v) } }
        if (s.useStepCounter) {
            ActionRow(
                "Learned stride length",
                "Running ${Fmt.stride(s.strideRunM)} · Walking ${Fmt.stride(s.strideWalkM)} " +
                    "(told apart by cadence, so walking breaks don't affect your running stride). Tap to reset.",
            ) {
                Settings.update { it.copy(strideRunM = DEFAULT_STRIDE_RUN, strideWalkM = DEFAULT_STRIDE_WALK) }
            }
        }
        ActionRow("Battery optimisation", "If recording stops with the screen off, set Running to \"Unrestricted\"") {
            context.startActivity(
                Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }

        Section("Voice coach")
        ChoiceRow(
            "Announcements", s.voice, VoiceInterval.entries,
            { v -> v.label.replace("km/mi", if (s.units == Units.IMPERIAL) "mi" else "km") },
        ) { v -> Settings.update { it.copy(voice = v) } }

        Section("App")
        SwitchRow("Check for updates", "Look for a new version when the app starts", s.autoUpdateCheck) { v ->
            Settings.update { it.copy(autoUpdateCheck = v) }
        }
        ActionRow("Check now", "Running ${BuildConfig.VERSION_NAME}") {
            scope.launch { Updates.check(context, manual = true) }
        }
        ActionRow("Log", "What the app did, GPS problems, errors. Share it to report a bug.") { onOpenLog() }
    }
}

@Composable
private fun Section(title: String) {
    HorizontalDivider(Modifier.padding(top = 12.dp))
    Text(
        title,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 4.dp),
    )
}

@Composable
private fun SettingRow(title: String, subtitle: String, onClick: () -> Unit, trailing: @Composable () -> Unit = {}) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        trailing()
    }
}

@Composable
private fun SwitchRow(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    SettingRow(title, subtitle, onClick = { onChange(!checked) }) {
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun ActionRow(title: String, subtitle: String, onClick: () -> Unit) {
    SettingRow(title, subtitle, onClick = onClick)
}

@Composable
private fun <T> ChoiceRow(
    title: String,
    current: T,
    options: List<T>,
    label: (T) -> String,
    onSelect: (T) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    SettingRow(title, label(current), onClick = { open = true })
    if (open) {
        AlertDialog(
            onDismissRequest = { open = false },
            title = { Text(title) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(0.dp)) {
                    options.forEach { option ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable { onSelect(option); open = false }
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = option == current, onClick = { onSelect(option); open = false })
                            Text(label(option))
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { open = false }) { Text("Cancel") } },
        )
    }
}

/** "Pace (min/km)" or "Speed (mph)": labels in the units currently selected. */
private fun rateLabel(d: SpeedDisplay, units: Units): String = when (d) {
    SpeedDisplay.PACE -> if (units == Units.IMPERIAL) "Pace (min/mi)" else "Pace (min/km)"
    SpeedDisplay.SPEED -> if (units == Units.IMPERIAL) "Speed (mph)" else "Speed (km/h)"
}
