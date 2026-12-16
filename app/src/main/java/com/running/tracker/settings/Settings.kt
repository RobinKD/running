package com.running.tracker.settings

import android.content.Context
import android.content.SharedPreferences
import com.running.tracker.model.ActivityType
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class Units(val label: String) {
    METRIC("Metric (km, m)"),
    IMPERIAL("Imperial (mi, ft)"),
}

enum class ThemeMode(val label: String) {
    SYSTEM("Follow system"),
    LIGHT("Light"),
    DARK("Dark"),
}

enum class SpeedDisplay(val label: String) {
    PACE("Pace (time per km/mi)"),
    SPEED("Speed (km/h or mph)"),
}

/** Spoken updates during a recording. [distanceUnits] is in km or miles, depending on the units setting. */
/** Map look. Styles come from OpenFreeMap (OpenStreetMap data, free, no key). */
enum class MapStyle(val label: String, val url: String?) {
    LIBERTY("Liberty (colourful)", "https://tiles.openfreemap.org/styles/liberty"),
    BRIGHT("Bright", "https://tiles.openfreemap.org/styles/bright"),
    POSITRON("Positron (light grey)", "https://tiles.openfreemap.org/styles/positron"),
    OFF("No map (simple drawing)", null),
}

/**
 * How much charts are smoothed: [windowS] is the averaging window for pace/speed,
 * [radius] the number of neighbouring chart points averaged on each side.
 */
enum class ChartSmoothing(val label: String, val windowS: Double, val radius: Int) {
    OFF("Off (most detail)", 5.0, 0),
    LIGHT("Light", 15.0, 1),
    MEDIUM("Medium", 30.0, 3),
    STRONG("Strong", 60.0, 8),
}

enum class VoiceInterval(val label: String, val distanceUnits: Double = 0.0, val minutes: Int = 0) {
    OFF("Off"),
    HALF("Every 0.5 km/mi", distanceUnits = 0.5),
    ONE("Every 1 km/mi", distanceUnits = 1.0),
    TWO("Every 2 km/mi", distanceUnits = 2.0),
    FIVE("Every 5 km/mi", distanceUnits = 5.0),
    MIN5("Every 5 minutes", minutes = 5),
    MIN10("Every 10 minutes", minutes = 10),
}

const val DEFAULT_STRIDE_RUN = 1.0
const val DEFAULT_STRIDE_WALK = 0.72

/** Running and walking are told apart by cadence (steps per minute). */
object Gait {
    /** Learning: a stretch counts as running only at or above this cadence… */
    const val RUN_MIN_SPM = 140.0
    /** …and as walking only at or below this one. Stretches in between are ignored. */
    const val WALK_MAX_SPM = 125.0
    /** Using: which learned stride to apply for distance from steps. */
    const val SPLIT_SPM = 133.0
}

data class AppSettings(
    // Units & display
    val units: Units = Units.METRIC,
    val theme: ThemeMode = ThemeMode.SYSTEM,
    val dynamicColor: Boolean = true,
    val runDisplay: SpeedDisplay = SpeedDisplay.PACE,
    val walkDisplay: SpeedDisplay = SpeedDisplay.PACE,
    val rideDisplay: SpeedDisplay = SpeedDisplay.SPEED,
    // Recording
    val defaultType: ActivityType = ActivityType.RUN,
    val gpsIntervalMs: Long = 1000L,
    val maxAccuracyM: Int = 25,
    val autoPause: Boolean = false,
    val keepScreenOn: Boolean = false,
    val useStepCounter: Boolean = true,
    val mapStyle: MapStyle = MapStyle.LIBERTY,
    val liveMap: Boolean = true,
    val chartSmoothing: ChartSmoothing = ChartSmoothing.MEDIUM,
    // Health Connect (each needs its own permission)
    val hcHeartRate: Boolean = false,
    val hcResting: Boolean = false,
    val hcWeight: Boolean = false,
    val hcRecovery: Boolean = false,
    val hcWrite: Boolean = false,
    /**
     * Learned stride lengths (m per step) for the running and walking gaits, whatever the
     * activity type: walking breaks during a run teach the walking stride, not the running one.
     */
    val strideRunM: Double = DEFAULT_STRIDE_RUN,
    val strideWalkM: Double = DEFAULT_STRIDE_WALK,
    // Voice
    val voice: VoiceInterval = VoiceInterval.OFF,
    // App
    val autoUpdateCheck: Boolean = true,
) {
    fun strideFor(type: ActivityType): Double = if (type == ActivityType.WALK) strideWalkM else strideRunM

    /** Stride for the current gait, from cadence; falls back to the activity type. */
    fun strideFor(cadenceSpm: Double?, type: ActivityType): Double = when {
        cadenceSpm == null -> strideFor(type)
        cadenceSpm >= Gait.SPLIT_SPM -> strideRunM
        else -> strideWalkM
    }

    fun displayFor(type: ActivityType): SpeedDisplay = when (type) {
        ActivityType.RUN -> runDisplay
        ActivityType.WALK -> walkDisplay
        ActivityType.RIDE -> rideDisplay
    }
}

