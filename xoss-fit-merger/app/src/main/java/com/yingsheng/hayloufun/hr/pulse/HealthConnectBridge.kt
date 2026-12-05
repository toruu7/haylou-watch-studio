package com.yingsheng.hayloufun.hr.pulse

import android.content.Context
import android.content.Intent
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.PermissionController
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.HeartRateVariabilityRmssdRecord
import androidx.health.connect.client.records.OxygenSaturationRecord
import androidx.health.connect.client.records.RespiratoryRateRecord
import androidx.health.connect.client.records.RestingHeartRateRecord
import androidx.health.connect.client.records.SkinTemperatureRecord
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.records.metadata.Metadata
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Bidirectional Android Health Connect bridge:
 * 1. Reads up to 180 days of Watch 4S / wearable biometrics (HR, Sleep, RHR, HRV, SpO2, Steps,
 *    Exercise, optional Respiratory Rate & Skin Temp) into compact daily rollups in PulseStore.
 * 2. Writes merged XOSS G+ Gen2 + Watch 4S cycling workouts back to Health Connect (deduplicated).
 */
object HealthConnectBridge {

    val READ_PERMISSIONS: Set<String> = setOf(
        HealthPermission.getReadPermission(HeartRateRecord::class),
        HealthPermission.getReadPermission(RestingHeartRateRecord::class),
        HealthPermission.getReadPermission(HeartRateVariabilityRmssdRecord::class),
        HealthPermission.getReadPermission(SleepSessionRecord::class),
        HealthPermission.getReadPermission(StepsRecord::class),
        HealthPermission.getReadPermission(OxygenSaturationRecord::class),
        HealthPermission.getReadPermission(ExerciseSessionRecord::class),
        HealthPermission.getReadPermission(RespiratoryRateRecord::class),
        HealthPermission.getReadPermission(SkinTemperatureRecord::class)
    )

    val WRITE_PERMISSIONS: Set<String> = setOf(
        HealthPermission.getWritePermission(ExerciseSessionRecord::class),
        HealthPermission.getWritePermission(HeartRateRecord::class)
    )

    val ALL_PERMISSIONS: Set<String> = READ_PERMISSIONS + WRITE_PERMISSIONS

    fun isAvailable(context: Context): Boolean {
        return HealthConnectClient.getSdkStatus(context) == HealthConnectClient.SDK_AVAILABLE
    }

    fun requestPermissions(activity: android.app.Activity, requestCode: Int) {
        if (android.os.Build.VERSION.SDK_INT >= 34) {
            // On Android 14+, Health Connect permissions are native runtime permissions.
            activity.requestPermissions(ALL_PERMISSIONS.toTypedArray(), requestCode)
            return
        }
        try {
            val contract = PermissionController.createRequestPermissionResultContract()
            activity.startActivityForResult(contract.createIntent(activity, ALL_PERMISSIONS), requestCode)
        } catch (_: Exception) {
            try {
                activity.startActivity(Intent("android.health.connect.action.HEALTH_HOME_SETTINGS"))
            } catch (_: Exception) {
            }
        }
    }

    suspend fun hasCoreReadPermissions(context: Context): Boolean {
        if (!isAvailable(context)) return false
        val client = HealthConnectClient.getOrCreate(context)
        val granted = client.permissionController.getGrantedPermissions()
        return granted.contains(HealthPermission.getReadPermission(HeartRateRecord::class)) ||
            granted.contains(HealthPermission.getReadPermission(SleepSessionRecord::class))
    }

    data class SyncResult(
        val ok: Boolean,
        val daysSynced: Int,
        val message: String
    )

