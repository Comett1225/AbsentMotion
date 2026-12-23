package app.absentmotion.pc

import android.content.Desk
import app.absentmotion.engine.EngineThread
import app.absentmotion.export.ExportDebug
import app.absentmotion.export.ExportError
import app.absentmotion.export.ExportSettings
import app.absentmotion.export.exportSize
import app.absentmotion.export.frameCount
import app.absentmotion.export.frameTimeMs
import app.absentmotion.model.Scene
import app.absentmotion.pc.engine.DesktopNative
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

class DeskFrameRecoveryTest {
    @Test fun aFrameThatCannotBeReadBackIsDrawnAgainAndALostGraphicsCardIsReplaced() = runBlocking {
        val repo = File("..").canonicalFile
        val scene = Scene.parse(repo.resolve("testdata/scenes/media.xml").readText().replace(Regex("totalTime=\"\\d+\""), "totalTime=\"333\"")
            .replace("\"testdata/", "\"" + repo.resolve("testdata").toURI().toString().replaceFirst("file:/", "file:///") + "/"))
        val s = ExportSettings(360, 30)
        val (w, h) = exportSize(scene, s.shortSide, even = true)
        val frames = frameCount(scene, s.fps)
        val engine = EngineThread(0xff000000.toInt(), Desk.context)
        try {
            engine.effects.first { it.definitions.isNotEmpty() }
            val waited = ArrayList<ByteArray>()
            engine.exportSession(scene.toXml(), s.smoothing, s.fps) {
                for (k in 0 until frames) waited += ByteArray(w * h * 4).also { assertTrue(stillInto(frameTimeMs(scene, s.fps, k), w, h, it)) }
            }
            val ahead = ArrayList<ByteArray>()
            ExportDebug.lostReads.set(2)
            engine.exportSession(scene.toXml(), s.smoothing, s.fps) {
                val buffer = ByteArray(w * h * 4)
                for (k in 0 until frames) {
                    assertEquals("frame $k", if (k == 0) 0 else 1, frameInto(frameTimeMs(scene, s.fps, k), w, h, buffer))
                    if (k > 0) ahead += buffer.copyOf()
                }
                assertEquals(1, lastFrameInto(buffer))
                ahead += buffer.copyOf()
            }
            assertEquals(0, ExportDebug.lostReads.get())
            for (k in 0 until frames) assertTrue("frame $k is not the same picture", waited[k].contentEquals(ahead[k]))
            val renewed = ArrayList<ByteArray>()
            engine.exportSession(scene.toXml(), s.smoothing, s.fps) {
                val buffer = ByteArray(w * h * 4)
                for (k in 0 until frames) {
                    if (k == 4) { engine.simulateGpuLoss = true; ExportDebug.lostReads.set(1) }
                    assertEquals("frame $k", if (k == 0) 0 else 1, frameInto(frameTimeMs(scene, s.fps, k), w, h, buffer))
                    if (k > 0) renewed += buffer.copyOf()
                }
                assertEquals(1, lastFrameInto(buffer))
                renewed += buffer.copyOf()
            }
            assertEquals(1, engine.generation)
            for (k in 0 until frames) assertTrue("frame $k after the new engine is not the same picture", waited[k].contentEquals(renewed[k]))

            val picture = repo.resolve("testdata/media/test-image.jpg").toURI().toString().replaceFirst("file:/", "file:///")
            engine.setScene(Scene.parse("""<scene width="320" height="240" fps="30" totalTime="999" bgcolor="#ff000000"><media uri="$picture" type="image/jpeg"/>
                <shape id="1" startTime="0" endTime="999" fillType="media" mediaFillMode="fill" s=".rect" fillImage="$picture"><transform><location value="160,120,0"/></transform>
                <property name="size" type="vec2" value="200,150"/></shape></scene>"""))
            engine.awaitMedia()
            val before = engine.previewForTest(320, 240)
            assertTrue(before != null && before.any { it.toInt() != 0 && it.toInt() != -1 })
            engine.simulateGpuLoss = true
            var same = false
            for (i in 0 until 100) {
                same = engine.previewForTest(320, 240)?.contentEquals(before) == true
                if (same && engine.generation > 1) break
                delay(50)
            }
            assertEquals(2, engine.generation)
            assertTrue("the new engine draws the project as before", same)

            val gpu = DesktopNative.gpuState() == 1
            engine.simulateGpuLoss = true
            var drawn: ByteArray? = null
            for (i in 0 until 100) {
                drawn = engine.previewForTest(320, 240)
                if (engine.generation > 2 && drawn != null && drawn.any { it.toInt() != 0 && it.toInt() != -1 }) break
                delay(50)
            }
            assertEquals(3, engine.generation)
            if (gpu) assertEquals("a second lost graphics card within a minute moves the preview to the processor", 0, DesktopNative.gpuState())
            assertTrue("the processor draws the project", drawn != null && drawn.any { it.toInt() != 0 && it.toInt() != -1 })
        } finally {
            app.absentmotion.engine.GpuGuard.useProcessor(false)
            ExportDebug.lostReads.set(0)
            engine.close()
        }
    }

