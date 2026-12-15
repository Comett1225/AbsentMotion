package app.absentmotion.pc

import app.absentmotion.engine.GpuGuard
import app.absentmotion.export.EncoderGuard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class EncoderGuardTest {
    @Test fun crashingEncoderProbeLocksSoftwareForThatVersionAndResetsOnUpdate() {
        val dir = File("build/encoder-guard").also { it.deleteRecursively(); it.mkdirs() }
        assertFalse(EncoderGuard.probed(dir, "5.6.3"))
        assertFalse(EncoderGuard.softwareFor(dir, "5.6.3"))
        EncoderGuard.record(dir, "5.6.3", true)
        assertTrue(EncoderGuard.probed(dir, "5.6.3"))
        assertFalse(EncoderGuard.softwareFor(dir, "5.6.3"))
        EncoderGuard.record(dir, "5.6.3", false)
        assertTrue(EncoderGuard.probed(dir, "5.6.3"))
        assertTrue(EncoderGuard.softwareFor(dir, "5.6.3"))
        assertFalse(EncoderGuard.probed(dir, "5.6.4"))
        assertFalse(EncoderGuard.softwareFor(dir, "5.6.4"))
        File(dir, "encoder-starting").writeText("1")
        assertFalse(EncoderGuard.probed(dir, "5.6.4"))
        assertTrue(EncoderGuard.softwareFor(dir, "5.6.4", probe = null))
        assertTrue(EncoderGuard.softwareFor(dir, "5.6.4"))
    }

    @Test fun environmentVariablesDisableSystemEncoderProbe() {
        assertFalse(EncoderGuard.disabledByEnv { null })
        assertTrue(EncoderGuard.disabledByEnv { if (it == "FFAMP_NO_SYSTEM_ENCODER") "1" else null })
        assertTrue(EncoderGuard.disabledByEnv { if (it == "FFAMP_NO_VAAPI") "1" else null })
    }

    @Test fun crashingEncoderProbeChildNeverTakesTheAppDown() {
        val dir = File("build/encoder-probe").also { it.deleteRecursively(); it.mkdirs() }
        val child = GpuGuard.command(EncoderGuard.PROBE)!!
        assertEquals(EncoderGuard.PROBE, child.last())
        assertEquals(false, GpuGuard.probe(child, dir, 30000, mapOf("AM_ENCODER_PROBE_CRASH" to "1")))
        assertEquals(true, GpuGuard.probe(child, dir, 30000))
    }
}
