package com.running.tracker.data

import android.util.Xml
import com.running.tracker.model.ActivityType
import com.running.tracker.model.TrackPoint
import com.running.tracker.stats.Geo
import com.running.tracker.stats.Stats
import org.xmlpull.v1.XmlPullParser
import java.io.BufferedInputStream
import java.io.FilterInputStream
import java.io.InputStream
import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.zip.ZipInputStream

/** A track read from a GPX or TCX file, ready to be saved. */
class ParsedTrack(
    val sourceName: String,
    val type: ActivityType,
    val points: List<TrackPoint>,
)

class ImportException(message: String) : Exception(message)

/**
 * Reads GPX (Strava, Garmin, Komoot, most apps) and TCX (Garmin) files,
 * and ZIP files containing several of them (for example a backup made by "Export all").
 */
object TrackImport {

    private const val MIN_STEP_M = 2.0 // same jitter filter as live recording

    /** Parses one input. A ZIP returns several tracks; [onError] gets per-file failures inside a ZIP. */
    fun parse(input: InputStream, name: String, onError: (String, Exception) -> Unit): List<ParsedTrack> {
        val buffered = BufferedInputStream(input)
        buffered.mark(4)
        val b0 = buffered.read()
        val b1 = buffered.read()
        buffered.reset()

        if (b0 == 'P'.code && b1 == 'K'.code) {
            val out = ArrayList<ParsedTrack>()
            val zip = ZipInputStream(buffered)
            while (true) {
                val entry = zip.nextEntry ?: break
                val entryName = entry.name.substringAfterLast('/')
                val lower = entryName.lowercase()
                if (entry.isDirectory || !(lower.endsWith(".gpx") || lower.endsWith(".tcx"))) continue
                try {
                    out += parseXml(NonClosing(zip), entryName)
                } catch (e: Exception) {
                    onError(entryName, e)
                }
            }
            return out
        }
        return listOf(parseXml(buffered, name))
    }

    /** One streaming parser for both formats: GPX uses trkseg/trkpt, TCX uses Track/Trackpoint. */
    private fun parseXml(input: InputStream, name: String): ParsedTrack {
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
        parser.setInput(input, null)

        val points = ArrayList<TrackPoint>()
        var segment = -1
        var type: ActivityType? = null
        var untimed = 0
        var sawTrackOrRoute = false

        var inPoint = false
        var lat: Double? = null
        var lon: Double? = null
        var ele: Double? = null
        var time: Long? = null
        val text = StringBuilder()

        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    text.clear()
                    when (parser.name) {
                        "trkseg", "Track" -> segment++
                        "trkpt", "Trackpoint" -> {
                            inPoint = true
                            lat = parser.getAttributeValue(null, "lat")?.toDoubleOrNull()
                            lon = parser.getAttributeValue(null, "lon")?.toDoubleOrNull()
                            ele = null
                            time = null
                        }
                        "rte" -> sawTrackOrRoute = true
                        "Activity" -> type = type ?: sportToType(parser.getAttributeValue(null, "Sport"))
                    }
                }
                XmlPullParser.TEXT -> text.append(parser.text)
                XmlPullParser.END_TAG -> {
                    val value = text.toString().trim()
                    when (parser.name) {
                        "ele", "AltitudeMeters" -> if (inPoint) ele = value.toDoubleOrNull()
                        "time", "Time" -> if (inPoint) time = parseTime(value)
                        "LatitudeDegrees" -> if (inPoint) lat = value.toDoubleOrNull()
                        "LongitudeDegrees" -> if (inPoint) lon = value.toDoubleOrNull()
                        "type" -> if (!inPoint) type = type ?: sportToType(value)
                        "trkpt", "Trackpoint" -> {
                            inPoint = false
                            sawTrackOrRoute = true
                            val la = lat
                            val lo = lon
                            val t = time
                            if (la != null && lo != null) {
                                if (t == null) {
                                    untimed++
                                } else {
                                    val alt = ele?.takeIf { it.isFinite() }
                                    points += TrackPoint(la, lo, alt, t, 0f, maxOf(segment, 0))
                                }
                            }
                        }
                    }
                    text.clear()
                }
            }
            event = parser.next()
        }

        if (points.size < 2) {
            throw ImportException(
                when {
                    untimed > 0 -> "no timestamps (looks like a planned route, not a recorded activity)"
                    sawTrackOrRoute -> "fewer than 2 GPS points"
                    else -> "not a GPX or TCX activity"
                },
            )
        }

        val cleaned = clean(points)
        if (cleaned.size < 2) throw ImportException("fewer than 2 usable GPS points")
        return ParsedTrack(name, type ?: guessType(cleaned), cleaned)
    }

    /** Sorts by time, removes duplicate timestamps and standing-still jitter. */
    private fun clean(points: List<TrackPoint>): List<TrackPoint> {
        val sorted = points.sortedBy { it.time }
        val out = ArrayList<TrackPoint>(sorted.size)
        for (p in sorted) {
            val prev = out.lastOrNull()
            if (prev != null) {
                if (p.time <= prev.time) continue
                if (prev.segment == p.segment && Geo.distanceM(prev, p) < MIN_STEP_M) continue
            }
            out += p
        }
        // Always keep the last point so the end time is right.
        val last = sorted.last()
        if (out.last().time != last.time && last.time > out.last().time) out += last
        return out
    }

    private fun guessType(points: List<TrackPoint>): ActivityType {
        val profile = Stats.profile(points)
        val last = profile.last()
        val speed = if (last.movingMs > 0) last.distM / (last.movingMs / 1000.0) else 0.0
        return when {
            speed >= 4.5 -> ActivityType.RIDE // faster than ~16 km/h
            speed >= 1.9 -> ActivityType.RUN  // faster than ~6.8 km/h
            else -> ActivityType.WALK
        }
    }

    /** Maps GPX <type> / TCX Sport values (including Strava's numeric codes) to our types. */
    private fun sportToType(value: String?): ActivityType? {
        val v = value?.trim()?.lowercase() ?: return null
        return when {
            v == "9" || v.contains("run") -> ActivityType.RUN
            v == "1" || v.contains("bik") || v.contains("cycl") || v.contains("ride") -> ActivityType.RIDE
            v == "10" || v.contains("walk") || v.contains("hik") -> ActivityType.WALK
            else -> null
        }
    }

    private fun parseTime(value: String): Long? {
        if (value.isEmpty()) return null
        return runCatching { OffsetDateTime.parse(value).toInstant().toEpochMilli() }.getOrNull()
            ?: runCatching { Instant.parse(value).toEpochMilli() }.getOrNull()
            ?: runCatching { LocalDateTime.parse(value).toInstant(ZoneOffset.UTC).toEpochMilli() }.getOrNull()
    }

    /** Stops the XML parser from closing the ZIP stream between entries. */
    private class NonClosing(input: InputStream) : FilterInputStream(input) {
        override fun close() = Unit
    }
}
