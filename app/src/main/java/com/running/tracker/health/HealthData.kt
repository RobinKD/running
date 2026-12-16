package com.running.tracker.health

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.DistanceRecord
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.HeartRateVariabilityRmssdRecord
import androidx.health.connect.client.records.RestingHeartRateRecord
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.records.TotalCaloriesBurnedRecord
import androidx.health.connect.client.records.WeightRecord
import androidx.health.connect.client.records.metadata.Device
import androidx.health.connect.client.records.metadata.Metadata
import androidx.health.connect.client.request.AggregateRequest
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import androidx.health.connect.client.units.Energy
import androidx.health.connect.client.units.Length
import com.running.tracker.log.AppLog
import com.running.tracker.model.ActivitySummary
import com.running.tracker.model.ActivityType
import com.running.tracker.settings.AppSettings
import java.time.Duration
import java.time.Instant
import java.time.ZoneId

/**
 * Reads health data written by watches and other apps (heart rate, resting heart rate, weight,
 * sleep, HRV) and saves Running's activities into Health Connect. Every part is optional and
 * switched on in Settings → Health Connect.
 */
object HealthData {
    private const val TAG = "Health"
    private const val PROVIDER = "com.google.android.apps.healthdata"

    enum class Availability { AVAILABLE, NEEDS_INSTALL_OR_UPDATE, UNAVAILABLE }

    fun availability(context: Context): Availability = when (HealthConnectClient.getSdkStatus(context, PROVIDER)) {
        HealthConnectClient.SDK_AVAILABLE -> Availability.AVAILABLE
        HealthConnectClient.SDK_UNAVAILABLE_PROVIDER_UPDATE_REQUIRED -> Availability.NEEDS_INSTALL_OR_UPDATE
        else -> Availability.UNAVAILABLE
    }

    /** Opens the Play Store page of Health Connect (needed on Android 13 and older). */
    fun installIntent(): Intent = Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$PROVIDER&url=healthconnect%3A%2F%2Fonboarding"))

    private fun client(context: Context): HealthConnectClient? =
        if (availability(context) == Availability.AVAILABLE) HealthConnectClient.getOrCreate(context) else null

    // ---------------------------------------------------------------- permissions

    val HEART_RATE = setOf(HealthPermission.getReadPermission(HeartRateRecord::class))
    val RESTING = setOf(HealthPermission.getReadPermission(RestingHeartRateRecord::class))
    val WEIGHT = setOf(HealthPermission.getReadPermission(WeightRecord::class))
    val RECOVERY = setOf(
        HealthPermission.getReadPermission(SleepSessionRecord::class),
        HealthPermission.getReadPermission(HeartRateVariabilityRmssdRecord::class),
    )
    val WRITE = setOf(
        HealthPermission.getWritePermission(ExerciseSessionRecord::class),
        HealthPermission.getWritePermission(DistanceRecord::class),
        HealthPermission.getWritePermission(StepsRecord::class),
        HealthPermission.getWritePermission(TotalCaloriesBurnedRecord::class),
    )

    /** Permissions needed by the parts switched on in [s]. */
    fun permissionsFor(s: AppSettings): Set<String> = buildSet {
        if (s.hcHeartRate) addAll(HEART_RATE)
        if (s.hcResting) addAll(RESTING)
        if (s.hcWeight) addAll(WEIGHT)
        if (s.hcRecovery) addAll(RECOVERY)
        if (s.hcWrite) addAll(WRITE)
    }

    suspend fun granted(context: Context): Set<String> =
        runCatching { client(context)?.permissionController?.getGrantedPermissions() }.getOrNull() ?: emptySet()

    // ---------------------------------------------------------------- reading

    /** Heart-rate samples (epoch ms, bpm) between [startMs] and [endMs], from any watch or app. */
    suspend fun heartRate(context: Context, startMs: Long, endMs: Long): List<Pair<Long, Int>> {
        val c = client(context) ?: return emptyList()
        return try {
            val out = ArrayList<Pair<Long, Int>>()
            var token: String? = null
            do {
                val response = c.readRecords(
                    ReadRecordsRequest(
                        HeartRateRecord::class,
                        TimeRangeFilter.between(Instant.ofEpochMilli(startMs), Instant.ofEpochMilli(endMs)),
                        pageToken = token,
                    ),
                )
                response.records.forEach { r ->
                    r.samples.forEach { out += it.time.toEpochMilli() to it.beatsPerMinute.toInt() }
                }
                token = response.pageToken
            } while (token != null)
            out.filter { it.first in startMs..endMs }.sortedBy { it.first }
        } catch (e: Exception) {
            AppLog.w(TAG, "Couldn't read heart rate: ${e.message}")
            emptyList()
        }
    }

