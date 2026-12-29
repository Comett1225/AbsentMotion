package app.absentmotion.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EngineRecoveryTest {
    @Test fun aFailedEngineIsRebuiltEvenWithoutASimulatedLoss() {
        assertTrue(engineRebuildNeeded(failed = true, simulatedLoss = false, capturing = false))
        assertTrue(engineRebuildNeeded(failed = false, simulatedLoss = true, capturing = false))
        assertFalse(engineRebuildNeeded(failed = false, simulatedLoss = true, capturing = true))
        assertFalse(engineRebuildNeeded(failed = false, simulatedLoss = false, capturing = false))
    }

    @Test fun gpuRetryDelayDoublesUpToABound() {
        assertEquals(1000L, gpuRetryDelayMs(0))
        assertEquals(2000L, gpuRetryDelayMs(1))
        assertEquals(4000L, gpuRetryDelayMs(2))
        assertEquals(8000L, gpuRetryDelayMs(3))
        assertEquals(16000L, gpuRetryDelayMs(4))
        assertEquals(32000L, gpuRetryDelayMs(5))
        assertEquals(32000L, gpuRetryDelayMs(6))
        assertEquals(1000L, gpuRetryDelayMs(-1))
    }
}
