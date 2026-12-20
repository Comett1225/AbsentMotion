package app.absentmotion.director

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DirectorAnalysisTest {
    @Test fun estimatesTempoFromPeriodicOnsetEnvelope() {
        val fps = 10f
        val env = FloatArray(100) { i -> if (i % 5 == 0) 1f else 0f }
        val bpm = DirectorAnalysis.estimateBpm(env, fps)
        assertEquals(120f, bpm, 2f)
    }

    @Test fun detectsHistogramShotBoundaries() {
        val h0 = floatArrayOf(1f, 0f, 0f)
        val h1 = floatArrayOf(0.95f, 0.05f, 0f)
        val h2 = floatArrayOf(0f, 0f, 1f)
        val cuts = DirectorAnalysis.detectShotBoundaries(listOf(h0, h1, h2), threshold = 0.35f)
        assertEquals(listOf(2), cuts)
    }

    @Test fun scoresSegmentsInUnitRange() {
        val score = DirectorAnalysis.scoreSegment(0.8f, 0.5f, 0.1f, 0.64f)
        assertTrue(score.total in 0.7f..0.9f)
    }
}
