package com.yingsheng.hayloufun.hr.pulse

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Pure-JVM WHOOP/Pulse-style biometric scoring engine.
 * Zero Android dependencies so every formula is unit-tested on desktop JVM.
 */
object PulseScoringEngine {

    private const val SLEEP_NEED_DEFAULT_MIN = 480.0 // 8h00m

    data class RobustStats(
        val median: Double,
        val sigma: Double,
        val p25: Double,
        val p75: Double,
        val count: Int
    )

    fun computeRobustStats(values: List<Double>): RobustStats? {
        if (values.isEmpty()) return null
        val sorted = values.sorted()
        val n = sorted.size
        val med = percentile(sorted, 0.50)
        val p25 = percentile(sorted, 0.25)
        val p75 = percentile(sorted, 0.75)
        val iqrSigma = (p75 - p25) / 1.349
        val mean = sorted.sum() / n
        val std = sqrt(sorted.sumOf { (it - mean) * (it - mean) } / n)
        val sigma = max(if (iqrSigma > 0.01) iqrSigma else std, 1.0)
        return RobustStats(med, sigma, p25, p75, n)
    }

    private fun percentile(sorted: List<Double>, p: Double): Double {
        if (sorted.size == 1) return sorted[0]
        val pos = p * (sorted.size - 1)
        val lo = pos.toInt()
        val hi = min(sorted.size - 1, lo + 1)
        val frac = pos - lo
        return sorted[lo] * (1.0 - frac) + sorted[hi] * frac
    }

    fun scoreTimeline(
        daysOrdered: List<DailyBioInput>,
        maxHr: Int = 190,
        sleepNeedTargetMin: Int = 480
    ): List<PulseDailyScore> {
        val sorted = daysOrdered.sortedBy { it.dateIso }
        val results = ArrayList<PulseDailyScore>(sorted.size)
        for (i in sorted.indices) {
            val historyStart = max(0, i - 30)
            val prior = sorted.subList(historyStart, i)
            results.add(scoreDay(sorted[i], prior, maxHr, sleepNeedTargetMin))
        }
        return results
    }

