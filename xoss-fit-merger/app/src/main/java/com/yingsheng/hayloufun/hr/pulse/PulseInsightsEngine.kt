package com.yingsheng.hayloufun.hr.pulse

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Pure-JVM Plain-English Insights & Progress Engine for the Pulse tab.
 *
 * Turns raw wearable numbers (Recovery, HRV, RHR, Sleep, Strain, Steps, Workouts) into:
 *  - A 3-bullet Daily Executive Coach narrative in plain, actionable English
 *  - Clear Goal Progress bars (Steps / Goal, Sleep / Need, Strain / Target, Weekly PAI / 100)
 *  - 7-day vs previous 7-day Trend Verdicts ("Improving ↑", "Steady →", "Needs Rest ↓")
 *  - PAI Vitality (7-day rolling heart-rate effort score, target >= 100) & Estimated VO2 Max
 *  - Tap-to-explain (?) Metric Guide entries so the user never wonders what a metric means.
 */
object PulseInsightsEngine {

    enum class VerdictTone { POSITIVE, STEADY, CAUTION }

    data class TrendVerdict(
        val label: String,
        val detail: String,
        val tone: VerdictTone
    )

    data class GoalProgress(
        val id: String,
        val title: String,
        val currentText: String,
        val targetText: String,
        val pct: Int,          // 0..150 (clamped visually at 100% bar)
        val statusText: String,
        val tone: VerdictTone
    )

    data class MetricGuide(
        val id: String,
        val title: String,
        val plainSummary: String,
        val howToRead: String,
        val yourStatus: String,
        val nextAction: String
    )

    data class DailyCoachInsight(
        val headline: String,
        val badgeText: String,
        val badgeTone: VerdictTone,
        val bullets: List<String>,
        val goals: List<GoalProgress>,
        val trendVerdict: TrendVerdict,
        val pai7d: Int,
        val vo2MaxEst: Int?,
        val vo2Label: String,
        val guides: Map<String, MetricGuide>
    )