/** App settings, saved in SharedPreferences and exposed as a StateFlow. */
object Settings {
    private lateinit var prefs: SharedPreferences
    private val _state = MutableStateFlow(AppSettings())
    val state: StateFlow<AppSettings> = _state.asStateFlow()

    /** Current values, for non-UI code (formatting, tracking). */
    val current: AppSettings get() = _state.value

    fun init(context: Context) {
        prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
        _state.value = load()
    }

    fun update(transform: (AppSettings) -> AppSettings) {
        val next = transform(_state.value)
        _state.value = next
        if (::prefs.isInitialized) save(next)
    }

    private fun load(): AppSettings {
        val d = AppSettings()
        return AppSettings(
            units = enumOr(prefs.getString("units", null), d.units),
            theme = enumOr(prefs.getString("theme", null), d.theme),
            dynamicColor = prefs.getBoolean("dynamicColor", d.dynamicColor),
            runDisplay = enumOr(prefs.getString("runDisplay", null), d.runDisplay),
            walkDisplay = enumOr(prefs.getString("walkDisplay", null), d.walkDisplay),
            rideDisplay = enumOr(prefs.getString("rideDisplay", null), d.rideDisplay),
            defaultType = enumOr(prefs.getString("defaultType", null), d.defaultType),
            gpsIntervalMs = prefs.getLong("gpsIntervalMs", d.gpsIntervalMs),
            maxAccuracyM = prefs.getInt("maxAccuracyM", d.maxAccuracyM),
            autoPause = prefs.getBoolean("autoPause", d.autoPause),
            keepScreenOn = prefs.getBoolean("keepScreenOn", d.keepScreenOn),
            useStepCounter = prefs.getBoolean("useStepCounter", d.useStepCounter),
            mapStyle = enumOr(prefs.getString("mapStyle", null), d.mapStyle),
            liveMap = prefs.getBoolean("liveMap", d.liveMap),
            chartSmoothing = enumOr(prefs.getString("chartSmoothing", null), d.chartSmoothing),
            hcHeartRate = prefs.getBoolean("hcHeartRate", d.hcHeartRate),
            hcResting = prefs.getBoolean("hcResting", d.hcResting),
            hcWeight = prefs.getBoolean("hcWeight", d.hcWeight),
            hcRecovery = prefs.getBoolean("hcRecovery", d.hcRecovery),
            hcWrite = prefs.getBoolean("hcWrite", d.hcWrite),
            // "Gait" keys: strides learned by the old per-activity method (mixed with walking breaks) are dropped.
            strideRunM = prefs.getFloat("strideRunGaitM", d.strideRunM.toFloat()).toDouble(),
            strideWalkM = prefs.getFloat("strideWalkGaitM", d.strideWalkM.toFloat()).toDouble(),
            voice = enumOr(prefs.getString("voice", null), d.voice),
            autoUpdateCheck = prefs.getBoolean("autoUpdateCheck", d.autoUpdateCheck),
        )
    }

    private fun save(s: AppSettings) {
        prefs.edit()
            .putString("units", s.units.name)
            .putString("theme", s.theme.name)
            .putBoolean("dynamicColor", s.dynamicColor)
            .putString("runDisplay", s.runDisplay.name)
            .putString("walkDisplay", s.walkDisplay.name)
            .putString("rideDisplay", s.rideDisplay.name)
            .putString("defaultType", s.defaultType.name)
            .putLong("gpsIntervalMs", s.gpsIntervalMs)
            .putInt("maxAccuracyM", s.maxAccuracyM)
            .putBoolean("autoPause", s.autoPause)
            .putBoolean("keepScreenOn", s.keepScreenOn)
            .putBoolean("useStepCounter", s.useStepCounter)
            .putString("mapStyle", s.mapStyle.name)
            .putBoolean("liveMap", s.liveMap)
            .putString("chartSmoothing", s.chartSmoothing.name)
            .putBoolean("hcHeartRate", s.hcHeartRate)
            .putBoolean("hcResting", s.hcResting)
            .putBoolean("hcWeight", s.hcWeight)
            .putBoolean("hcRecovery", s.hcRecovery)
            .putBoolean("hcWrite", s.hcWrite)
            .putFloat("strideRunGaitM", s.strideRunM.toFloat())
            .putFloat("strideWalkGaitM", s.strideWalkM.toFloat())
            .putString("voice", s.voice.name)
            .putBoolean("autoUpdateCheck", s.autoUpdateCheck)
            .apply()
    }

    private inline fun <reified T : Enum<T>> enumOr(name: String?, default: T): T =
        name?.let { n -> enumValues<T>().firstOrNull { it.name == n } } ?: default
}
