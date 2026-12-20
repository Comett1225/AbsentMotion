package app.absentmotion.ai

import app.absentmotion.export.ThermalLevel
import org.junit.Assert.assertEquals
import org.junit.Test

class AiThermalPauseTest {
    @Test fun hotPausesHalfTheFrameWork() {
        assertEquals(150L, aiThermalPauseMs(ThermalLevel.Hot, 300_000_000L))
        assertEquals(0L, aiThermalPauseMs(ThermalLevel.Hot, 0L))
    }

    @Test fun hotPauseIsCappedAtTwoSeconds() {
        assertEquals(2_000L, aiThermalPauseMs(ThermalLevel.Hot, 10_000_000_000L))
    }

    @Test fun otherLevelsDoNotPausePerFrame() {
        assertEquals(0L, aiThermalPauseMs(ThermalLevel.Normal, 1_000_000_000L))
        assertEquals(0L, aiThermalPauseMs(ThermalLevel.Warm, 1_000_000_000L))
        assertEquals(0L, aiThermalPauseMs(ThermalLevel.Critical, 1_000_000_000L))
    }
}
