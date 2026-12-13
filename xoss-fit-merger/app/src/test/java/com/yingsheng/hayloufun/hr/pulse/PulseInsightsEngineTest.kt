package com.yingsheng.hayloufun.hr.pulse

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PulseInsightsEngineTest {

    private fun makeDay(iso: String, rhr: Double, sleepMin: Int, steps: Int, workoutMin: Int, avgHr: Int): DailyBioInput {
        val hrs = List(60) { i -> if (i < 15) rhr.toInt() else avgHr }
        return DailyBioInput(
            dateIso = iso,
            hrSamples = hrs,
            sleepTotalMin = sleepMin,
            sleepDeepMin = (sleepMin * 0.22).toInt(),
            sleepRemMin = (sleepMin * 0.22).toInt(),
            sleepAwakeMin = 18,
            sleepTimeInBedMin = sleepMin + 18,
            rhrBpm = rhr,
            spo2Pct = 98.0,
            steps = steps,
            workoutMinutes = workoutMin,
            workoutsCount = if (workoutMin > 0) 1 else 0
        )
    }

    @Test
    fun generatesPlainEnglishCoachBulletsGoalsPaiVo2AndGuides() {
        val days = (1..14).map { d ->
            val iso = String.format("2026-12-%02d", d)
            // Improving trend: week 2 has lower RHR and longer sleep than week 1
            if (d <= 7) makeDay(iso, rhr = 64.0, sleepMin = 400, steps = 5200, workoutMin = 20, avgHr = 110)
            else makeDay(iso, rhr = 55.0, sleepMin = 490, steps = 9500, workoutMin = 55, avgHr = 138)
        }
        val scores = PulseScoringEngine.scoreTimeline(days, maxHr = 190, sleepNeedTargetMin = 480)
        val latest = scores.last()

        val ins = PulseInsightsEngine.buildInsights(latest, scores, stepGoal = 8000, userMaxHr = 190)

        assertEquals(3, ins.bullets.size)
        assertTrue(ins.bullets[0].startsWith("Recovery:"))
        assertTrue(ins.bullets[1].startsWith("Sleep:"))
        assertEquals(4, ins.goals.size)
        assertTrue(ins.goals.first { it.id == "steps" }.pct >= 100)
        assertTrue(ins.pai7d > 50)
        assertNotNull(ins.vo2MaxEst)
        assertTrue(ins.vo2MaxEst!! in 35..70)
        assertEquals(PulseInsightsEngine.VerdictTone.POSITIVE, ins.trendVerdict.tone)
        assertTrue(ins.trendVerdict.label.contains("Improving"))

        // All 6 tap-to-explain (?) guides must be populated
        for (k in listOf("overview", "hr", "strain", "sleep", "recovery", "energy")) {
            val g = ins.guides[k]
            assertNotNull("Missing metric guide $k", g)
            assertTrue(g!!.plainSummary.length > 20)
        }
    }
}
