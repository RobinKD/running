package com.running.tracker.health

import android.content.Context
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.DistanceRecord
import androidx.health.connect.client.records.ElevationGainedRecord
import androidx.health.connect.client.records.ExerciseRouteResult
import androidx.health.connect.client.records.ExerciseSegment
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.request.AggregateRequest
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import com.running.tracker.data.ActivityStore
import com.running.tracker.data.ImportResult
import com.running.tracker.data.ParsedTrack
import com.running.tracker.data.TrackImport
import com.running.tracker.log.AppLog
import com.running.tracker.model.ActivitySummary
import com.running.tracker.model.ActivityType
import com.running.tracker.model.TrackPoint
import java.time.Duration
import java.time.Instant

/**
 * Imports workouts that other apps (Samsung Health, Fitbit, Garmin Connect…) saved in Health Connect.
 * Workouts with a GPS route become normal activities (map, splits, charts); the others keep the
 * totals the other app recorded (distance, time, steps, elevation).
 */
object HealthImport {
    private const val TAG = "HealthImport"
    const val READ_ROUTES = "android.permission.health.READ_EXERCISE_ROUTES"
    const val READ_HISTORY = "android.permission.health.READ_HEALTH_DATA_HISTORY"

    val EXERCISE = HealthPermission.getReadPermission(ExerciseSessionRecord::class)

    /** Everything the import asks for. Only [EXERCISE] is required; the rest add detail. */
    val PERMISSIONS = setOf(
        EXERCISE,
        HealthPermission.getReadPermission(DistanceRecord::class),
        HealthPermission.getReadPermission(StepsRecord::class),
        HealthPermission.getReadPermission(ElevationGainedRecord::class),
        READ_ROUTES,
        READ_HISTORY,
    )

    enum class RouteStatus { ROUTE, NO_ROUTE, NOT_ALLOWED }

    class Candidate(
        val key: String,
        val type: ActivityType,
        val startMs: Long,
        val endMs: Long,
        val movingMs: Long,
        val distanceM: Double?,
        val steps: Int?,
        val elevationGainM: Double?,
        val route: List<TrackPoint>,
        val routeStatus: RouteStatus,
        val source: String,
        val title: String?,
        /** Overlaps an activity you already have (recorded or imported before). */
        val alreadyHave: Boolean,
    )

    class Found(
        val candidates: List<Candidate>,
        /** Workouts of other kinds (swimming, gym…) that Running doesn't track. */
        val otherKinds: Int,
        val routesAllowed: Boolean,
        val historyAllowed: Boolean,
    )

    private fun typeOf(exerciseType: Int): ActivityType? = when (exerciseType) {
        ExerciseSessionRecord.EXERCISE_TYPE_RUNNING,
        ExerciseSessionRecord.EXERCISE_TYPE_RUNNING_TREADMILL,
        -> ActivityType.RUN
        ExerciseSessionRecord.EXERCISE_TYPE_BIKING,
        ExerciseSessionRecord.EXERCISE_TYPE_BIKING_STATIONARY,
        -> ActivityType.RIDE
        ExerciseSessionRecord.EXERCISE_TYPE_WALKING,
        ExerciseSessionRecord.EXERCISE_TYPE_HIKING,
        -> ActivityType.WALK
        else -> null
    }