    /** Highest heart rate recorded in the last 6 months (used as max heart rate for zones). */
    suspend fun maxHeartRate(context: Context): Int? {
        val c = client(context) ?: return null
        return try {
            val now = Instant.now()
            val result = c.aggregate(
                AggregateRequest(setOf(HeartRateRecord.BPM_MAX), TimeRangeFilter.between(now.minus(Duration.ofDays(182)), now)),
            )
            result[HeartRateRecord.BPM_MAX]?.toInt()
        } catch (e: Exception) {
            AppLog.w(TAG, "Couldn't read max heart rate: ${e.message}")
            null
        }
    }

    /** Resting heart rate readings (epoch ms, bpm) of the last [days] days. */
    suspend fun restingHeartRate(context: Context, days: Long): List<Pair<Long, Int>> {
        val c = client(context) ?: return emptyList()
        return try {
            val now = Instant.now()
            c.readRecords(ReadRecordsRequest(RestingHeartRateRecord::class, TimeRangeFilter.between(now.minus(Duration.ofDays(days)), now)))
                .records.map { it.time.toEpochMilli() to it.beatsPerMinute.toInt() }.sortedBy { it.first }
        } catch (e: Exception) {
            AppLog.w(TAG, "Couldn't read resting heart rate: ${e.message}")
            emptyList()
        }
    }

    /** Latest body weight (kg) recorded before [atMs], within a year. */
    suspend fun weightKg(context: Context, atMs: Long): Double? {
        val c = client(context) ?: return null
        return try {
            val at = Instant.ofEpochMilli(atMs)
            c.readRecords(ReadRecordsRequest(WeightRecord::class, TimeRangeFilter.between(at.minus(Duration.ofDays(365)), at)))
                .records.maxByOrNull { it.time }?.weight?.inKilograms
        } catch (e: Exception) {
            AppLog.w(TAG, "Couldn't read weight: ${e.message}")
            null
        }
    }

    class Recovery(
        val lastSleep: Duration?,
        val averageSleep: Duration?,
        val lastHrvMs: Double?,
        val averageHrvMs: Double?,
        val lastRestingHr: Int?,
        val averageRestingHr: Int?,
    )

    /** Last night vs. the previous 2 weeks: sleep, HRV and resting heart rate. */
    suspend fun recovery(context: Context, withResting: Boolean): Recovery? {
        val c = client(context) ?: return null
        return try {
            val now = Instant.now()
            val range = TimeRangeFilter.between(now.minus(Duration.ofDays(15)), now)
            val zone = ZoneId.systemDefault()
            // Sleep per night (by wake-up date).
            val nights = c.readRecords(ReadRecordsRequest(SleepSessionRecord::class, range)).records
                .groupBy { it.endTime.atZone(zone).toLocalDate() }
                .mapValues { (_, l) -> l.fold(Duration.ZERO) { acc, r -> acc + Duration.between(r.startTime, r.endTime) } }
                .toSortedMap()
            val hrv = c.readRecords(ReadRecordsRequest(HeartRateVariabilityRmssdRecord::class, range)).records
                .sortedBy { it.time }.map { it.heartRateVariabilityMillis }
            val resting = if (withResting) restingHeartRate(context, 15).map { it.second } else emptyList()
            Recovery(
                lastSleep = nights.values.lastOrNull(),
                averageSleep = nights.values.toList().dropLast(1).takeIf { it.isNotEmpty() }
                    ?.let { l -> Duration.ofSeconds(l.sumOf { it.seconds } / l.size) },
                lastHrvMs = hrv.lastOrNull(),
                averageHrvMs = hrv.dropLast(1).takeIf { it.isNotEmpty() }?.average(),
                lastRestingHr = resting.lastOrNull(),
                averageRestingHr = resting.dropLast(1).takeIf { it.isNotEmpty() }?.average()?.toInt(),
            )
        } catch (e: Exception) {
            AppLog.w(TAG, "Couldn't read recovery data: ${e.message}")
            null
        }
    }

    // ---------------------------------------------------------------- writing