    @Test fun aFrameTheGraphicsCardCannotDrawAgainIsDrawnOnTheProcessor() = runBlocking {
        val repo = File("..").canonicalFile
        val scene = Scene.parse(repo.resolve("testdata/scenes/media.xml").readText().replace(Regex("totalTime=\"\\d+\""), "totalTime=\"333\"")
            .replace("\"testdata/", "\"" + repo.resolve("testdata").toURI().toString().replaceFirst("file:/", "file:///") + "/"))
        val s = ExportSettings(360, 30)
        val (w, h) = exportSize(scene, s.shortSide, even = true)
        val frames = frameCount(scene, s.fps)
        val engine = EngineThread(0xff000000.toInt(), Desk.context)
        try {
            engine.effects.first { it.definitions.isNotEmpty() }
            val waited = ArrayList<ByteArray>()
            engine.exportSession(scene.toXml(), s.smoothing, s.fps) {
                for (k in 0 until frames) waited += ByteArray(w * h * 4).also { assertTrue(stillInto(frameTimeMs(scene, s.fps, k), w, h, it)) }
            }
            assumeTrue(DesktopNative.gpuState() == 1)
            val drawn = ArrayList<ByteArray>()
            engine.exportSession(scene.toXml(), s.smoothing, s.fps) {
                val buffer = ByteArray(w * h * 4)
                for (k in 0 until frames) {
                    if (k == 4) { ExportDebug.lostReads.set(1); ExportDebug.lostDraws.set(1) }
                    assertEquals("frame $k", if (k == 0) 0 else 1, frameInto(frameTimeMs(scene, s.fps, k), w, h, buffer))
                    if (k > 0) drawn += buffer.copyOf()
                    if (k == 4) assertEquals("the export goes on drawing on the processor", 0, DesktopNative.gpuState())
                }
                assertEquals(1, lastFrameInto(buffer))
                drawn += buffer.copyOf()
            }
            for (k in 0 until frames) {
                val apart = waited[k].indices.filter { it % 4 != 3 }.sumOf { kotlin.math.abs((waited[k][it].toInt() and 255) - (drawn[k][it].toInt() and 255)) }.toDouble() / (w * h * 3)
                assertTrue("frame $k drawn on the processor is $apart away from the graphics card's", apart < 4)
            }
            val later = EngineThread(0xff000000.toInt(), Desk.context)
            try {
                later.effects.first { it.definitions.isNotEmpty() }
                later.exportSession(scene.toXml(), s.smoothing, s.fps) { assertTrue(stillInto(frameTimeMs(scene, s.fps, 1), w, h, ByteArray(w * h * 4))) }
                assertEquals("the next export draws on the graphics card again", 1, DesktopNative.gpuState())
            } finally { later.close() }
            engine.exportSession(scene.toXml(), s.smoothing, s.fps) { assertTrue(stillInto(frameTimeMs(scene, s.fps, 1), w, h, ByteArray(w * h * 4))) }
            assertEquals("the same engine draws its next export on the graphics card", 1, DesktopNative.gpuState())
        } finally {
            app.absentmotion.engine.GpuGuard.useProcessor(false)
            ExportDebug.lostReads.set(0)
            ExportDebug.lostDraws.set(0)
            engine.close()
        }
    }

