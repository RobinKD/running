package com.running.tracker.health

import kotlinx.coroutines.flow.MutableStateFlow

/** Set when Health Connect opens Running to show how health data is used. */
object HealthRationale {
    val show = MutableStateFlow(false)

    const val TEXT =
        "Running only reads the health data you switch on in Settings → Health Connect, and only to show it to you:\n\n" +
            "• Heart rate during your activities: heart-rate charts, averages and zones.\n" +
            "• Resting heart rate: personal heart-rate zones and recovery.\n" +
            "• Weight: calorie estimates.\n" +
            "• Sleep and heart-rate variability: the recovery card.\n\n" +
            "If you allow it, Running also saves your activities (type, time, distance, steps, calories; never routes) " +
            "to Health Connect.\n\nNothing leaves your phone: Running has no server, and health data is never shared with friends."
}
