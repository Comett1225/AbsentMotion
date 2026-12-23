package app.absentmotion.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VulkanProbeTest {
    @Test fun tryingStateRetriesOnlyAfterNonCrashKillUpToLimit() {
        assertEquals(0, VulkanProbe.attemptsOf(null))
        assertEquals(1, VulkanProbe.attemptsOf("trying"))
        assertEquals(2, VulkanProbe.attemptsOf("trying:2"))
        assertTrue(VulkanProbe.canRetry(null, crashed = false, canInspectExit = false))
        assertTrue(VulkanProbe.canRetry("trying", crashed = false, canInspectExit = true))
        assertTrue(VulkanProbe.canRetry("trying:2", crashed = false, canInspectExit = true))
        assertFalse(VulkanProbe.canRetry("trying:3", crashed = false, canInspectExit = true))
        assertFalse(VulkanProbe.canRetry("trying:1", crashed = true, canInspectExit = true))
        assertFalse(VulkanProbe.canRetry("trying:1", crashed = false, canInspectExit = false))
        assertFalse(VulkanProbe.canRetry("ok", crashed = false, canInspectExit = true))
        assertFalse(VulkanProbe.canRetry("bad", crashed = false, canInspectExit = true))
    }
}
