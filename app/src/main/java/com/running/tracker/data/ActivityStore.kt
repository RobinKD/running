package com.running.tracker.data

import android.content.Context
import com.running.tracker.model.ActivitySummary
import com.running.tracker.model.ActivityType
import com.running.tracker.model.TrackPoint
import com.running.tracker.stats.Analysis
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
        val summary = analyze(f.startTime.toString(), f.type, f.startTime, f.endTime, f.points)
        writeAtomic(pointsFile(summary.id), pointsToJson(f.points))
        writeAtomic(summaryFile(summary.id), summaryToJson(summary).toString())
        _changes.value++
        return summary
    }

    fun exists(id: String): Boolean = summaryFile(id).exists()

    /** Computes every stored statistic of an activity from its track. */
    private fun analyze(
        id: String,
        type: ActivityType,
        startTime: Long,
        endTime: Long,
        points: List<TrackPoint>,
    ): ActivitySummary {
        val profile = Stats.profile(points)
        val elevation = ElevationGain().also { g -> points.forEach { p -> p.alt?.let { g.add(it) } } }
        val efforts = Stats.effortDistances(type)
            .mapNotNull { d -> Stats.bestEffortMs(profile, d.toDouble())?.let { d to it } }
            .toMap()
        val steps = points.lastOrNull { it.steps != null }?.steps
        return ActivitySummary(
            id = id,
            type = type,
            startTime = startTime,
            endTime = endTime,
            movingTimeMs = profile.lastOrNull()?.movingMs ?: 0L,
            distanceM = profile.lastOrNull()?.distM ?: 0.0,
            elevationGainM = elevation.gainM,
            bestEfforts = efforts,
            steps = steps?.takeIf { it > 0 },
            normSpeedMps = Analysis.normalizedSpeed(profile, gradeAdjusted = type != ActivityType.RIDE) ?: 0.0,
            elevationLossM = elevation.lossM,
            maxSpeedMps = Analysis.maxSpeed(profile),
        )
    }

    /**
     * Fills in statistics added in newer versions (training load, elevation loss, max speed)
     * for activities saved before them. Returns how many were updated.
     */
    fun backfill(): Int {
        var n = 0
        for (s in list()) {
            if (s.normSpeedMps != null) continue
            runCatching {
                val updated = analyze(s.id, s.type, s.startTime, s.endTime, points(s.id))
                    .copy(movingTimeMs = s.movingTimeMs, distanceM = s.distanceM)
                writeAtomic(summaryFile(s.id), summaryToJson(updated).toString())
                n++
            }
        }
        if (n > 0) _changes.value++
        return n
    }

    /** Saves an imported track. Returns null if an activity with the same start time already exists. */
    fun importTrack(track: ParsedTrack): ActivitySummary? {
        val points = track.points
        val id = points.first().time.toString()
        if (exists(id)) return null
        return save(TrackingSession.Finished(track.type, points.first().time, points.last().time, points))
    }

    /**
     * Saves an activity that has totals but no GPS track (imported from Health Connect without a
     * route). Returns null if an activity with the same start time already exists.
     */
    fun saveStatsOnly(summary: ActivitySummary): ActivitySummary? {
        if (exists(summary.id)) return null
        writeAtomic(pointsFile(summary.id), "[]")
        writeAtomic(summaryFile(summary.id), summaryToJson(summary).toString())
        _changes.value++
        return summary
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
                // Activities without a GPS track (Health Connect totals only) can't be written as GPX.
                val pts = points(s.id)
                if (pts.size < 2) continue
                var name = fileName(s, Format.GPX)
                if (name in used) name = name.removeSuffix(".gpx") + "-${s.id}.gpx"
                used.add(name)
                zip.putNextEntry(ZipEntry(name))
                val w = OutputStreamWriter(zip, Charsets.UTF_8)
                Gpx.write(s, pts, w)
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

    internal fun summaryToJson(s: ActivitySummary): JSONObject {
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
            .apply {
                s.steps?.let { put("steps", it) }
                s.normSpeedMps?.let { put("normSpeedMps", it) }
                s.elevationLossM?.let { put("elevationLossM", it) }
                s.maxSpeedMps?.let { put("maxSpeedMps", it) }
            }
    }

    internal fun summaryFromJson(o: JSONObject): ActivitySummary {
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
            steps = if (o.has("steps")) o.getInt("steps") else null,
            normSpeedMps = if (o.has("normSpeedMps")) o.getDouble("normSpeedMps") else null,
            elevationLossM = if (o.has("elevationLossM")) o.getDouble("elevationLossM") else null,
            maxSpeedMps = if (o.has("maxSpeedMps")) o.getDouble("maxSpeedMps") else null,
        )
    }

    // Compact format: [[lat, lon, alt|null, time, accuracy, segment, dist|null, steps|null], ...]
    private fun pointsToJson(points: List<TrackPoint>): String {
        val sb = StringBuilder(points.size * 72 + 2)
        sb.append('[')
        points.forEachIndexed { i, p ->
            if (i > 0) sb.append(',')
            sb.append('[').append(p.lat).append(',').append(p.lon).append(',')
                .append(p.alt?.takeIf { it.isFinite() }?.toString() ?: "null").append(',')
                .append(p.time).append(',').append(p.accuracy).append(',')
                .append(p.segment).append(',')
                .append(p.dist?.takeIf { it.isFinite() }?.let { String.format(java.util.Locale.US, "%.2f", it) } ?: "null").append(',')
                .append(p.steps?.toString() ?: "null").append(']')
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
                dist = if (a.length() > 6 && !a.isNull(6)) a.getDouble(6) else null,
                steps = if (a.length() > 7 && !a.isNull(7)) a.getInt(7) else null,
            )
        }
    }
}
