package app.absentmotion.pc

import android.net.Uri
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.*
import androidx.compose.ui.unit.Density
import app.absentmotion.audio.DeskOutput
import app.absentmotion.desk.DeskApp
import app.absentmotion.desk.DeskAppState
import app.absentmotion.model.Scene
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.math.log10

@OptIn(ExperimentalTestApi::class)
class DeskMeterTest {
    private val shots = File("build/ui-shots/meter-desk").also { it.mkdirs() }

    private fun scene(vararg layers: Pair<String, Float>) = """<?xml version='1.0' encoding='UTF-8' ?>
<scene title="Meter" width="1920" height="1080" totalTime="4999" fps="30" bgcolor="#ff14161f">
${layers.withIndex().joinToString("\n") { (i, l) -> """  <audio id="${101 + i}" label="Sound ${i + 1}" startTime="0" endTime="4999" src="${l.first}" outTime="5000" mediaFillMode="fill"><gain value="${l.second}" /></audio>""" }}
</scene>"""

    private fun ComposeUiTest.shot(name: String) =
        onAllNodes(isRoot()).onFirst().captureToImage().toAwtImage().also { ImageIO.write(it, "png", shots.resolve("$name.png")) }

    private fun tone(name: String, amplitude: Double): String {
        val file = File("build/meter-media/$name.wav").absoluteFile
        if (!file.exists()) {
            file.parentFile.mkdirs()
            check(ProcessBuilder(app.absentmotion.Judge.ffmpeg, "-nostdin", "-y", "-v", "error", "-f", "lavfi", "-i", "aevalsrc=$amplitude*sin(2*PI*997*t)|$amplitude*sin(2*PI*997*t):s=48000:d=6", "-c:a", "pcm_f32le", file.path).start().waitFor() == 0)
        }
        return file.path
    }

    private fun judge(inputs: List<String>, mix: String = ""): Pair<Double, Double> {
        val p = ProcessBuilder(listOf(app.absentmotion.Judge.ffmpeg, "-nostdin", "-hide_banner") + inputs + listOf("-filter_complex", mix + "astats=measure_perchannel=none,ebur128=peak=true", "-f", "null", "-")).redirectErrorStream(true).start()
        val log = p.inputStream.bufferedReader().readText()
        p.waitFor()
        val sample = Regex("Peak level dB: (-?[0-9.]+)").findAll(log).last().groupValues[1].toDouble()
        val truePeak = Regex("True peak:\\s+Peak:\\s+(-?[0-9.]+) dBFS").find(log)!!.groupValues[1].toDouble()
        return sample to truePeak
    }

    private fun shown(db: Double) = String.format(java.util.Locale.ROOT, "%.1f", db).replace('-', '−')

    @Test fun theMeterStaysPutWhilePlaybackStartsAndStops() {
        System.setProperty("am.data", File("build/meter-steady-data").also { it.deleteRecursively(); it.mkdirs() }.absolutePath)
        runSkikoComposeUiTest(size = Size(2560f, 1600f), density = Density(2f)) {
            val app = DeskAppState()
            setContent { DeskApp(app) }
            val state = runBlocking { app.openNow(app.store.create(Scene.parse(scene())))!! }
            waitUntil(timeoutMillis = 30_000) { app.engine.frame != null }
            runOnIdle { state.selectedId = null }
            mainClock.advanceTimeBy(1000)
            mainClock.autoAdvance = false
            val mix = state.engine.audio!!.mix
            fun look(name: String): String {
                val node = onNodeWithContentDescription("Master level").getUnclippedBoundsInRoot()
                val image = shot(name)
                val y = ((node.top + (node.bottom - node.top) / 3).value * 2).toInt()
                val from = (node.left.value * 2).toInt()
                val background = image.getRGB(from, y)
                val bars = (from until (node.right.value * 2).toInt()).filter { image.getRGB(it, y) != background }
                return "${node.left}..${node.right} bars $bars"
            }
            val still = look("steady-0-stopped")
            for ((n, level) in listOf(0.5f, 0.9f, 0.03f, 0.07f, 0.2f, 0.004f).withIndex()) {
                runOnIdle { state.playing = true }
                repeat(4) { mix.measure(FloatArray(1024) { if (it % 2 == 0) level else -level * 0.7f }, 512); mainClock.advanceTimeByFrame() }
                assertEquals("playing ${shown(20 * log10(level.toDouble()))}", still, look("steady-${n + 1}-playing"))
                onAllNodesWithText(shown(20 * log10(level.toDouble()))).assertCountEquals(1)
                runOnIdle { state.playing = false }
                repeat(3) { mainClock.advanceTimeByFrame() }
                assertEquals("stopped after $level", still, look("steady-${n + 1}-stopped"))
                onAllNodesWithText(shown(20 * log10(level.toDouble()))).assertCountEquals(1)
            }
            runBlocking { app.closeEditor() }
        }
    }

