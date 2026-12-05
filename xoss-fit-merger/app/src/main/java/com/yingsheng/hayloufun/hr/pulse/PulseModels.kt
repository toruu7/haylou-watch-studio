package com.yingsheng.hayloufun.hr.pulse

/**
 * Compact per-day biometric rollup stored in SQLite (1 row/day, <=180 days).
 * Missing hardware sensors stay null and are never fabricated.
 */
data class DailyBioInput(
    val dateIso: String,
    val hrSamples: List<Int> = emptyList(),
    val sleepTotalMin: Int? = null,
    val sleepDeepMin: Int? = null,
    val sleepRemMin: Int? = null,
    val sleepAwakeMin: Int? = null,
    val sleepTimeInBedMin: Int? = null,
    val rhrBpm: Double? = null,
    val hrvRmssdMs: Double? = null,
    val hrvIsEstimated: Boolean = false,
    val spo2Pct: Double? = null,
    val respiratoryRate: Double? = null,
    val skinTempDeltaC: Double? = null,
    val steps: Int = 0,
    val workoutMinutes: Int = 0,
    val workoutsCount: Int = 0,
    val latestHrBpm: Int? = null,
    val hourlyHrAvg: List<Int?> = List(24) { null }
)

enum class ScoreConfidence {
    FULL,
    ESTIMATED_HRV,
    PARTIAL,
    CALIBRATING
}

data class VitalAlert(
    val metric: String,
    val valueText: String,
    val rangeText: String,
    val status: String // "HIGH" | "LOW"
)

data class WeeklyReviewStats(
    val daysCount: Int,
    val avgRecovery: Int?,
    val recoveryDeltaVsPrev: Int?,
    val avgSleepMin: Int?,
    val sleepDeltaMinVsPrev: Int?,
    val avgStrain21: Double,
    val avgRhr: Int?,
    val avgHrv: Int?,
    val totalSteps: Int,
    val totalWorkoutMin: Int,
    val totalWorkouts: Int
)

data class PulseDailyScore(
    val dateIso: String,
    val sleepScore: Int?,             // 0..100
    val sleepNeedMin: Int,            // e.g. 480
    val sleepDebtMin: Int?,           // negative = deficit, positive = surplus
    val sleepEfficiencyPct: Int?,     // 0..100
    val recoveryScore: Int?,          // 1..99
    val strainScore21: Double,        // 0.0..21.0
    val strainTargetPct: Int,         // 0..160% of daily target midpoint
    val strainTargetLowPct: Int,      // e.g. 85
    val strainTargetHighPct: Int,     // e.g. 115
    val moderateMinRemaining: Int,    // coaching estimate to reach target low
    val rhrBpm: Int?,
    val hrvMs: Int?,
    val hrvIsEstimated: Boolean,
    val hrvStatusLabel: String,       // "BALANCED" | "UNBALANCED" | "LOW" | "ESTIMATED" | "CALIBRATING"
    val spo2Pct: Int?,
    val respiratoryRate: Double?,
    val skinTempDeltaC: Double?,
    val stressScore: Int?,            // 0..100
    val stressLabel: String,          // "LOW" | "MEDIUM" | "HIGH" | "--"
    val energyBank: Int,              // 5..100
    val hourlyEnergyCurve: List<Int>, // 24 hourly points (5..100)
    val pulseAgeDeltaYrs: Double?,    // -5.0..+5.0
    val confidence: ScoreConfidence,
    val baselineDaysUsed: Int,
    val baselineRhr: Double?,
    val baselineRhrLow: Double?,
    val baselineRhrHigh: Double?,
    val baselineHrvLow: Double?,
    val baselineHrvHigh: Double?,
    val baselineSleepMin: Double?,
    val healthAlerts: List<VitalAlert>,
    val latestHrBpm: Int?,
    val minHrBpm: Int?,
    val maxHrBpm: Int?,
    val steps: Int,
    val workoutMinutes: Int,
    val workoutsCount: Int,
    val sleepTotalMin: Int?,
    val sleepDeepMin: Int?,
    val sleepRemMin: Int?,
    val sleepAwakeMin: Int?,
    val hourlyHrAvg: List<Int?>,
    val hrZonePct: List<Int>          // 5 HR zones Z1..Z5 (% of HR samples)
)

data class JournalTagDef(
    val id: String,
    val label: String,
    val category: String
)

data class JournalCorrelation(
    val tagId: String,
    val label: String,
    val loggedDays: Int,
    val avgRecoveryWith: Double,
    val avgRecoveryWithout: Double,
    val deltaPct: Int
)

object DefaultJournalTags {
    val ALL: List<JournalTagDef> = listOf(
        JournalTagDef("caffeine_late", "Late Caffeine", "Nutrition"),
        JournalTagDef("late_meal", "Late Meal", "Nutrition"),
        JournalTagDef("alcohol", "Alcohol", "Nutrition"),
        JournalTagDef("hydration", "2L+ Water", "Nutrition"),
        JournalTagDef("hard_ride", "Hard Ride", "Training"),
        JournalTagDef("strength", "Strength", "Training"),
        JournalTagDef("rest_day", "Rest Day", "Training"),
        JournalTagDef("stretching", "Stretching", "Recovery"),
        JournalTagDef("magnesium", "Magnesium", "Recovery"),
        JournalTagDef("nap", "Daytime Nap", "Recovery"),
        JournalTagDef("high_stress", "High Stress", "Mind"),
        JournalTagDef("late_screen", "Late Screen", "Mind")
    )
}
