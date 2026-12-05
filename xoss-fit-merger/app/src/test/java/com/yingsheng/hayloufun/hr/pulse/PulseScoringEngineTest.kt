package com.yingsheng.hayloufun.hr.pulse

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PulseScoringEngineTest {

    private fun makeBaselineDays(count: Int, rhr: Double = 58.0, hrv: Double? = 62.0): List<DailyBioInput> {
        return (1..count).map { i ->
            val day = String.format("2026-11-%02d", i)
            DailyBioInput(
                dateIso = day,
                hrSamples = List(60) { 62 + (it % 25) },
                sleepTotalMin = 440 + (i % 3) * 15,
                sleepDeepMin = 90,
                sleepRemMin = 95,
                sleepAwakeMin = 25,
                sleepTimeInBedMin = 475,
                rhrBpm = rhr + ((i % 3) - 1),
                hrvRmssdMs = hrv?.let { it + ((i % 5) - 2) * 2.0 },
                spo2Pct = 98.0,
                steps = 7500,
                workoutMinutes = 35
            )
        }
    }

    @Test
    fun coldStartReturnsCalibratingWithValidFallbackScores() {
        val day = DailyBioInput(
            dateIso = "2026-12-01",
            hrSamples = List(40) { 64 + (it % 20) },
            sleepTotalMin = 450,
            rhrBpm = 58.0,
            steps = 6000
        )
        val score = PulseScoringEngine.scoreDay(day, emptyList())
        assertEquals(ScoreConfidence.CALIBRATING, score.confidence)
        assertNotNull(score.sleepScore)
        assertNotNull(score.recoveryScore)
        assertTrue(score.recoveryScore!! in 1..99)
        assertTrue(score.healthAlerts.isEmpty())
    }

    @Test
    fun watch4sPartialSensorsNeverFabricateSkinTempOrRespRate() {
        val prior = makeBaselineDays(15, rhr = 58.0, hrv = null)
        val today = DailyBioInput(
            dateIso = "2026-11-16",
            hrSamples = List(80) { 65 + (it % 30) },
            sleepTotalMin = 460,
            sleepDeepMin = 95,
            sleepRemMin = 90,
            rhrBpm = 56.0,
            hrvRmssdMs = null,
            spo2Pct = 98.0,
            respiratoryRate = null,
            skinTempDeltaC = null,
            steps = 8200
        )
        val score = PulseScoringEngine.scoreDay(today, prior)
        assertEquals(ScoreConfidence.ESTIMATED_HRV, score.confidence)
        assertNotNull(score.hrvMs)
        assertTrue(score.hrvIsEstimated)
        assertNull(score.skinTempDeltaC)
        assertNull(score.respiratoryRate)
        assertNotNull(score.recoveryScore)
        assertTrue(score.recoveryScore!! >= 55)
        assertTrue(score.healthAlerts.isEmpty())
    }

    @Test
    fun fullBaselineDetectsOutOfRangeVitalsAndDropsRecovery() {
        val prior = makeBaselineDays(20, rhr = 56.0, hrv = 68.0)
        val sickDay = DailyBioInput(
            dateIso = "2026-11-21",
            hrSamples = List(60) { 82 },
            sleepTotalMin = 300,
            rhrBpm = 72.0,
            hrvRmssdMs = 34.0,
            spo2Pct = 92.0,
            steps = 2000
        )
        val score = PulseScoringEngine.scoreDay(sickDay, prior)
        assertEquals(ScoreConfidence.FULL, score.confidence)
        assertTrue("Expected low recovery, got ${score.recoveryScore}", score.recoveryScore!! <= 40)
        assertEquals(3, score.healthAlerts.size)
        assertEquals(30, score.strainTargetLowPct)
        assertEquals(60, score.strainTargetHighPct)
    }

    @Test
    fun strainIncreasesLogarithmicallyWithHardCyclingWorkout() {
        val restDay = DailyBioInput(
            dateIso = "2026-12-01",
            hrSamples = List(60) { 62 },
            rhrBpm = 58.0,
            steps = 1500,
            workoutMinutes = 0
        )
        val hardRide = DailyBioInput(
            dateIso = "2026-12-02",
            hrSamples = List(60) { 65 } + List(90) { 162 },
            rhrBpm = 58.0,
            steps = 9000,
            workoutMinutes = 90,
            workoutsCount = 1
        )
        val restScore = PulseScoringEngine.scoreDay(restDay, emptyList(), maxHr = 190)
        val rideScore = PulseScoringEngine.scoreDay(hardRide, emptyList(), maxHr = 190)
        assertTrue("Hard ride strain (${rideScore.strainScore21}) must exceed rest (${restScore.strainScore21})",
            rideScore.strainScore21 > restScore.strainScore21 + 6.0)
        assertTrue(rideScore.strainScore21 <= 21.0)
        assertTrue(rideScore.energyBank < restScore.energyBank)
    }

    @Test
    fun journalCorrelatorComputesNextDayRecoveryDeltaAndGuardsSmallSamples() {
        val days = (1..10).map { i ->
            val bad = (i == 2 || i == 4 || i == 6 || i == 8)
            DailyBioInput(
                dateIso = String.format("2026-11-%02d", i),
                sleepTotalMin = if (bad) 310 else 470,
                rhrBpm = if (bad) 69.0 else 55.0,
                hrvRmssdMs = if (bad) 38.0 else 72.0
            )
        }
        val scores = PulseScoringEngine.scoreTimeline(days)
        val tags = mapOf(
            "2026-11-01" to setOf("alcohol"),
            "2026-11-03" to setOf("alcohol"),
            "2026-11-05" to setOf("alcohol"),
            "2026-11-07" to setOf("alcohol"),
            "2026-11-02" to setOf("magnesium") // only 1 day -> must be filtered out (<3)
        )
        val corrs = PulseScoringEngine.computeJournalCorrelations(scores, tags)
        assertEquals(1, corrs.size)
        assertEquals("alcohol", corrs[0].tagId)
        assertTrue("Alcohol should show negative next-day recovery delta, got ${corrs[0].deltaPct}",
            corrs[0].deltaPct < -10)
    }
}
