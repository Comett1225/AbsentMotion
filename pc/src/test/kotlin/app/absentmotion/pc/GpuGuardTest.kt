package app.absentmotion.pc

import app.absentmotion.desk.DeskOs
import app.absentmotion.engine.GpuGuard
import app.absentmotion.engine.NativeEngine
import app.absentmotion.library.CrashLogs
import app.absentmotion.pc.engine.DesktopNative
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class GpuGuardTest {
    @Test fun graphicsSetupThatFailsTwiceInARowKeepsTheCpuWhileAProbeTimeoutAloneNeverLocksItAndSettingsCanTurnTheGraphicsCardBackOn() {
        val dir = File("build/gpu-guard").also { it.deleteRecursively(); it.mkdirs() }
        val starting = File(dir, "gpu-starting")
        repeat(3) { assertEquals(false to false, GpuGuard.softwareFor(dir, "5.4.4", probe = null)) }
        GpuGuard.record(dir, "5.4.4", true)
        starting.writeText("1")
        assertFalse(GpuGuard.probed(dir, "5.4.4"))
        assertEquals(false to false, GpuGuard.softwareFor(dir, "5.4.4", probe = true))
        assertEquals(true to true, GpuGuard.softwareFor(dir, "5.4.4", probe = true))
        starting.delete()
        assertTrue(GpuGuard.probed(dir, "5.4.4"))
        assertEquals(true to false, GpuGuard.softwareFor(dir, "5.4.4"))
        GpuGuard.allow(true, dir, "5.4.4")
        assertFalse(GpuGuard.probed(dir, "5.4.4"))
        assertEquals(false to false, GpuGuard.softwareFor(dir, "5.4.4"))
        starting.writeText("1")
        assertEquals(true to true, GpuGuard.softwareFor(dir, "5.4.4", probe = null))
        starting.delete()
        assertEquals(false to false, GpuGuard.softwareFor(dir, "5.4.4", probe = null))
        starting.writeText("1")
        assertEquals(true to true, GpuGuard.softwareFor(dir, "5.4.4", probe = null))
        starting.delete()
        assertEquals(true to false, GpuGuard.softwareFor(dir, "5.4.4"))
        GpuGuard.allow(true, dir, "5.4.4")
        assertEquals(false to false, GpuGuard.softwareFor(dir, "5.4.4"))
        GpuGuard.allow(false, dir, "5.4.4")
        assertEquals(true to false, GpuGuard.softwareFor(dir, "5.4.4"))
    }

    @Test fun theProbeResultIsKeptForOneVersion() {
        val dir = File("build/gpu-record").also { it.deleteRecursively(); it.mkdirs() }
        assertFalse(GpuGuard.probed(dir, "5.3.3"))
        GpuGuard.record(dir, "5.3.3", true)
        assertTrue(GpuGuard.probed(dir, "5.3.3"))
        assertEquals(false to false, GpuGuard.softwareFor(dir, "5.3.3"))
        GpuGuard.record(dir, "5.3.4", false)
        assertTrue(GpuGuard.probed(dir, "5.3.4"))
        assertFalse(GpuGuard.probed(dir, "5.3.3"))
        assertEquals(true to false, GpuGuard.softwareFor(dir, "5.3.4"))
        assertFalse(GpuGuard.probed(dir, "5.3.5"))
        assertEquals(false to false, GpuGuard.softwareFor(dir, "5.3.5"))
    }

    @Test fun probeClearsInheritedJpackageLauncherMarker() {
        val env = linkedMapOf("_JPACKAGE_LAUNCHER" to "12345", "DISPLAY" to ":0")
        GpuGuard.probeEnvironment(env, mapOf("AM_GPU_PROBE_CRASH" to "1"))
        assertFalse("_JPACKAGE_LAUNCHER" in env)
        assertEquals(":0", env["DISPLAY"])
        assertEquals("1", env["AM_GPU_PROBE_CRASH"])
    }

    @Test fun aProbeChildThatCrashesHangsOrCannotStartNeverTakesTheAppDown() {
        val dir = File("build/gpu-probe").also { it.deleteRecursively(); it.mkdirs() }
        assertEquals(null, GpuGuard.probe(listOf(File(dir, "missing").absolutePath, GpuGuard.PROBE), dir, 2000))
        if (!DeskOs.windows) {
            val started = System.nanoTime()
            assertEquals(null, GpuGuard.probe(listOf("sleep", "30"), dir, 300))
            assertTrue(System.nanoTime() - started < 5_000_000_000L)
        }
        val child = GpuGuard.command()!!
        assertEquals(GpuGuard.PROBE, child.last())
        assertEquals(false, GpuGuard.probe(child, dir, 30000, mapOf("AM_GPU_PROBE_CRASH" to "1")))
        assertTrue(dir.listFiles().orEmpty().any { it.name.startsWith("hs_err") })
        assertEquals(true, GpuGuard.probe(child, dir, 30000))
    }

    @Test fun theEngineTellsCrashLogsWhichGpuItPicked() {
        NativeEngine().use {
            val picked = if (DesktopNative.gpuState() == 1) DesktopNative.gpuName() else "none, drawing on the CPU"
            assertTrue(picked.isNotBlank())
            assertEquals(picked, CrashLogs.gpu)
        }
    }
}
