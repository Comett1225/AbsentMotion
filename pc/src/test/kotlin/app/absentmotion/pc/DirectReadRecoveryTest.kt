package app.absentmotion.pc

import android.content.Desk
import app.absentmotion.engine.EngineThread
import app.absentmotion.export.ExportDebug
import app.absentmotion.export.ExportSettings
import app.absentmotion.export.exportSize
import app.absentmotion.export.frameTimeMs
import app.absentmotion.model.Scene
import app.absentmotion.pc.engine.DesktopNative
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

class DirectReadRecoveryTest {
    @Test fun aDirectReadThatFailsIsDrawnAgainAndThenOnTheProcessor() = runBlocking {
        val repo = File("..").canonicalFile
        val scene = Scene.parse(repo.resolve("testdata/scenes/media.xml").readText().replace(Regex("totalTime=\"\\d+\""), "totalTime=\"333\"")
            .replace("\"testdata/", "\"" + repo.resolve("testdata").toURI().toString().replaceFirst("file:/", "file:///") + "/"))
        val s = ExportSettings(360, 30)
        val (w, h) = exportSize(scene, s.shortSide, even = true)
        val at = frameTimeMs(scene, s.fps, 1)
        val engine = EngineThread(0xff000000.toInt(), Desk.context)
        try {
            engine.effects.first { it.definitions.isNotEmpty() }
            val plain = ByteArray(w * h * 4)
            engine.exportSession(scene.toXml(), s.smoothing, s.fps) { assertTrue(stillInto(at, w, h, plain)) }
            val again = ByteArray(w * h * 4)
            ExportDebug.lostStills.set(1)
            engine.exportSession(scene.toXml(), s.smoothing, s.fps) { assertTrue("frame 0 is drawn again", stillInto(at, w, h, again)) }
            assertEquals(0, ExportDebug.lostStills.get())
            assertTrue(plain.contentEquals(again))
            assumeTrue(DesktopNative.gpuState() == 1)
            val processor = ByteArray(w * h * 4)
            ExportDebug.lostStills.set(1)
            ExportDebug.lostDraws.set(1)
            engine.exportSession(scene.toXml(), s.smoothing, s.fps) {
                assertTrue("the frame is drawn on the processor", stillInto(at, w, h, processor))
                assertEquals(0, DesktopNative.gpuState())
            }
            val apart = plain.indices.filter { it % 4 != 3 }.sumOf { kotlin.math.abs((plain[it].toInt() and 255) - (processor[it].toInt() and 255)) }.toDouble() / (w * h * 3)
            assertTrue("drawn on the processor $apart away", apart < 4)
        } finally {
            app.absentmotion.engine.GpuGuard.useProcessor(false)
            ExportDebug.lostStills.set(0)
            ExportDebug.lostDraws.set(0)
            engine.close()
        }
    }
}
