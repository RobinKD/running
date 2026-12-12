package com.running.tracker.data

import com.running.tracker.model.ActivitySummary
import com.running.tracker.model.ActivityType
import com.running.tracker.model.TrackPoint
import com.running.tracker.stats.Stats
import java.io.Writer
import java.time.Instant
import java.util.Locale

/** Writes a Garmin TCX file (accepted by Garmin Connect, Strava, TrainingPeaks…). */
object Tcx {
    fun write(summary: ActivitySummary, points: List<TrackPoint>, w: Writer) {
        val sport = when (summary.type) {
            ActivityType.RUN -> "Running"
            ActivityType.RIDE -> "Biking"
            ActivityType.WALK -> "Other"
        }
        val start = Instant.ofEpochMilli(summary.startTime)
        val profile = Stats.profile(points)

        w.write("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        w.write("<TrainingCenterDatabase xmlns=\"http://www.garmin.com/xmlschemas/TrainingCenterDatabase/v2\">\n")
        w.write("  <Activities>\n    <Activity Sport=\"$sport\">\n      <Id>$start</Id>\n")
        w.write("      <Lap StartTime=\"$start\">\n")
        w.write("        <TotalTimeSeconds>${summary.movingTimeMs / 1000}</TotalTimeSeconds>\n")
        w.write("        <DistanceMeters>${fmt(summary.distanceM)}</DistanceMeters>\n")
        w.write("        <Calories>0</Calories>\n        <Intensity>Active</Intensity>\n")
        w.write("        <TriggerMethod>Manual</TriggerMethod>\n")

        var currentSegment: Int? = null
        points.forEachIndexed { i, p ->
            if (p.segment != currentSegment) {
                if (currentSegment != null) w.write("        </Track>\n")
                w.write("        <Track>\n")
                currentSegment = p.segment
            }
            w.write("          <Trackpoint><Time>${Instant.ofEpochMilli(p.time)}</Time>")
            w.write("<Position><LatitudeDegrees>${p.lat}</LatitudeDegrees><LongitudeDegrees>${p.lon}</LongitudeDegrees></Position>")
            p.alt?.let { w.write("<AltitudeMeters>${fmt(it)}</AltitudeMeters>") }
            w.write("<DistanceMeters>${fmt(profile[i].distM)}</DistanceMeters></Trackpoint>\n")
        }
        if (currentSegment != null) w.write("        </Track>\n")
        w.write("      </Lap>\n    </Activity>\n  </Activities>\n</TrainingCenterDatabase>\n")
    }

    private fun fmt(v: Double) = String.format(Locale.US, "%.1f", v)
}