    /**
     * Pulls recent biometric history from Health Connect and rolls up per local calendar day.
     */
    suspend fun syncFromHealthConnect(
        context: Context,
        store: PulseStore,
        daysBack: Int = 35
    ): SyncResult {
        if (!isAvailable(context)) {
            val msg = "Health Connect not installed on device"
            store.setSyncStatus(msg)
            return SyncResult(false, 0, msg)
        }
        val client = HealthConnectClient.getOrCreate(context)
        val granted = client.permissionController.getGrantedPermissions()
        if (granted.intersect(READ_PERMISSIONS).isEmpty()) {
            val msg = "Tap Connect Health Connect to grant access"
            store.setSyncStatus(msg)
            return SyncResult(false, 0, msg)
        }

        val zone = ZoneId.systemDefault()
        val end = Instant.now()
        val start = LocalDate.now(zone).minusDays(daysBack.toLong()).atStartOfDay(zone).toInstant()
        val range = TimeRangeFilter.between(start, end)
        val fmt = DateTimeFormatter.ISO_LOCAL_DATE

        // Per-day mutable accumulators
        val hrByDay = LinkedHashMap<String, MutableList<Pair<Instant, Int>>>()
        val sleepByDay = LinkedHashMap<String, MutableList<SleepSessionRecord>>()
        val rhrByDay = LinkedHashMap<String, MutableList<Double>>()
        val hrvByDay = LinkedHashMap<String, MutableList<Double>>()
        val spo2ByDay = LinkedHashMap<String, MutableList<Double>>()
        val stepsByDay = LinkedHashMap<String, Int>()
        val workoutMinByDay = LinkedHashMap<String, Int>()
        val workoutCntByDay = LinkedHashMap<String, Int>()
        val respByDay = LinkedHashMap<String, MutableList<Double>>()
        val skinByDay = LinkedHashMap<String, MutableList<Double>>()

        fun dayKey(inst: Instant): String = inst.atZone(zone).toLocalDate().format(fmt)

        suspend fun <T : androidx.health.connect.client.records.Record> readAll(
            cls: kotlin.reflect.KClass<T>
        ): List<T> {
            val all = ArrayList<T>()
            var token: String? = null
            var pages = 0
            do {
                val res = client.readRecords(
                    ReadRecordsRequest(cls, timeRangeFilter = range, pageToken = token)
                )
                all.addAll(res.records)
                token = res.pageToken
                pages++
            } while (token != null && pages < 40)
            return all
        }

        // 1. Heart Rate
        if (granted.contains(HealthPermission.getReadPermission(HeartRateRecord::class))) {
            runCatching {
                for (rec in readAll(HeartRateRecord::class)) {
                    for (s in rec.samples) {
                        val bpm = s.beatsPerMinute.toInt()
                        if (bpm in 35..220) {
                            hrByDay.getOrPut(dayKey(s.time)) { ArrayList() }.add(s.time to bpm)
                        }
                    }
                }
            }
        }

        // 2. Sleep
        if (granted.contains(HealthPermission.getReadPermission(SleepSessionRecord::class))) {
            runCatching {
                for (rec in readAll(SleepSessionRecord::class)) {
                    // Attribute sleep session to wake-up calendar day
                    sleepByDay.getOrPut(dayKey(rec.endTime)) { ArrayList() }.add(rec)
                }
            }
        }

        // 3. Resting Heart Rate
        if (granted.contains(HealthPermission.getReadPermission(RestingHeartRateRecord::class))) {
            runCatching {
                for (rec in readAll(RestingHeartRateRecord::class)) {
                    rhrByDay.getOrPut(dayKey(rec.time)) { ArrayList() }.add(rec.beatsPerMinute.toDouble())
                }
            }
        }

        // 4. HRV RMSSD
        if (granted.contains(HealthPermission.getReadPermission(HeartRateVariabilityRmssdRecord::class))) {
            runCatching {
                for (rec in readAll(HeartRateVariabilityRmssdRecord::class)) {
                    hrvByDay.getOrPut(dayKey(rec.time)) { ArrayList() }.add(rec.heartRateVariabilityMillis)
                }
            }
        }

        // 5. SpO2
        if (granted.contains(HealthPermission.getReadPermission(OxygenSaturationRecord::class))) {
            runCatching {
                for (rec in readAll(OxygenSaturationRecord::class)) {
                    val pct = rec.percentage.value
                    if (pct in 70.0..100.0) {
                        spo2ByDay.getOrPut(dayKey(rec.time)) { ArrayList() }.add(pct)
                    }
                }
            }
        }

        // 6. Steps
        if (granted.contains(HealthPermission.getReadPermission(StepsRecord::class))) {
            runCatching {
                for (rec in readAll(StepsRecord::class)) {
                    val k = dayKey(rec.endTime)
                    stepsByDay[k] = (stepsByDay[k] ?: 0) + rec.count.toInt()
                }
            }
        }

        // 7. Exercise Sessions
        if (granted.contains(HealthPermission.getReadPermission(ExerciseSessionRecord::class))) {
            runCatching {
                for (rec in readAll(ExerciseSessionRecord::class)) {
                    val k = dayKey(rec.startTime)
                    val mins = Duration.between(rec.startTime, rec.endTime).toMinutes().toInt().coerceAtLeast(1)
                    workoutMinByDay[k] = (workoutMinByDay[k] ?: 0) + mins
                    workoutCntByDay[k] = (workoutCntByDay[k] ?: 0) + 1
                }
            }
        }

        // 8. Optional Respiratory Rate & Skin Temp (only if present in Health Connect)
        if (granted.contains(HealthPermission.getReadPermission(RespiratoryRateRecord::class))) {
            runCatching {
                for (rec in readAll(RespiratoryRateRecord::class)) {
                    respByDay.getOrPut(dayKey(rec.time)) { ArrayList() }.add(rec.rate)
                }
            }
        }
        if (granted.contains(HealthPermission.getReadPermission(SkinTemperatureRecord::class))) {
            runCatching {
                for (rec in readAll(SkinTemperatureRecord::class)) {
                    for (d in rec.deltas) {
                        skinByDay.getOrPut(dayKey(d.time)) { ArrayList() }.add(d.delta.inCelsius)
                    }
                }
            }
        }

        val allDays = (hrByDay.keys + sleepByDay.keys + rhrByDay.keys + hrvByDay.keys +
            spo2ByDay.keys + stepsByDay.keys + workoutMinByDay.keys).sorted()

        val rollups = ArrayList<DailyBioInput>(allDays.size)
        for (d in allDays) {
            val hrPairs = (hrByDay[d] ?: emptyList()).sortedBy { it.first }
            // Downsample HR samples to <= 200 points/day for compact SQLite storage
            val stride = if (hrPairs.size > 200) (hrPairs.size / 200).coerceAtLeast(1) else 1
            val compactHrs = ArrayList<Int>()
            for (idx in hrPairs.indices step stride) compactHrs.add(hrPairs[idx].second)

            val hourlyBuckets = Array(24) { ArrayList<Int>() }
            for ((inst, bpm) in hrPairs) {
                val h = inst.atZone(zone).hour
                hourlyBuckets[h].add(bpm)
            }
            val hourlyAvg = (0 until 24).map { h ->
                if (hourlyBuckets[h].isEmpty()) null else hourlyBuckets[h].average().toInt()
            }

            // Aggregate sleep sessions for this morning
            var sleepTotal: Int? = null
            var sleepDeep: Int? = null
            var sleepRem: Int? = null
            var sleepAwake: Int? = null
            var sleepTib: Int? = null
            val sessions = sleepByDay[d]
            if (!sessions.isNullOrEmpty()) {
                var totM = 0
                var deepM = 0
                var remM = 0
                var awakeM = 0
                var tibM = 0
                for (sess in sessions) {
                    val dur = Duration.between(sess.startTime, sess.endTime).toMinutes().toInt().coerceAtLeast(0)
                    tibM += dur
                    if (sess.stages.isEmpty()) {
                        totM += dur
                    } else {
                        for (st in sess.stages) {
                            val sm = Duration.between(st.startTime, st.endTime).toMinutes().toInt().coerceAtLeast(0)
                            when (st.stage) {
                                SleepSessionRecord.STAGE_TYPE_DEEP -> { deepM += sm; totM += sm }
                                SleepSessionRecord.STAGE_TYPE_REM -> { remM += sm; totM += sm }
                                SleepSessionRecord.STAGE_TYPE_LIGHT,
                                SleepSessionRecord.STAGE_TYPE_SLEEPING -> totM += sm
                                SleepSessionRecord.STAGE_TYPE_AWAKE,
                                SleepSessionRecord.STAGE_TYPE_OUT_OF_BED -> awakeM += sm
                            }
                        }
                    }
                }
                if (totM > 0) {
                    sleepTotal = totM
                    if (deepM > 0) sleepDeep = deepM
                    if (remM > 0) sleepRem = remM
                    if (awakeM > 0) sleepAwake = awakeM
                    sleepTib = tibM
                }
            }

            rollups.add(
                DailyBioInput(
                    dateIso = d,
                    hrSamples = compactHrs,
                    sleepTotalMin = sleepTotal,
                    sleepDeepMin = sleepDeep,
                    sleepRemMin = sleepRem,
                    sleepAwakeMin = sleepAwake,
                    sleepTimeInBedMin = sleepTib,
                    rhrBpm = rhrByDay[d]?.average(),
                    hrvRmssdMs = hrvByDay[d]?.average(),
                    hrvIsEstimated = false,
                    spo2Pct = spo2ByDay[d]?.lastOrNull(),
                    respiratoryRate = respByDay[d]?.average(),
                    skinTempDeltaC = skinByDay[d]?.average(),
                    steps = stepsByDay[d] ?: 0,
                    workoutMinutes = workoutMinByDay[d] ?: 0,
                    workoutsCount = workoutCntByDay[d] ?: 0,
                    latestHrBpm = hrPairs.lastOrNull()?.second,
                    hourlyHrAvg = hourlyAvg
                )
            )
        }

        if (rollups.isNotEmpty()) {
            store.saveDailyInputs(rollups)
        }
        val msg = if (rollups.isNotEmpty()) {
            "Health Connect synced (${rollups.size} days)"
        } else {
            "Health Connect connected (no recent records yet)"
        }
        store.setSyncStatus(msg)
        return SyncResult(true, rollups.size, msg)
    }