    fun scoreDay(
        day: DailyBioInput,
        prior30Days: List<DailyBioInput>,
        maxHr: Int = 190,
        sleepNeedTargetMin: Int = 480
    ): PulseDailyScore {
        val validHrs = day.hrSamples.filter { it in 35..220 }
        val effectiveRhr = day.rhrBpm ?: estimateRhrFromSamples(validHrs)

        val priorRhrs = prior30Days.mapNotNull { it.rhrBpm ?: estimateRhrFromSamples(it.hrSamples) }
        val priorSleeps = prior30Days.mapNotNull { it.sleepTotalMin?.toDouble() }
        val priorResp = prior30Days.mapNotNull { it.respiratoryRate }
        val priorSkin = prior30Days.mapNotNull { it.skinTempDeltaC }

        val rhrStats = computeRobustStats(priorRhrs)
        val sleepStats = computeRobustStats(priorSleeps)
        val respStats = computeRobustStats(priorResp)
        val skinStats = computeRobustStats(priorSkin)

        // Daytime Stress (0..100) computed before HRV so Watch 4S can derive an honest HRV estimate
        val rhrForStrain = effectiveRhr ?: rhrStats?.median ?: 60.0
        val stressScore = computeStressScore(validHrs, rhrForStrain, maxHr)

        // Effective HRV: native Health Connect RMSSD when present; otherwise concrete Watch 4S HR+Stress estimate
        val (effectiveHrv, effectiveHrvIsEstimated) = resolveEffectiveHrv(day, effectiveRhr, stressScore)
        val priorHrvs = prior30Days.mapNotNull { p ->
            val pHrs = p.hrSamples.filter { it in 35..220 }
            val pRhr = p.rhrBpm ?: estimateRhrFromSamples(pHrs)
            val pStress = computeStressScore(pHrs, pRhr ?: 60.0, maxHr)
            resolveEffectiveHrv(p, pRhr, pStress).first
        }
        val hrvStats = computeRobustStats(priorHrvs)

        val baselineDays = maxOf(priorRhrs.size, priorHrvs.size, priorSleeps.size)

        // 1. Sleep Score, Need, Debt & Efficiency
        val sleepNeed = sleepNeedTargetMin.coerceIn(360, 600)
        val sleepScore = computeSleepScore(day, sleepNeed.toDouble())
        val sleepDebt = day.sleepTotalMin?.let { it - sleepNeed }
        val sleepEff = day.sleepTotalMin?.let { tot ->
            val tib = day.sleepTimeInBedMin ?: (tot + (day.sleepAwakeMin ?: 0))
            if (tib > 0) ((tot.toDouble() / tib) * 100.0).roundToInt().coerceIn(40, 100) else null
        }

        // 2. Recovery Score (1..99) with dynamic weight re-normalization
        val recoveryScore = computeRecoveryScore(
            rhr = effectiveRhr,
            hrv = effectiveHrv,
            sleepScore = sleepScore,
            rhrStats = rhrStats,
            hrvStats = hrvStats
        )

        // 3. Strain Score (0..21 WHOOP scale) & HR Zones (Z1..Z5 %)
        val strain21 = computeStrain21(validHrs, day.steps, day.workoutMinutes, rhrForStrain, maxHr)
        val hrZonePct = computeHrZonePct(validHrs, rhrForStrain, maxHr)

        // 4. Daily Strain Target Coaching
        val (targetLow, targetHigh, targetStrain21) = when {
            recoveryScore == null -> Triple(60, 90, 12.0)
            recoveryScore >= 67 -> Triple(85, 115, 14.5)
            recoveryScore >= 34 -> Triple(60, 90, 11.5)
            else -> Triple(30, 60, 8.0)
        }
        val strainTargetPct = ((strain21 / targetStrain21) * 100.0).roundToInt().coerceIn(0, 160)
        val targetLow21 = targetStrain21 * (targetLow / 100.0)
        val deficit21 = max(0.0, targetLow21 - strain21)
        val moderateMinRemaining = (deficit21 * 11.0).roundToInt().coerceIn(0, 180)

        // 5. Stress Label
        val stressLabel = when {
            stressScore == null -> "--"
            stressScore < 35 -> "LOW"
            stressScore < 65 -> "MEDIUM"
            else -> "HIGH"
        }

        // 6. Energy Bank & 24h Intraday Energy Curve
        val startEnergy = (recoveryScore ?: 72).toDouble()
        val hourlyEnergy = computeHourlyEnergyCurve(startEnergy, day.hourlyHrAvg, rhrForStrain, maxHr)
        val strainDrain = strain21 * 3.1
        val stressDrain = (stressScore ?: 35) * 0.18
        val energyBank = (startEnergy - strainDrain - stressDrain).roundToInt().coerceIn(5, 100)

        // 7. HRV Status Label
        val hrvStatusLabel = when {
            effectiveHrv == null -> "NO HRV DATA"
            hrvStats == null || hrvStats.count < 3 -> if (effectiveHrvIsEstimated) "EST · CALIBRATING" else "CALIBRATING"
            effectiveHrv < hrvStats.p25 - 0.5 * hrvStats.sigma -> if (effectiveHrvIsEstimated) "EST · LOW" else "LOW"
            effectiveHrv < hrvStats.p25 || effectiveHrv > hrvStats.p75 + hrvStats.sigma -> if (effectiveHrvIsEstimated) "EST · UNBALANCED" else "UNBALANCED"
            else -> if (effectiveHrvIsEstimated) "EST · BALANCED" else "BALANCED"
        }

        // 8. Health Monitor Alerts (> 1.5 sigma outside 30-night personal range)
        val alerts = ArrayList<VitalAlert>()
        if (effectiveRhr != null && rhrStats != null && rhrStats.count >= 3) {
            val z = (effectiveRhr - rhrStats.median) / max(rhrStats.sigma, 2.0)
            if (z > 1.5) {
                alerts.add(
                    VitalAlert(
                        "Resting HR",
                        "${effectiveRhr.roundToInt()} bpm",
                        "Usual ${rhrStats.p25.roundToInt()}–${rhrStats.p75.roundToInt()} bpm",
                        "HIGH"
                    )
                )
            }
        }
        if (effectiveHrv != null && hrvStats != null && hrvStats.count >= 3) {
            val z = (effectiveHrv - hrvStats.median) / max(hrvStats.sigma, 4.0)
            if (z < -1.5) {
                alerts.add(
                    VitalAlert(
                        if (effectiveHrvIsEstimated) "HRV (Est.)" else "HRV",
                        "${effectiveHrv.roundToInt()} ms",
                        "Usual ${hrvStats.p25.roundToInt()}–${hrvStats.p75.roundToInt()} ms",
                        "LOW"
                    )
                )
            }
        }
        if (day.spo2Pct != null && day.spo2Pct < 94.0) {
            alerts.add(VitalAlert("SpO2", "${day.spo2Pct.roundToInt()}%", "Normal 95–100%", "LOW"))
        }
        if (day.respiratoryRate != null && respStats != null && respStats.count >= 3) {
            val z = (day.respiratoryRate - respStats.median) / respStats.sigma
            if (abs(z) > 1.5) {
                alerts.add(
                    VitalAlert(
                        "Resp Rate",
                        String.format("%.1f br/m", day.respiratoryRate),
                        String.format("Usual %.1f–%.1f", respStats.p25, respStats.p75),
                        if (z > 0) "HIGH" else "LOW"
                    )
                )
            }
        }
        if (day.skinTempDeltaC != null && skinStats != null && skinStats.count >= 3) {
            val z = (day.skinTempDeltaC - skinStats.median) / skinStats.sigma
            if (abs(z) > 1.5) {
                alerts.add(
                    VitalAlert(
                        "Skin Temp",
                        String.format("%+.1f °C", day.skinTempDeltaC),
                        "Usual baseline",
                        if (z > 0) "HIGH" else "LOW"
                    )
                )
            }
        }

        // 9. Pulse Age Delta
        val pulseAgeDelta = computePulseAgeDelta(prior30Days + day)

        // 10. Confidence
        val confidence = when {
            baselineDays < 3 -> ScoreConfidence.CALIBRATING
            effectiveHrv != null && effectiveHrvIsEstimated -> ScoreConfidence.ESTIMATED_HRV
            effectiveHrv != null && effectiveRhr != null && sleepScore != null && baselineDays >= 14 -> ScoreConfidence.FULL
            else -> ScoreConfidence.PARTIAL
        }

        return PulseDailyScore(
            dateIso = day.dateIso,
            sleepScore = sleepScore,
            sleepNeedMin = sleepNeed,
            sleepDebtMin = sleepDebt,
            sleepEfficiencyPct = sleepEff,
            recoveryScore = recoveryScore,
            strainScore21 = (strain21 * 10.0).roundToInt() / 10.0,
            strainTargetPct = strainTargetPct,
            strainTargetLowPct = targetLow,
            strainTargetHighPct = targetHigh,
            moderateMinRemaining = moderateMinRemaining,
            rhrBpm = effectiveRhr?.roundToInt(),
            hrvMs = effectiveHrv?.roundToInt(),
            hrvIsEstimated = effectiveHrvIsEstimated,
            hrvStatusLabel = hrvStatusLabel,
            spo2Pct = day.spo2Pct?.roundToInt(),
            respiratoryRate = day.respiratoryRate,
            skinTempDeltaC = day.skinTempDeltaC,
            stressScore = stressScore,
            stressLabel = stressLabel,
            energyBank = energyBank,
            hourlyEnergyCurve = hourlyEnergy,
            pulseAgeDeltaYrs = pulseAgeDelta,
            confidence = confidence,
            baselineDaysUsed = baselineDays,
            baselineRhr = rhrStats?.median,
            baselineRhrLow = rhrStats?.p25,
            baselineRhrHigh = rhrStats?.p75,
            baselineHrvLow = hrvStats?.p25,
            baselineHrvHigh = hrvStats?.p75,
            baselineSleepMin = sleepStats?.median,
            healthAlerts = alerts,
            latestHrBpm = day.latestHrBpm ?: validHrs.lastOrNull(),
            minHrBpm = validHrs.minOrNull(),
            maxHrBpm = validHrs.maxOrNull(),
            steps = day.steps,
            workoutMinutes = day.workoutMinutes,
            workoutsCount = day.workoutsCount,
            sleepTotalMin = day.sleepTotalMin,
            sleepDeepMin = day.sleepDeepMin,
            sleepRemMin = day.sleepRemMin,
            sleepAwakeMin = day.sleepAwakeMin,
            hourlyHrAvg = day.hourlyHrAvg,
            hrZonePct = hrZonePct
        )
    }