    /**
     * Saves an activity as an exercise session with its distance, steps and calories.
     * Uses a stable ID per activity, so saving it again updates it instead of duplicating.
     */
    suspend fun writeActivity(context: Context, a: ActivitySummary, kcal: Double?): Boolean {
        val c = client(context) ?: return false
        return try {
            val zone = ZoneId.systemDefault()
            val start = Instant.ofEpochMilli(a.startTime)
            val end = Instant.ofEpochMilli(maxOf(a.endTime, a.startTime + 1000))
            val offStart = zone.rules.getOffset(start)
            val offEnd = zone.rules.getOffset(end)
            val device = Device(type = Device.TYPE_PHONE)
            fun meta(kind: String) = Metadata.activelyRecorded(
                clientRecordId = "running-${a.id}-$kind",
                clientRecordVersion = 1L,
                device = device,
            )
            val type = when (a.type) {
                ActivityType.RUN -> ExerciseSessionRecord.EXERCISE_TYPE_RUNNING
                ActivityType.RIDE -> ExerciseSessionRecord.EXERCISE_TYPE_BIKING
                ActivityType.WALK -> ExerciseSessionRecord.EXERCISE_TYPE_WALKING
            }
            val records = buildList {
                add(
                    ExerciseSessionRecord(
                        startTime = start, startZoneOffset = offStart, endTime = end, endZoneOffset = offEnd,
                        metadata = meta("session"), exerciseType = type, title = a.type.label,
                    ),
                )
                if (a.distanceM > 0) {
                    add(
                        DistanceRecord(
                            startTime = start, startZoneOffset = offStart, endTime = end, endZoneOffset = offEnd,
                            distance = Length.meters(a.distanceM), metadata = meta("distance"),
                        ),
                    )
                }
                a.steps?.takeIf { it > 0 }?.let {
                    add(
                        StepsRecord(
                            startTime = start, startZoneOffset = offStart, endTime = end, endZoneOffset = offEnd,
                            count = it.toLong(), metadata = meta("steps"),
                        ),
                    )
                }
                kcal?.takeIf { it > 0 }?.let {
                    add(
                        TotalCaloriesBurnedRecord(
                            startTime = start, startZoneOffset = offStart, endTime = end, endZoneOffset = offEnd,
                            energy = Energy.kilocalories(it), metadata = meta("calories"),
                        ),
                    )
                }
            }
            c.insertRecords(records)
            AppLog.i(TAG, "Saved activity ${a.id} to Health Connect")
            true
        } catch (e: Exception) {
            AppLog.w(TAG, "Couldn't save activity to Health Connect: ${e.message}")
            false
        }
    }

    // ---------------------------------------------------------------- derived

    /**
     * Calorie estimate (kcal). Running ≈ 1.0 kcal per kg per km, walking ≈ 0.6;
     * cycling from typical MET values by speed.
     */
    fun calories(a: ActivitySummary, weightKg: Double): Double {
        val km = a.distanceM / 1000.0
        val hours = a.movingTimeMs / 3_600_000.0
        return when (a.type) {
            ActivityType.RUN -> 1.0 * weightKg * km
            ActivityType.WALK -> 0.6 * weightKg * km
            ActivityType.RIDE -> {
                val kmh = if (hours > 0) km / hours else 0.0
                val met = when {
                    kmh < 16 -> 4.0
                    kmh < 19 -> 6.0
                    kmh < 22 -> 8.0
                    kmh < 25 -> 10.0
                    else -> 12.0
                }
                met * weightKg * hours
            }
        }
    }

    /**
     * Heart-rate zone (1–5) of [bpm]. With a resting heart rate, zones use your heart-rate
     * reserve (Karvonen); otherwise percentages of max heart rate.
     */
    fun zone(bpm: Int, maxHr: Int, restingHr: Int?): Int {
        val f = if (restingHr != null && maxHr > restingHr) (bpm - restingHr).toDouble() / (maxHr - restingHr) else bpm.toDouble() / maxHr
        val bounds = if (restingHr != null) listOf(0.5, 0.6, 0.7, 0.8) else listOf(0.6, 0.7, 0.8, 0.9)
        return 1 + bounds.count { f >= it }
    }

    val zoneNames = listOf("Z1 Recovery", "Z2 Endurance", "Z3 Tempo", "Z4 Threshold", "Z5 Maximum")
}