    /**
     * Writes a merged XOSS G+ Gen2 + Watch 4S cycling session into Android Health Connect
     * (deduplicated via clientRecordId = fitFilename). Safe no-op if write permission not granted.
     */
    suspend fun writeMergedRideToHealthConnect(
        context: Context,
        fitFilename: String,
        title: String?,
        startEpochMs: Long,
        endEpochMs: Long,
        hrSamplesEpochMs: LongArray?,
        hrBpm: IntArray?
    ): Boolean {
        if (!isAvailable(context) || endEpochMs <= startEpochMs) return false
        val client = HealthConnectClient.getOrCreate(context)
        val granted = client.permissionController.getGrantedPermissions()
        val canWriteEx = granted.contains(HealthPermission.getWritePermission(ExerciseSessionRecord::class))
        val canWriteHr = granted.contains(HealthPermission.getWritePermission(HeartRateRecord::class))
        if (!canWriteEx && !canWriteHr) return false

        val zone = ZoneId.systemDefault()
        val startInst = Instant.ofEpochMilli(startEpochMs)
        val endInst = Instant.ofEpochMilli(endEpochMs)
        val startOff = zone.rules.getOffset(startInst)
        val endOff = zone.rules.getOffset(endInst)
        val records = ArrayList<androidx.health.connect.client.records.Record>()

        if (canWriteEx) {
            records.add(
                ExerciseSessionRecord(
                    startTime = startInst,
                    startZoneOffset = startOff,
                    endTime = endInst,
                    endZoneOffset = endOff,
                    exerciseType = ExerciseSessionRecord.EXERCISE_TYPE_BIKING,
                    title = title?.takeIf { it.isNotBlank() } ?: "XOSS Cycling Ride",
                    metadata = Metadata(clientRecordId = "xoss_ride_$fitFilename")
                )
            )
        }
        if (canWriteHr && hrSamplesEpochMs != null && hrBpm != null && hrSamplesEpochMs.isNotEmpty()) {
            val samples = ArrayList<HeartRateRecord.Sample>()
            val n = minOf(hrSamplesEpochMs.size, hrBpm.size)
            for (i in 0 until n) {
                val bpm = hrBpm[i].toLong()
                val t = hrSamplesEpochMs[i]
                if (bpm in 35L..220L && t in startEpochMs..endEpochMs) {
                    samples.add(HeartRateRecord.Sample(Instant.ofEpochMilli(t), bpm))
                }
            }
            if (samples.isNotEmpty()) {
                records.add(
                    HeartRateRecord(
                        startTime = startInst,
                        startZoneOffset = startOff,
                        endTime = endInst,
                        endZoneOffset = endOff,
                        samples = samples,
                        metadata = Metadata(clientRecordId = "xoss_hr_$fitFilename")
                    )
                )
            }
        }
        return runCatching {
            if (records.isNotEmpty()) client.insertRecords(records)
            true
        }.getOrDefault(false)
    }
}