    fun buildInsights(
        score: PulseDailyScore,
        historyOrdered: List<PulseDailyScore>,
        stepGoal: Int = 8000,
        userMaxHr: Int = 190
    ): DailyCoachInsight {
        val recent7 = historyOrdered.takeLast(7)
        val prev7 = if (historyOrdered.size > 7) historyOrdered.dropLast(7).takeLast(7) else emptyList()

        // 1. Headline & readiness badge
        val rec = score.recoveryScore
        val (headline, badgeText, badgeTone) = when {
            rec == null -> Triple(
                "Sync your Watch 4S to unlock today's readiness brief.",
                "SYNC NEEDED",
                VerdictTone.STEADY
            )
            rec >= 67 -> Triple(
                "Green light — your body is primed for a strong ride or hard session.",
                "PRIMED · $rec%",
                VerdictTone.POSITIVE
            )
            rec >= 34 -> Triple(
                "Steady baseline — good day for aerobic riding or moderate volume.",
                "MODERATE · $rec%",
                VerdictTone.STEADY
            )
            else -> Triple(
                "Recovery is low — prioritize easy movement, hydration, and an early night.",
                "RECOVER · $rec%",
                VerdictTone.CAUTION
            )
        }

        // 2. Three plain-English bullets explaining WHY your numbers look this way today
        val bullets = ArrayList<String>(3)

        // Bullet A: Recovery / HRV / RHR vs personal baseline
        bullets.add(buildRecoveryBullet(score))

        // Bullet B: Sleep duration & quality vs personal sleep need
        bullets.add(buildSleepBullet(score))

        // Bullet C: Strain & movement action item for the rest of the day
        bullets.add(buildStrainBullet(score, stepGoal))

        // 3. PAI (7-day rolling Personal Activity Intelligence, target 100+)
        val pai7d = computePai7d(recent7)

        // 4. Estimated VO2 Max (Uth–Sørensen–Overgaard–Pedersen ratio: 15.3 * HRmax / RHR)
        val rhrForVo2 = recent7.mapNotNull { it.rhrBpm }.takeIf { it.isNotEmpty() }?.average()
            ?: score.rhrBpm?.toDouble()
        val vo2MaxEst = rhrForVo2?.takeIf { it in 38.0..105.0 }?.let { rhr ->
            (15.3 * (userMaxHr.toDouble() / rhr)).roundToInt().coerceIn(25, 78)
        }
        val vo2Label = when {
            vo2MaxEst == null -> "Sync HR to estimate"
            vo2MaxEst >= 54 -> "Superior endurance"
            vo2MaxEst >= 46 -> "Excellent aerobic fitness"
            vo2MaxEst >= 39 -> "Good fitness"
            else -> "Building aerobic base"
        }

        // 5. Clear Goal Progress bars
        val goals = ArrayList<GoalProgress>(4)

        // Steps Goal
        val stepPct = if (stepGoal > 0) ((score.steps * 100.0) / stepGoal).roundToInt().coerceIn(0, 150) else 0
        val stepRem = max(0, stepGoal - score.steps)
        goals.add(
            GoalProgress(
                id = "steps",
                title = "Daily Steps",
                currentText = fmtInt(score.steps),
                targetText = "${fmtInt(stepGoal)} goal",
                pct = stepPct,
                statusText = if (stepRem == 0) "Goal hit!" else "${fmtInt(stepRem)} left",
                tone = when {
                    stepPct >= 100 -> VerdictTone.POSITIVE
                    stepPct >= 55 -> VerdictTone.STEADY
                    else -> VerdictTone.CAUTION
                }
            )
        )

        // Sleep Goal
        val slpMin = score.sleepTotalMin ?: 0
        val slpNeed = score.sleepNeedMin.coerceAtLeast(360)
        val slpPct = if (slpMin > 0) ((slpMin * 100.0) / slpNeed).roundToInt().coerceIn(0, 130) else 0
        val slpStatus = when {
            slpMin == 0 -> "Wear watch tonight"
            slpMin >= slpNeed -> "+${slpMin - slpNeed}m surplus"
            else -> "${slpNeed - slpMin}m short of target"
        }
        goals.add(
            GoalProgress(
                id = "sleep",
                title = "Sleep Target",
                currentText = if (slpMin > 0) formatHoursMin(slpMin) else "--",
                targetText = "${formatHoursMin(slpNeed)} need",
                pct = slpPct,
                statusText = slpStatus,
                tone = when {
                    slpPct >= 95 -> VerdictTone.POSITIVE
                    slpPct >= 78 -> VerdictTone.STEADY
                    else -> VerdictTone.CAUTION
                }
            )
        )

        // Strain Goal
        val strainTone = when {
            score.strainTargetPct in score.strainTargetLowPct..score.strainTargetHighPct -> VerdictTone.POSITIVE
            score.strainTargetPct > score.strainTargetHighPct -> VerdictTone.CAUTION
            score.strainTargetPct >= score.strainTargetLowPct - 20 -> VerdictTone.STEADY
            else -> VerdictTone.STEADY
        }
        val strainStatus = when {
            score.strainTargetPct > score.strainTargetHighPct -> "Above target — recover well"
            score.moderateMinRemaining == 0 -> "In sweet spot!"
            else -> "~${score.moderateMinRemaining}m ride to hit range"
        }
        goals.add(
            GoalProgress(
                id = "strain",
                title = "Cardio Strain",
                currentText = "${score.strainScore21} / 21",
                targetText = "${score.strainTargetLowPct}–${score.strainTargetHighPct}% zone",
                pct = score.strainTargetPct.coerceIn(0, 140),
                statusText = strainStatus,
                tone = strainTone
            )
        )

        // 7-Day PAI Vitality Goal
        val paiRem = max(0, 100 - pai7d)
        goals.add(
            GoalProgress(
                id = "pai",
                title = "7-Day PAI Vitality",
                currentText = "$pai7d PAI",
                targetText = "100+ optimal",
                pct = pai7d.coerceIn(0, 140),
                statusText = if (paiRem == 0) "Longevity target met" else "$paiRem PAI to reach 100",
                tone = when {
                    pai7d >= 100 -> VerdictTone.POSITIVE
                    pai7d >= 60 -> VerdictTone.STEADY
                    else -> VerdictTone.CAUTION
                }
            )
        )

        // 6. 7-day Progress Trend Verdict
        val trend = computeTrendVerdict(recent7, prev7)

        // 7. Tap-to-explain (?) Metric Guides
        val guides = buildMetricGuides(score, pai7d, vo2MaxEst, vo2Label, stepGoal, trend)

        return DailyCoachInsight(
            headline = headline,
            badgeText = badgeText,
            badgeTone = badgeTone,
            bullets = bullets,
            goals = goals,
            trendVerdict = trend,
            pai7d = pai7d,
            vo2MaxEst = vo2MaxEst,
            vo2Label = vo2Label,
            guides = guides
        )
    }

