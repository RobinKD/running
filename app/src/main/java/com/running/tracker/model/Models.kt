package com.running.tracker.model

/** One accepted GPS fix. [segment] increases after each pause, so gaps are never counted as distance. */
data class TrackPoint(
    val lat: Double,
    val lon: Double,
    val alt: Double?,
    val time: Long,
    val accuracy: Float,
    val segment: Int,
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
)
