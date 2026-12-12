package com.running.tracker.model

/** One accepted GPS fix. [segment] increases after each pause, so gaps are never counted as distance. */
data class TrackPoint(
    val lat: Double,
    val lon: Double,
    val alt: Double?,
    val time: Long,
    val accuracy: Float,
    val segment: Int,
    /** Distance from the start in metres, as measured live (GPS + steps). Null for imported tracks. */
    val dist: Double? = null,
    /** Steps since the start (phone step counter). Null when not available. */
    val steps: Int? = null,
)

enum class ActivityType(val label: String) {
    RUN("Run"),
    RIDE("Ride"),
    WALK("Walk"),
}

data class ActivitySummary(
    val id: String,
    val type: ActivityType,
    val startTime: Long,
    val endTime: Long,
    val movingTimeMs: Long,
    val distanceM: Double,
    val elevationGainM: Double,
    /** Effort distance in metres -> fastest moving time in ms. */
    val bestEfforts: Map<Int, Long>,
    /** Total steps from the phone's step counter, if recorded. */
    val steps: Int? = null,
    /**
     * Intensity-weighted, grade-adjusted average speed (m/s), used for training load.
     * Null for activities saved by older versions until it is computed.
     */
    val normSpeedMps: Double? = null,
    val elevationLossM: Double? = null,
    val maxSpeedMps: Double? = null,
)