    private fun buildRecoveryBullet(s: PulseDailyScore): String {
        val parts = ArrayList<String>()
        if (s.rhrBpm != null && s.baselineRhr != null && s.baselineDaysUsed >= 3) {
            val diff = s.rhrBpm - s.baselineRhr.roundToInt()
            when {
                diff <= -2 -> parts.add("Resting HR is ${abs(diff)} bpm lower than your ${s.baselineRhr.roundToInt()} bpm usual (great sign of freshness)")
                diff >= 3 -> parts.add("Resting HR is +$diff bpm above your ${s.baselineRhr.roundToInt()} bpm usual (body working harder to recover)")
                else -> parts.add("Resting HR (${s.rhrBpm} bpm) is right on your ${s.baselineRhr.roundToInt()} bpm baseline")
            }
        } else if (s.rhrBpm != null) {
            parts.add("Resting HR is ${s.rhrBpm} bpm (building your 30-day baseline: ${s.baselineDaysUsed}/3 days)")
        }

        if (s.hrvMs != null) {
            val tag = if (s.hrvIsEstimated) "est. HRV" else "HRV"
            val low = s.baselineHrvLow?.roundToInt()
            val high = s.baselineHrvHigh?.roundToInt()
            if (low != null && high != null && s.baselineDaysUsed >= 3) {
                when {
                    s.hrvMs > high -> parts.add("$tag ${s.hrvMs} ms is above your $low–$high ms range")
                    s.hrvMs < low -> parts.add("$tag ${s.hrvMs} ms dipped below your $low–$high ms range")
                    else -> parts.add("$tag ${s.hrvMs} ms is balanced inside $low–$high ms")
                }
            } else {
                parts.add("$tag is ${s.hrvMs} ms")
            }
        }

        return if (parts.isEmpty()) {
            "Recovery: Sync morning heart rate & sleep from Watch 4S to track how recovered you feel each day."
        } else {
            "Recovery: " + parts.joinToString("; ") + "."
        }
    }

    private fun buildSleepBullet(s: PulseDailyScore): String {
        val tot = s.sleepTotalMin
        if (tot == null || tot <= 0) {
            return "Sleep: No sleep recorded yet for ${s.dateIso}. Wear your Watch 4S snugly overnight to unlock Sleep Debt & stage insights."
        }
        val debt = s.sleepDebtMin ?: (tot - s.sleepNeedMin)
        val deepRem = (s.sleepDeepMin ?: 0) + (s.sleepRemMin ?: 0)
        val restPct = if (tot > 0 && deepRem > 0) ((deepRem * 100.0) / tot).roundToInt() else null
        val debtPhrase = when {
            debt >= 15 -> "${formatHoursMin(tot)} (+${debt}m above your ${formatHoursMin(s.sleepNeedMin)} need)"
            debt <= -30 -> "${formatHoursMin(tot)} (${abs(debt)}m below your ${formatHoursMin(s.sleepNeedMin)} need — aim for an earlier bedtime)"
            else -> "${formatHoursMin(tot)}, right around your ${formatHoursMin(s.sleepNeedMin)} target"
        }
        val stagePhrase = when {
            restPct == null -> ""
            restPct >= 38 -> " · Strong restorative sleep ($restPct% Deep+REM)."
            restPct >= 28 -> " · Solid restorative mix ($restPct% Deep+REM)."
            else -> " · Light-heavy night ($restPct% Deep+REM) — skip late caffeine."
        }
        return "Sleep: $debtPhrase$stagePhrase"
    }