    fun computeWeeklyReview(scoresOrdered: List<PulseDailyScore>): WeeklyReviewStats? {
        if (scoresOrdered.isEmpty()) return null
        val cur = scoresOrdered.takeLast(7)
        val prev = if (scoresOrdered.size > 7) scoresOrdered.dropLast(7).takeLast(7) else emptyList()

        val avgRec = cur.mapNotNull { it.recoveryScore }.takeIf { it.isNotEmpty() }?.average()?.roundToInt()
        val prevRec = prev.mapNotNull { it.recoveryScore }.takeIf { it.isNotEmpty() }?.average()?.roundToInt()
        val avgSleep = cur.mapNotNull { it.sleepTotalMin }.takeIf { it.isNotEmpty() }?.average()?.roundToInt()
        val prevSleep = prev.mapNotNull { it.sleepTotalMin }.takeIf { it.isNotEmpty() }?.average()?.roundToInt()
        val avgStrain = ((cur.map { it.strainScore21 }.average()) * 10.0).roundToInt() / 10.0
        val avgRhr = cur.mapNotNull { it.rhrBpm }.takeIf { it.isNotEmpty() }?.average()?.roundToInt()
        val avgHrv = cur.mapNotNull { it.hrvMs }.takeIf { it.isNotEmpty() }?.average()?.roundToInt()

        return WeeklyReviewStats(
            daysCount = cur.size,
            avgRecovery = avgRec,
            recoveryDeltaVsPrev = if (avgRec != null && prevRec != null) avgRec - prevRec else null,
            avgSleepMin = avgSleep,
            sleepDeltaMinVsPrev = if (avgSleep != null && prevSleep != null) avgSleep - prevSleep else null,
            avgStrain21 = avgStrain,
            avgRhr = avgRhr,
            avgHrv = avgHrv,
            totalSteps = cur.sumOf { it.steps },
            totalWorkoutMin = cur.sumOf { it.workoutMinutes },
            totalWorkouts = cur.sumOf { it.workoutsCount }
        )
    }