    @Test fun anExportGoesOnTheProcessorEvenAfterAnotherEngineMovedTheAppThere() = runBlocking {
        val repo = File("..").canonicalFile
        val scene = Scene.parse(repo.resolve("testdata/scenes/media.xml").readText().replace(Regex("totalTime=\"\\d+\""), "totalTime=\"333\"")
            .replace("\"testdata/", "\"" + repo.resolve("testdata").toURI().toString().replaceFirst("file:/", "file:///") + "/"))
        val s = ExportSettings(360, 30)
        val (w, h) = exportSize(scene, s.shortSide, even = true)
        val engine = EngineThread(0xff000000.toInt(), Desk.context)
        try {
            engine.effects.first { it.definitions.isNotEmpty() }
            engine.exportSession(scene.toXml(), s.smoothing, s.fps) { assertTrue(stillInto(frameTimeMs(scene, s.fps, 1), w, h, ByteArray(w * h * 4))) }
            assumeTrue(DesktopNative.gpuState() == 1)
            engine.exportSession(scene.toXml(), s.smoothing, s.fps) {
                val buffer = ByteArray(w * h * 4)
                for (k in 0 until frameCount(scene, s.fps)) {
                    if (k == 4) { app.absentmotion.engine.GpuGuard.useProcessor(true); ExportDebug.lostReads.set(1); ExportDebug.lostDraws.set(1) }
                    assertEquals("frame $k", if (k == 0) 0 else 1, frameInto(frameTimeMs(scene, s.fps, k), w, h, buffer))
                }
                assertEquals(1, lastFrameInto(buffer))
            }
        } finally {
            app.absentmotion.engine.GpuGuard.useProcessor(false)
            ExportDebug.lostReads.set(0)
            ExportDebug.lostDraws.set(0)
            engine.close()
        }
    }

    @Test fun aVideoFileThatCannotBeReadStopsTheExportInsteadOfComingOutBlack() = runBlocking {
        val repo = File("..").canonicalFile
        val broken = File("build/frame-recovery").also { it.mkdirs() }.resolve("broken.mp4").apply { writeText("not a video") }
        val scene = Scene.parse(repo.resolve("testdata/scenes/media.xml").readText().replace(Regex("totalTime=\"\\d+\""), "totalTime=\"333\"")
            .replace("\"testdata/media/test-video.mp4\"", "\"" + broken.toURI().toString().replaceFirst("file:/", "file:///") + "\"")
            .replace("\"testdata/", "\"" + repo.resolve("testdata").toURI().toString().replaceFirst("file:/", "file:///") + "/"))
        val s = ExportSettings(360, 30)
        val (w, h) = exportSize(scene, s.shortSide, even = true)
        val engine = EngineThread(0xff000000.toInt(), Desk.context)
        try {
            engine.effects.first { it.definitions.isNotEmpty() }
            val stopped = runCatching { engine.exportSession(scene.toXml(), s.smoothing, s.fps) { frameInto(frameTimeMs(scene, s.fps, 0), w, h, ByteArray(w * h * 4)) } }.exceptionOrNull()
            assertTrue("${stopped?.message}", (stopped as? ExportError)?.message.orEmpty().startsWith("Video is unavailable: test-video.mp4"))
        } finally {
            engine.close()
        }
    }
}