    @Test fun theNumberIsTheTruePeakOfWhatIsHeardAndStaysAfterStopping() {
        System.setProperty("am.data", File("build/meter-level-data").also { it.deleteRecursively(); it.mkdirs() }.absolutePath)
        val loud = tone("sine-6", 0.5)
        val quiet = tone("sine-12", 0.25)
        val (loudPeak, loudTrue) = judge(listOf("-i", loud))
        assertEquals(-6.02, loudPeak, 0.01)
        assertEquals(-6.0, loudTrue, 0.1)
        val (mixedPeak, _) = judge(listOf("-i", loud, "-i", quiet), "[0]volume=0.5[a];[a][1]amix=inputs=2:normalize=0,")
        assertEquals(-6.02, mixedPeak, 0.01)
        val heard = java.io.ByteArrayOutputStream()
        DeskOutput.capture = { block, frames -> synchronized(heard) { val b = ByteBuffer.allocate(frames * 8).order(ByteOrder.LITTLE_ENDIAN); for (i in 0 until 2 * frames) b.putFloat(block[i]); heard.write(b.array()) } }
        try {
            runSkikoComposeUiTest(size = Size(1280f, 800f)) {
                val app = DeskAppState()
                setContent { DeskApp(app) }
                val state = runBlocking { app.openNow(app.store.create(Scene.parse(scene(Uri.fromFile(File(loud)).toString() to 0.5f, Uri.fromFile(File(quiet)).toString() to 1f))))!! }
                waitUntil(timeoutMillis = 30_000) { app.engine.frame != null }
                runOnIdle { state.selectedId = null }
                mainClock.advanceTimeBy(1000)
                onAllNodesWithText("−∞").assertCountEquals(1)
                shot("level-before")
                mainClock.autoAdvance = false
                runOnIdle { state.frame = 15; state.playing = true }
                repeat(60) { mainClock.advanceTimeByFrame(); Thread.sleep(25) }
                shot("level-playing")
                runOnIdle { state.playing = false }
                repeat(40) { mainClock.advanceTimeByFrame(); Thread.sleep(10) }
                shot("level-stopped")
                val bytes = synchronized(heard) { heard.toByteArray() }
                assertTrue("sound was heard", bytes.size > 48_000)
                val file = File("build/meter-media/heard.raw").also { it.writeBytes(bytes) }
                val (heardPeak, heardTrue) = judge(listOf("-f", "f32le", "-ar", DeskOutput.nativeRate.toString(), "-ac", "2", "-i", file.path))
                println("ffmpeg: sources $loudPeak, mix $mixedPeak, heard sample peak $heardPeak, true peak $heardTrue")
                assertEquals(-6.02, heardPeak, 0.05)
                assertEquals(-6.0, heardTrue, 0.1)
                onAllNodesWithText("−6.0").assertCountEquals(1)
                runBlocking { app.closeEditor() }
            }
        } finally {
            DeskOutput.capture = null
        }
    }

    @Test fun theMuteButtonSitsRightOfZoomInAndSilencesOnlyTheSpeakers() {
        System.setProperty("am.data", File("build/meter-mute-data").also { it.deleteRecursively(); it.mkdirs() }.absolutePath)
        val loud = Uri.fromFile(File(tone("sine-6", 0.5))).toString()
        var heard = 0f
        var blocks = 0
        DeskOutput.capture = { block, frames -> synchronized(this) { blocks++; for (i in 0 until 2 * frames) heard = maxOf(heard, abs(block[i])) } }
        try {
            runSkikoComposeUiTest(size = Size(1728f, 1080f)) {
                val app = DeskAppState()
                setContent { DeskApp(app) }
                val id = app.store.create(Scene.parse(scene(loud to 1f)))
                var state = runBlocking { app.openNow(id)!! }
                waitUntil(timeoutMillis = 30_000) { app.engine.frame != null }
                runOnIdle { state.selectedId = null }
                mainClock.advanceTimeBy(1000)
                val mute = onNodeWithContentDescription("Mute sound").getUnclippedBoundsInRoot()
                val zoomIn = onNodeWithContentDescription("Zoom in").getUnclippedBoundsInRoot()
                val zoomOut = onNodeWithContentDescription("Zoom out").getUnclippedBoundsInRoot()
                val fit = onAllNodesWithText("100%").onLast().getUnclippedBoundsInRoot()
                assertEquals("just right of the +", zoomIn.right.value, mute.left.value, 0.5f)
                assertTrue("the zoom value between - and +", zoomOut.right.value <= fit.left.value && fit.right.value <= zoomIn.left.value)
                assertEquals("same row", zoomIn.top.value, mute.top.value, 0.5f)
                fun play(name: String): Pair<Float, Int> {
                    synchronized(this) { heard = 0f; blocks = 0 }
                    mainClock.autoAdvance = false
                    runOnIdle { state.frame = 15; state.playing = true }
                    repeat(50) { mainClock.advanceTimeByFrame(); Thread.sleep(25) }
                    shot(name)
                    runOnIdle { state.playing = false }
                    repeat(10) { mainClock.advanceTimeByFrame() }
                    mainClock.autoAdvance = true
                    mainClock.advanceTimeBy(300)
                    return synchronized(this) { heard to blocks }
                }
                onNodeWithContentDescription("Mute sound").performClick()
                mainClock.advanceTimeBy(300)
                assertTrue(state.engine.audio!!.muted)
                val (silent, silentBlocks) = play("mute-on-playing")
                assertTrue("playback ran", silentBlocks > 20)
                assertEquals("nothing reaches the speakers", 0f, silent, 0f)
                onAllNodesWithText("−6.0").assertCountEquals(1)
                onNodeWithContentDescription("Mute sound").performClick()
                mainClock.advanceTimeBy(300)
                val (loudest, _) = play("mute-off-playing")
                assertEquals("sound is back", 0.5f, loudest, 0.01f)
                onNodeWithContentDescription("Mute sound").performClick()
                mainClock.advanceTimeBy(300)
                assertTrue(state.engine.audio!!.muted)
                runBlocking { app.closeEditor() }
                mainClock.advanceTimeBy(300)
                assertTrue("closing the project unmutes", !app.engine.audio!!.muted)
                state = runBlocking { app.openNow(id)!! }
                mainClock.advanceTimeBy(1000)
                assertTrue("a project opens unmuted", !state.engine.audio!!.muted)
                runBlocking { app.closeEditor() }
            }
        } finally {
            DeskOutput.capture = null
        }
    }
}