    private fun buildStrainBullet(s: PulseDailyScore, stepGoal: Int): String {
        val stepsLeft = max(0, stepGoal - s.steps)
        return when {
            s.strainTargetPct > s.strainTargetHighPct ->
                "Training Load: Big effort (${s.strainScore21}/21, ${s.strainTargetPct}% of target). You pushed past today's sweet spot — refuel and prioritize sleep."
            s.moderateMinRemaining == 0 ->
                "Training Load: Nice work — Strain ${s.strainScore21}/21 hits your optimal zone (${s.strainTargetLowPct}–${s.strainTargetHighPct}%) without overreaching."
            s.workoutsCount > 0 ->
                "Training Load: ${s.workoutsCount} workout(s) logged (${s.workoutMinutes} min). About ${s.moderateMinRemaining} min more moderate movement reaches your sweet spot."
            stepsLeft > 0 ->
                "Activity: Strain ${s.strainScore21}/21 (${s.strainTargetPct}% of target). ~${s.moderateMinRemaining} min of brisk walking or cycling (or ${fmtInt(stepsLeft)} more steps) puts you right on track."
            else ->
                "Activity: Step goal cleared (${fmtInt(s.steps)} steps). Add ~${s.moderateMinRemaining} min of cardio if you want to hit today's Strain zone."
        }
    }

    fun computePai7d(last7Days: List<PulseDailyScore>): Int {
        if (last7Days.isEmpty()) return 0
        var total = 0.0
        for (d in last7Days) {
            // Convert daily strain (0..21) + high-zone HR share + workouts into 0..28 daily PAI points
            val highZonePct = (d.hrZonePct.getOrNull(2) ?: 0) +
                (d.hrZonePct.getOrNull(3) ?: 0) * 2 +
                (d.hrZonePct.getOrNull(4) ?: 0) * 3
            val dayPai = (d.strainScore21 * 1.15 + highZonePct * 0.14 + d.workoutMinutes * 0.08)
                .coerceIn(0.0, 32.0)
            total += dayPai
        }
        return total.roundToInt().coerceIn(0, 220)
    }

    private fun computeTrendVerdict(
        recent7: List<PulseDailyScore>,
        prev7: List<PulseDailyScore>
    ): TrendVerdict {
        if (recent7.size < 3) {
            return TrendVerdict(
                label = "Calibrating (${recent7.size}/3d)",
                detail = "Sync 3+ days from Watch 4S so VeloPulse can spot your weekly momentum and personal baseline.",
                tone = VerdictTone.STEADY
            )
        }
        val curRec = recent7.mapNotNull { it.recoveryScore }.takeIf { it.isNotEmpty() }?.average()
        val oldRec = prev7.mapNotNull { it.recoveryScore }.takeIf { it.isNotEmpty() }?.average()
        val curSleep = recent7.mapNotNull { it.sleepTotalMin }.takeIf { it.isNotEmpty() }?.average()
        val oldSleep = prev7.mapNotNull { it.sleepTotalMin }.takeIf { it.isNotEmpty() }?.average()
        val curRhr = recent7.mapNotNull { it.rhrBpm }.takeIf { it.isNotEmpty() }?.average()
        val oldRhr = prev7.mapNotNull { it.rhrBpm }.takeIf { it.isNotEmpty() }?.average()
        val curSteps = recent7.map { it.steps }.average().roundToInt()

        if (curRec != null && oldRec != null) {
            val recDelta = (curRec - oldRec).roundToInt()
            val sleepDelta = if (curSleep != null && oldSleep != null) (curSleep - oldSleep).roundToInt() else 0
            val rhrDelta = if (curRhr != null && oldRhr != null) (curRhr - oldRhr).roundToInt() else 0
            return when {
                recDelta >= 4 || (recDelta >= 0 && rhrDelta <= -2) -> TrendVerdict(
                    label = "Improving ↑",
                    detail = "7-day Recovery is up ${if (recDelta >= 0) "+$recDelta%" else "$recDelta%"} vs last week" +
                        (if (sleepDelta != 0) " · Sleep ${if (sleepDelta > 0) "+${sleepDelta}m" else "${sleepDelta}m"}/night" else "") +
                        " · Avg ${fmtInt(curSteps)} steps/day.",
                    tone = VerdictTone.POSITIVE
                )
                recDelta <= -6 || rhrDelta >= 3 -> TrendVerdict(
                    label = "Fatigue Building ↓",
                    detail = "7-day Recovery dipped $recDelta% vs last week" +
                        (if (rhrDelta > 0) " and Resting HR rose +$rhrDelta bpm" else "") +
                        ". Consider an easier recovery day and extra sleep.",
                    tone = VerdictTone.CAUTION
                )
                else -> TrendVerdict(
                    label = "Steady Progress →",
                    detail = "7-day Recovery averages ${curRec.roundToInt()}% (stable vs last week)" +
                        (curSleep?.let { " · Sleep avg ${formatHoursMin(it.roundToInt())}" } ?: "") +
                        " · Avg ${fmtInt(curSteps)} steps/day.",
                    tone = VerdictTone.STEADY
                )
            }
        }

        val avgRecTxt = curRec?.let { "Avg Recovery ${it.roundToInt()}%" } ?: "Tracking daily vitals"
        val avgSlpTxt = curSleep?.let { " · Avg Sleep ${formatHoursMin(it.roundToInt())}" } ?: ""
        return TrendVerdict(
            label = "Building Baseline →",
            detail = "$avgRecTxt$avgSlpTxt · Avg ${fmtInt(curSteps)} steps/day over the last ${recent7.size} days.",
            tone = VerdictTone.STEADY
        )
    }