    /** Lists the running, cycling and walking workouts in Health Connect, newest first. Call while the app is open. */
    suspend fun find(context: Context, store: ActivityStore, days: Long = 3650): Found? {
        if (HealthData.availability(context) != HealthData.Availability.AVAILABLE) return null
        val client = HealthConnectClient.getOrCreate(context)
        val granted = client.permissionController.getGrantedPermissions()
        if (EXERCISE !in granted) return null
        val routesAllowed = READ_ROUTES in granted

        val end = Instant.now()
        val sessions = ArrayList<ExerciseSessionRecord>()
        var token: String? = null
        do {
            val response = client.readRecords(
                ReadRecordsRequest(
                    ExerciseSessionRecord::class,
                    TimeRangeFilter.between(end.minus(Duration.ofDays(days)), end),
                    ascendingOrder = false,
                    pageToken = token,
                ),
            )
            sessions += response.records
            token = response.pageToken
        } while (token != null && sessions.size < 2000)

        val existing = store.list()
        var otherKinds = 0
        val out = ArrayList<Candidate>()
        for (s in sessions) {
            // Running's own activities saved to Health Connect are already here.
            if (s.metadata.dataOrigin.packageName == context.packageName) continue
            val type = typeOf(s.exerciseType)
            if (type == null) { otherKinds++; continue }
            val startMs = s.startTime.toEpochMilli()
            val endMs = s.endTime.toEpochMilli()

            val route = when (val r = s.exerciseRouteResult) {
                is ExerciseRouteResult.Data -> r.exerciseRoute.route.map { l ->
                    TrackPoint(
                        lat = l.latitude,
                        lon = l.longitude,
                        alt = l.altitude?.inMeters,
                        time = l.time.toEpochMilli(),
                        accuracy = (l.horizontalAccuracy?.inMeters ?: 5.0).toFloat(),
                        segment = 0,
                    )
                }
                else -> emptyList()
            }
            val routeStatus = when {
                route.size >= 2 -> RouteStatus.ROUTE
                s.exerciseRouteResult is ExerciseRouteResult.ConsentRequired -> RouteStatus.NOT_ALLOWED
                else -> RouteStatus.NO_ROUTE
            }

            // Totals the other app recorded during the workout, from that app only (no double counting).
            var distance: Double? = null
            var steps: Int? = null
            var gain: Double? = null
            runCatching {
                val agg = client.aggregate(
                    AggregateRequest(
                        metrics = setOf(
                            DistanceRecord.DISTANCE_TOTAL,
                            StepsRecord.COUNT_TOTAL,
                            ElevationGainedRecord.ELEVATION_GAINED_TOTAL,
                        ),
                        timeRangeFilter = TimeRangeFilter.between(s.startTime, s.endTime),
                        dataOriginFilter = setOf(s.metadata.dataOrigin),
                    ),
                )
                distance = agg[DistanceRecord.DISTANCE_TOTAL]?.inMeters
                steps = agg[StepsRecord.COUNT_TOTAL]?.toInt()
                gain = agg[ElevationGainedRecord.ELEVATION_GAINED_TOTAL]?.inMeters
            }.onFailure { AppLog.w(TAG, "No totals for a workout: ${it.message}") }

            val pausedMs = s.segments
                .filter { it.segmentType == ExerciseSegment.EXERCISE_SEGMENT_TYPE_PAUSE || it.segmentType == ExerciseSegment.EXERCISE_SEGMENT_TYPE_REST }
                .sumOf { Duration.between(it.startTime, it.endTime).toMillis() }

            // Already have it if an existing activity covers most of the same time.
            val alreadyHave = existing.any { a ->
                val overlap = minOf(a.endTime, endMs) - maxOf(a.startTime, startMs)
                overlap > 0.5 * minOf(a.endTime - a.startTime, endMs - startMs).coerceAtLeast(1)
            }

            out += Candidate(
                key = s.metadata.id,
                type = type,
                startMs = startMs,
                endMs = endMs,
                movingMs = (endMs - startMs - pausedMs).coerceAtLeast(0),
                distanceM = distance,
                steps = steps?.takeIf { it > 0 },
                elevationGainM = gain,
                route = route,
                routeStatus = routeStatus,
                source = appName(context, s.metadata.dataOrigin.packageName),
                title = s.title,
                alreadyHave = alreadyHave,
            )
        }
        AppLog.i(TAG, "Found ${out.size} workouts in Health Connect ($otherKinds of other kinds)")
        return Found(out, otherKinds, routesAllowed, READ_HISTORY in granted)
    }

    /** Saves the chosen workouts. Blocking: call from a background thread. */
    fun import(store: ActivityStore, chosen: List<Candidate>): ImportResult {
        val imported = ArrayList<ActivitySummary>()
        val failures = ArrayList<String>()
        var duplicates = 0
        for (c in chosen) {
            try {
                val saved = if (c.route.size >= 2) {
                    store.importTrack(ParsedTrack(c.source, c.type, TrackImport.prepare(c.route)))
                } else {
                    store.saveStatsOnly(
                        ActivitySummary(
                            id = c.startMs.toString(),
                            type = c.type,
                            startTime = c.startMs,
                            endTime = c.endMs,
                            movingTimeMs = c.movingMs,
                            distanceM = c.distanceM ?: 0.0,
                            elevationGainM = c.elevationGainM ?: 0.0,
                            bestEfforts = emptyMap(),
                            steps = c.steps,
                            // Without a track, the average speed stands in for training load.
                            normSpeedMps = if (c.movingMs > 0) (c.distanceM ?: 0.0) / (c.movingMs / 1000.0) else 0.0,
                        ),
                    )
                }
                if (saved == null) duplicates++ else imported += saved
            } catch (e: Exception) {
                failures += "${c.type.label} from ${c.source}: ${e.message ?: e.javaClass.simpleName}"
                AppLog.w(TAG, "Couldn't import a workout", e)
            }
        }
        AppLog.i(TAG, "Imported ${imported.size} from Health Connect, $duplicates already present, ${failures.size} failed")
        return ImportResult(imported, duplicates, failures)
    }

    @Suppress("DEPRECATION")
    private fun appName(context: Context, pkg: String): String = runCatching {
        val pm = context.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    }.getOrNull() ?: KNOWN_APPS[pkg] ?: pkg

    private val KNOWN_APPS = mapOf(
        "com.sec.android.app.shealth" to "Samsung Health",
        "com.fitbit.FitbitMobile" to "Fitbit",
        "com.google.android.apps.fitness" to "Google Fit",
        "com.garmin.android.apps.connectmobile" to "Garmin Connect",
        "com.huawei.health" to "Huawei Health",
        "com.mi.health" to "Mi Fitness",
        "com.xiaomi.wearable" to "Mi Fitness",
        "com.strava" to "Strava",
        "com.withings.wiscale2" to "Withings",
        "com.polar.polarflow" to "Polar Flow",
        "com.suunto.android" to "Suunto",
        "com.coros.coros" to "COROS",
        "com.zeppos.app" to "Zepp",
        "com.oneplus.health.international" to "OHealth",
        "de.dennisguse.opentracks" to "OpenTracks",
    )
}