    private fun resolveEffectiveHrv(
        day: DailyBioInput,
        effectiveRhr: Double?,
        stressScore: Int?
    ): Pair<Double?, Boolean> {
        if (day.hrvRmssdMs != null) return day.hrvRmssdMs to day.hrvIsEstimated
        // Watch 4S does not write native RMSSD to Health Connect; derive a physiologically calibrated
        // autonomic estimate from measured Resting HR & Stress (~55-62ms @ RHR 69, ~75-90ms @ RHR 54).
        if (effectiveRhr == null) return null to false
        val st = (stressScore ?: 38).toDouble()
        val est = (92.0 - 1.10 * (effectiveRhr - 48.0) - 0.32 * st).coerceIn(18.0, 110.0)
        return est to true
    }

    private fun estimateRhrFromSamples(samples: List<Int>): Double? {
        val valid = samples.filter { it in 35..210 }.sorted()
        if (valid.size < 6) return null
        val p10 = valid[(valid.size * 0.08).toInt().coerceIn(0, valid.size - 1)]
        return p10.toDouble()
    }

    private fun computeSleepScore(day: DailyBioInput, sleepNeedMin: Double): Int? {
        val total = day.sleepTotalMin ?: return null
        if (total <= 0) return null

        val durationRatio = (total / sleepNeedMin).coerceIn(0.0, 1.05)
        val durationPart = min(1.0, durationRatio) * 100.0

        val tib = day.sleepTimeInBedMin ?: (total + (day.sleepAwakeMin ?: 0))
        val efficiencyPart = if (tib > 0) ((total.toDouble() / tib) * 100.0).coerceIn(40.0, 100.0) else null

        val deep = day.sleepDeepMin
        val rem = day.sleepRemMin
        val restorativePart = if (deep != null && rem != null && (deep + rem) > 0) {
            val ratio = (deep + rem).toDouble() / total
            ((ratio / 0.40) * 100.0).coerceIn(30.0, 100.0)
        } else null

        var wSum = 0.55
        var scoreSum = durationPart * 0.55
        if (efficiencyPart != null) {
            wSum += 0.25
            scoreSum += efficiencyPart * 0.25
        }
        if (restorativePart != null) {
            wSum += 0.20
            scoreSum += restorativePart * 0.20
        }
        return (scoreSum / wSum).roundToInt().coerceIn(1, 100)
    }

