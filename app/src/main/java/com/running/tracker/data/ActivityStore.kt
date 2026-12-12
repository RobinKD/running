package com.running.tracker.data

import android.content.Context
import com.running.tracker.model.ActivitySummary
import com.running.tracker.model.ActivityType
import com.running.tracker.model.TrackPoint
import com.running.tracker.stats.ElevationGain
import com.running.tracker.stats.Stats
import com.running.tracker.tracking.TrackingSession
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Stores each activity as two JSON files in the app's private storage:
 * `<id>.summary.json` (small, for the history list) and `<id>.points.json` (the full track).
 */
class ActivityStore(context: Context) {

    private val dir = File(context.filesDir, "activities").apply { mkdirs() }
    private val exportDir = File(context.cacheDir, "gpx")

    enum class Format(val extension: String, val mimeType: String) {
        GPX("gpx", "application/gpx+xml"),
        TCX("tcx", "application/vnd.garmin.tcx+xml"),
    }

    private val _changes = MutableStateFlow(0)
    /** Increments whenever activities are added or removed, so lists can reload. */
    val changes: StateFlow<Int> = _changes.asStateFlow()

    fun save(f: TrackingSession.Finished): ActivitySummary {
        val profile = Stats.profile(f.points)
        val gain = ElevationGain().also { g -> f.points.forEach { p -> p.alt?.let { g.add(it) } } }.gainM
        val efforts = Stats.effortDistances(f.type)
            .mapNotNull { d -> Stats.bestEffortMs(profile, d.toDouble())?.let { d to it } }
            .toMap()
        val summary = ActivitySummary(
            id = f.startTime.toString(),
            type = f.type,
            startTime = f.startTime,
            endTime = f.endTime,
            movingTimeMs = profile.lastOrNull()?.movingMs ?: 0L,
            distanceM = profile.lastOrNull()?.distM ?: 0.0,
            elevationGainM = gain,
            bestEfforts = efforts,
        )
        writeAtomic(pointsFile(summary.id), pointsToJson(f.points))
        writeAtomic(summaryFile(summary.id), summaryToJson(summary).toString())
        _changes.value++
        return summary
    }

    fun exists(id: String): Boolean = summaryFile(id).exists()

    /** Saves an imported track. Returns null if an activity with the same start time already exists. */
    fun importTrack(track: ParsedTrack): ActivitySummary? {
        val points = track.points
        val id = points.first().time.toString()
        if (exists(id)) return null
        return save(TrackingSession.Finished(track.type, points.first().time, points.last().time, points))
    }

    fun list(): List<ActivitySummary> =
        dir.listFiles { file -> file.name.endsWith(".summary.json") }
            ?.mapNotNull { runCatching { summaryFromJson(JSONObject(it.readText())) }.getOrNull() }
            ?.sortedByDescending { it.startTime }
            ?: emptyList()

    fun summary(id: String): ActivitySummary? =
        runCatching { summaryFromJson(JSONObject(summaryFile(id).readText())) }.getOrNull()

    fun points(id: String): List<TrackPoint> =
        runCatching { pointsFromJson(pointsFile(id).readText()) }.getOrDefault(emptyList())

    fun delete(id: String) {
        summaryFile(id).delete()
        pointsFile(id).delete()
        _changes.value++
    }

    /** Writes one activity to a file in the cache, ready to share. */
    fun export(summary: ActivitySummary, points: List<TrackPoint>, format: Format): File {
        exportDir.mkdirs()
        val file = File(exportDir, fileName(summary, format))
        file.bufferedWriter().use { w ->
            when (format) {
                Format.GPX -> Gpx.write(summary, points, w)
                Format.TCX -> Tcx.write(summary, points, w)
            }
        }
        return file
    }

    /** Writes every activity as a GPX file into one ZIP. Returns how many were written. */
    fun exportAll(out: OutputStream): Int {
        val used = HashSet<String>()
        var count = 0
        ZipOutputStream(out.buffered()).use { zip ->
            for (s in list()) {
                var name = fileName(s, Format.GPX)
                if (name in used) name = name.removeSuffix(".gpx") + "-${s.id}.gpx"
                used.add(name)
                zip.putNextEntry(ZipEntry(name))
                val w = OutputStreamWriter(zip, Charsets.UTF_8)
                Gpx.write(s, points(s.id), w)
                w.flush() // don't close: that would close the whole ZIP
                zip.closeEntry()
                count++
            }
        }
        return count
    }

    private fun fileName(summary: ActivitySummary, format: Format): String {
        val stamp = DateTimeFormatter.ofPattern("yyyyMMdd-HHmm")
            .format(Instant.ofEpochMilli(summary.startTime).atZone(ZoneId.systemDefault()))
        return "running-${summary.type.label.lowercase()}-$stamp.${format.extension}"
    }

    private fun summaryFile(id: String) = File(dir, "$id.summary.json")
    private fun pointsFile(id: String) = File(dir, "$id.points.json")

    private fun writeAtomic(target: File, text: String) {
        val tmp = File(target.path + ".tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(target)) {
            target.writeText(text)
            tmp.delete()
        }
    }

    private fun summaryToJson(s: ActivitySummary): JSONObject {
        val efforts = JSONObject()
        s.bestEfforts.forEach { (d, ms) -> efforts.put(d.toString(), ms) }
        return JSONObject()
            .put("id", s.id)
            .put("type", s.type.name)
            .put("startTime", s.startTime)
            .put("endTime", s.endTime)
            .put("movingTimeMs", s.movingTimeMs)
            .put("distanceM", s.distanceM)
            .put("elevationGainM", s.elevationGainM)
            .put("bestEfforts", efforts)
    }

    private fun summaryFromJson(o: JSONObject): ActivitySummary {
        val efforts = o.optJSONObject("bestEfforts")?.let { e ->
            e.keys().asSequence().associate { it.toInt() to e.getLong(it) }
        } ?: emptyMap()
        return ActivitySummary(
            id = o.getString("id"),
            type = ActivityType.valueOf(o.getString("type")),
            startTime = o.getLong("startTime"),
            endTime = o.getLong("endTime"),
            movingTimeMs = o.getLong("movingTimeMs"),
            distanceM = o.getDouble("distanceM"),
            elevationGainM = o.getDouble("elevationGainM"),
            bestEfforts = efforts,
        )
    }

    // Compact format: [[lat, lon, alt|null, time, accuracy, segment], ...]
    private fun pointsToJson(points: List<TrackPoint>): String {
        val sb = StringBuilder(points.size * 72 + 2)
        sb.append('[')
        points.forEachIndexed { i, p ->
            if (i > 0) sb.append(',')
            sb.append('[').append(p.lat).append(',').append(p.lon).append(',')
                .append(p.alt?.takeIf { it.isFinite() }?.toString() ?: "null").append(',')
                .append(p.time).append(',').append(p.accuracy).append(',')
                .append(p.segment).append(']')
        }
        sb.append(']')
        return sb.toString()
    }

    private fun pointsFromJson(text: String): List<TrackPoint> {
        val arr = JSONArray(text)
        return List(arr.length()) { i ->
            val a = arr.getJSONArray(i)
            TrackPoint(
                lat = a.getDouble(0),
                lon = a.getDouble(1),
                alt = if (a.isNull(2)) null else a.getDouble(2),
                time = a.getLong(3),
                accuracy = a.getDouble(4).toFloat(),
                segment = a.getInt(5),
            )
        }
    }
}