    private fun buildMetricGuides(
        s: PulseDailyScore,
        pai7d: Int,
        vo2MaxEst: Int?,
        vo2Label: String,
        stepGoal: Int,
        trend: TrendVerdict
    ): Map<String, MetricGuide> {
        val m = LinkedHashMap<String, MetricGuide>()
        m["overview"] = MetricGuide(
            id = "overview",
            title = "How Your 3 Rings Work",
            plainSummary = "Think of your 3 rings as a daily readiness dashboard: Sleep refills your tank, Recovery tells you how ready your nervous system is, and Strain measures how hard you worked today.",
            howToRead = "• Green Recovery (67–99%): Ready for intervals, long rides, or PR efforts.\n• Yellow Recovery (34–66%): Great for steady endurance or moderate workouts.\n• Red Recovery (1–33%): Prioritize rest, stretching, and extra sleep.\n• Strain (0–21): Logarithmic scale — getting from 0→10 is easy; 14→18 is a tough ride.",
            yourStatus = "Today: Sleep ${s.sleepScore ?: "--"}% · Recovery ${s.recoveryScore ?: "--"}% · Strain ${s.strainScore21}/21 · Energy Bank ${s.energyBank}%.",
            nextAction = if (s.moderateMinRemaining > 0) "About ${s.moderateMinRemaining} min of moderate cycling or brisk walking moves Strain into your ideal ${s.strainTargetLowPct}–${s.strainTargetHighPct}% zone." else "You've already hit your daily Strain sweet spot — hydrate and wind down well tonight."
        )
        m["hr"] = MetricGuide(
            id = "hr",
            title = "24h Heart Rate & Resting HR",
            plainSummary = "Resting Heart Rate (RHR) is one of the cleanest signs of aerobic fitness and recovery. Lower RHR generally means a stronger, well-rested heart; a sudden +4 bpm jump often signals fatigue, poor sleep, or illness.",
            howToRead = "• Lower trend over weeks = improving cardiovascular fitness.\n• Sudden spike above your 30-day usual band = body under extra stress.\n• Live Watch 4S HR streams directly over your single persistent BLE link.",
            yourStatus = "Resting HR: ${s.rhrBpm ?: "--"} bpm (30d median ${s.baselineRhr?.roundToInt() ?: "--"} bpm) · Range today: ${s.minHrBpm ?: "--"}–${s.maxHrBpm ?: "--"} bpm.",
            nextAction = "Keep timing HR enabled on Watch 4S (5–15 min interval) for continuous all-day curves."
        )
        m["strain"] = MetricGuide(
            id = "strain",
            title = "Daily Strain, PAI & VO2 Max",
            plainSummary = "Strain scores today's heart-rate load from 0 to 21. PAI sums your last 7 days of heart-elevating activity (100+ PAI is linked to peak cardiovascular longevity). VO2 Max estimates your aerobic ceiling from HRmax / RHR.",
            howToRead = "• Optimal daily Strain rises when your Recovery is high and drops when Recovery is low.\n• PAI ≥ 100 over a rolling 7-day window keeps fitness progressing.\n• Higher VO2 Max reflects stronger endurance capacity.",
            yourStatus = "Today's Strain: ${s.strainScore21}/21 (${s.strainTargetPct}% of target) · 7d PAI: $pai7d/100 · Est. VO2 Max: ${vo2MaxEst ?: "--"} ($vo2Label).",
            nextAction = if (pai7d < 100) "Add ${100 - pai7d} more PAI points across your next few rides or workouts to cross 100 PAI." else "Your 7-day PAI is above 100 — keep balancing hard rides with recovery days."
        )
        m["sleep"] = MetricGuide(
            id = "sleep",
            title = "Sleep Score, Debt & Stages",
            plainSummary = "Sleep Performance compares how much you actually slept against your personal Sleep Need (${formatHoursMin(s.sleepNeedMin)}), plus your Sleep Efficiency and restorative Deep + REM share.",
            howToRead = "• Deep sleep repairs muscles & tissue (aim for 15–25%).\n• REM sleep consolidates memory & focus (aim for 20–25%).\n• Sleep Debt tracks whether you ran a surplus or deficit vs your goal.",
            yourStatus = "Last night: ${s.sleepTotalMin?.let { formatHoursMin(it) } ?: "--"} (${s.sleepScore ?: "--"}%) · Efficiency ${s.sleepEfficiencyPct ?: "--"}%.",
            nextAction = "Adjust your personal Sleep Need anytime in the calibration sheet (⚙ button)."
        )
        m["recovery"] = MetricGuide(
            id = "recovery",
            title = "Recovery, HRV & Personal Baselines",
            plainSummary = "Recovery blends HRV (nervous system adaptability), Resting Heart Rate, and Sleep Score against YOUR own 30-day rolling baseline — not generic population averages.",
            howToRead = "• Shaded band on graphs = your normal 25th–75th percentile range.\n• Higher HRV & lower RHR push Recovery up.\n• Watch 4S stress-derived HRV tracks autonomic trends closely alongside RHR.",
            yourStatus = "Recovery ${s.recoveryScore ?: "--"}% · HRV ${s.hrvMs ?: "--"} ms (${s.hrvStatusLabel}) · Trend: ${trend.label}.",
            nextAction = "Log habits in the Journal tab (Late Caffeine, Hard Ride, Magnesium) to see which habits raise or lower your next-day Recovery."
        )
        m["energy"] = MetricGuide(
            id = "energy",
            title = "Energy Bank & Weekly Momentum",
            plainSummary = "Energy Bank starts each morning near your Recovery score and drains smoothly as your heart rate climbs through workouts and daytime stress — just like a body battery.",
            howToRead = "• 70–100%: High reserves, ready for demanding tasks or rides.\n• 35–69%: Steady pacing zone.\n• Under 35%: Running low — avoid late heavy workouts and wind down early.",
            yourStatus = "Current Energy Bank: ${s.energyBank}% · Daily Steps: ${fmtInt(s.steps)} / ${fmtInt(stepGoal)} · Weekly Trend: ${trend.label}.",
            nextAction = trend.detail
        )
        return m
    }

    fun fmtInt(n: Int): String = String.format(java.util.Locale.US, "%,d", n)

    fun formatHoursMin(totalMin: Int): String {
        val h = totalMin / 60
        val m = totalMin % 60
        return if (h > 0) "${h}h ${m}m" else "${m}m"
    }
}