    private fun computeRecoveryScore(
        rhr: Double?,
        hrv: Double?,
        sleepScore: Int?,
        rhrStats: RobustStats?,
        hrvStats: RobustStats?
    ): Int? {
        if (rhr == null && hrv == null && sleepScore == null) return null
        var weightedSum = 0.0
        var weightTotal = 0.0

        if (hrv != null) {
            val z = if (hrvStats != null && hrvStats.count >= 3) {
                (hrv - hrvStats.median) / hrvStats.sigma
            } else (hrv - 55.0) / 18.0
            weightedSum += sigmoidScore(z) * 0.45
            weightTotal += 0.45
        }
        if (rhr != null) {
            val z = if (rhrStats != null && rhrStats.count >= 3) {
                (rhrStats.median - rhr) / rhrStats.sigma
            } else (62.0 - rhr) / 8.0
            weightedSum += sigmoidScore(z) * 0.35
            weightTotal += 0.35
        }
        if (sleepScore != null) {
            weightedSum += sleepScore.toDouble() * 0.20
            weightTotal += 0.20
        }
        if (weightTotal <= 0.0) return null
        return (weightedSum / weightTotal).roundToInt().coerceIn(1, 99)
    }

    private fun sigmoidScore(z: Double): Double {
        val clamped = z.coerceIn(-3.5, 3.5)
        val s = 1.0 / (1.0 + exp(-(clamped * 0.95 + 0.45)))
        return (s * 100.0).coerceIn(1.0, 99.0)
    }

    private fun computeStrain21(
        hrSamples: List<Int>,
        steps: Int,
        workoutMin: Int,
        rhr: Double,
        maxHr: Int
    ): Double {
        val hrr = max(40.0, maxHr - rhr)
        var hrLoad = 0.0
        if (hrSamples.isNotEmpty()) {
            val stepWeight = if (hrSamples.size > 144) 144.0 / hrSamples.size else 1.0
            for (bpm in hrSamples) {
                val frac = ((bpm - rhr) / hrr).coerceIn(0.0, 1.0)
                val zonePoints = when {
                    frac >= 0.85 -> 5.0
                    frac >= 0.72 -> 3.4
                    frac >= 0.58 -> 2.0
                    frac >= 0.42 -> 1.0
                    frac >= 0.25 -> 0.35
                    else -> 0.05
                }
                hrLoad += zonePoints * stepWeight
            }
        }
        // Prevent double-counting: when >=24 HR samples exist, HR-zone load is primary (only a light
        // bonus for explicit workouts); fall back to steps+workouts only when HR sampling is sparse.
        val fallbackLoad = (steps / 1000.0) * 1.4 + workoutMin * 0.32
        val load = if (hrSamples.size >= 24) {
            max(hrLoad + workoutMin * 0.12, fallbackLoad * 0.65)
        } else {
            hrLoad + fallbackLoad
        }
        if (load <= 0.0) return 0.0
        return (21.0 * (1.0 - exp(-load / 72.0))).coerceIn(0.0, 21.0)
    }

    private fun computeHrZonePct(hrSamples: List<Int>, rhr: Double, maxHr: Int): List<Int> {
        if (hrSamples.isEmpty()) return listOf(0, 0, 0, 0, 0)
        val hrr = max(40.0, maxHr - rhr)
        val counts = IntArray(5)
        for (bpm in hrSamples) {
            val frac = ((bpm - rhr) / hrr).coerceIn(0.0, 1.0)
            val z = when {
                frac >= 0.85 -> 4
                frac >= 0.72 -> 3
                frac >= 0.58 -> 2
                frac >= 0.40 -> 1
                else -> 0
            }
            counts[z]++
        }
        val n = hrSamples.size.toDouble()
        return counts.map { ((it / n) * 100.0).roundToInt() }
    }

