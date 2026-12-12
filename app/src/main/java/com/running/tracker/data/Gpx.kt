package com.running.tracker.data

import com.running.tracker.model.ActivitySummary
import com.running.tracker.model.TrackPoint
import java.io.File
import java.io.Writer
import java.time.Instant

/** Writes a standard GPX 1.1 file that Strava, Garmin Connect, Komoot etc. can import. */
object Gpx {
    fun write(summary: ActivitySummary, points: List<TrackPoint>, out: File) {
        out.bufferedWriter().use { write(summary, points, it) }
    }

    fun write(summary: ActivitySummary, points: List<TrackPoint>, w: Writer) {
        run {
            w.write("""<?xml version="1.0" encoding="UTF-8"?>""")
            w.write("\n<gpx version=\"1.1\" creator=\"Running\" xmlns=\"http://www.topografix.com/GPX/1/1\">\n")
            w.write("  <metadata><time>${Instant.ofEpochMilli(summary.startTime)}</time></metadata>\n")
            w.write("  <trk>\n    <name>${summary.type.label}</name>\n    <type>${summary.type.name.lowercase()}</type>\n")
            var currentSegment: Int? = null
            for (p in points) {
                if (p.segment != currentSegment) {
                    if (currentSegment != null) w.write("    </trkseg>\n")
                    w.write("    <trkseg>\n")
                    currentSegment = p.segment
                }
                w.write("      <trkpt lat=\"${p.lat}\" lon=\"${p.lon}\">")
                p.alt?.let { w.write("<ele>${"%.1f".format(java.util.Locale.US, it)}</ele>") }
                w.write("<time>${Instant.ofEpochMilli(p.time)}</time></trkpt>\n")
            }
            if (currentSegment != null) w.write("    </trkseg>\n")
            w.write("  </trk>\n</gpx>\n")
        }
    }
}