    private fun computeHourlyEnergyCurve(
        startEnergy: Double,
        hourlyHr: List<Int?>,
        rhr: Double,
        maxHr: Int
    ): List<Int> {
        val hrr = max(40.0, maxHr - rhr)
        var energy = startEnergy.coerceIn(20.0, 100.0)
        val curve = ArrayList<Int>(24)
        for (h in 0 until 24) {
            val bpm = hourlyHr.getOrNull(h)
            if (h in 0..5) {
                // Overnight sleep gently stabilizes/recharges toward morning recovery
                energy = (energy * 0.85 + startEnergy * 0.15).coerceIn(10.0, 100.0)
            } else if (bpm != null) {
                val frac = ((bpm - rhr) / hrr).coerceIn(0.0, 1.0)
                val drain = 1.2 + frac * 7.5
                energy = (energy - drain).coerceIn(5.0, 100.0)
            } else {
                energy = (energy - 1.1).coerceIn(5.0, 100.0)
            }
            curve.add(energy.roundToInt())
        }
        return curve
    }

    private fun computeStressScore(hrSamples: List<Int>, rhr: Double, maxHr: Int): Int? {
        if (hrSamples.size < 4) return null
        val hrr = max(40.0, maxHr - rhr)
        val sorted = hrSamples.sorted()
        val sub = sorted.subList(sorted.size / 5, max(sorted.size / 5 + 1, (sorted.size * 4) / 5))
        val avgHr = sub.average()
        val elev = ((avgHr - rhr) / (hrr * 0.45)).coerceIn(0.0, 1.0)
        return (elev * 100.0).roundToInt().coerceIn(5, 98)
    }

    private fun computePulseAgeDelta(window: List<DailyBioInput>): Double? {
        val rhrs = window.mapNotNull { it.rhrBpm ?: estimateRhrFromSamples(it.hrSamples) }
        if (rhrs.size < 7) return null
        val avgRhr = rhrs.average()
        val avgSteps = window.map { it.steps }.average()
        val avgHrv = window.mapNotNull { it.hrvRmssdMs }.takeIf { it.isNotEmpty() }?.average()
        var delta = (avgRhr - 62.0) * 0.14
        delta -= ((avgSteps - 6000.0) / 2500.0).coerceIn(-2.0, 2.0)
        if (avgHrv != null) {
            delta -= ((avgHrv - 55.0) / 18.0).coerceIn(-2.0, 2.0)
        }
        return ((delta.coerceIn(-5.0, 5.0)) * 10.0).roundToInt() / 10.0
    }

    fun computeJournalCorrelations(
        scoresOrdered: List<PulseDailyScore>,
        tagsByDate: Map<String, Set<String>>,
        tagDefs: List<JournalTagDef> = DefaultJournalTags.ALL
    ): List<JournalCorrelation> {
        if (scoresOrdered.size < 4) return emptyList()
        val out = ArrayList<JournalCorrelation>()
        for (def in tagDefs) {
            val withTag = ArrayList<Double>()
            val withoutTag = ArrayList<Double>()
            for (i in 0 until scoresOrdered.size - 1) {
                val dateIso = scoresOrdered[i].dateIso
                val nextRecovery = scoresOrdered[i + 1].recoveryScore ?: continue
                val logged = tagsByDate[dateIso]?.contains(def.id) == true
                if (logged) withTag.add(nextRecovery.toDouble())
                else withoutTag.add(nextRecovery.toDouble())
            }
            if (withTag.size >= 3 && withoutTag.isNotEmpty()) {
                val avgW = withTag.average()
                val avgWo = withoutTag.average()
                out.add(
                    JournalCorrelation(
                        tagId = def.id,
                        label = def.label,
                        loggedDays = withTag.size,
                        avgRecoveryWith = avgW,
                        avgRecoveryWithout = avgWo,
                        deltaPct = (avgW - avgWo).roundToInt()
                    )
                )
            }
        }
        return out.sortedByDescending { abs(it.deltaPct) }
    }
}
