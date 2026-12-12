package app.absentmotion.pc

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runSkikoComposeUiTest
import app.absentmotion.R
import app.absentmotion.desk.DeskApp
import app.absentmotion.desk.DeskAppState
import app.absentmotion.desk.Strings
import app.absentmotion.model.Scene
import app.absentmotion.ui.onboarding.ONBOARDING_DONE
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.imageio.ImageIO
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sin

@OptIn(ExperimentalTestApi::class)
class Desk561Test {
    @get:Rule val data = TemporaryFolder()

    private fun writeWav120Bpm(file: File, seconds: Int = 8, rate: Int = 24000) {
        val frames = seconds * rate
        val samples = ShortArray(frames * 2)
        for (b in 0 until seconds * 2) {
            val start = (b * 0.5 * rate + 0.25 * rate).toInt()
            if (start >= frames) break
            val len = minOf((0.14 * rate).toInt(), frames - start)
            for (k in 0 until len) {
                val t = k.toDouble() / rate
                val pitch = 55.0 + 95.0 * exp(-t * 50.0)
                val v = (0.85 * sin(2 * PI * pitch * t) * exp(-t * 16.0) * 32000.0).toInt().coerceIn(-32767, 32767).toShort()
                samples[(start + k) * 2] = v
                samples[(start + k) * 2 + 1] = v
            }
        }
        val dataBytes = samples.size * 2
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        header.put("RIFF".toByteArray())
        header.putInt(36 + dataBytes)
        header.put("WAVE".toByteArray())
        header.put("fmt ".toByteArray())
        header.putInt(16)
        header.putShort(1)
        header.putShort(2)
        header.putInt(rate)
        header.putInt(rate * 4)
        header.putShort(4)
        header.putShort(16)
        header.put("data".toByteArray())
        header.putInt(dataBytes)
        file.outputStream().use { out ->
            out.write(header.array())
            val pcm = ByteBuffer.allocate(dataBytes).order(ByteOrder.LITTLE_ENDIAN)
            for (s in samples) pcm.putShort(s)
            out.write(pcm.array())
        }
    }

    @Test fun videoExportButtonStaysVisibleAtNarrowAndWideWindowSizes() {
        val previousData = System.getProperty("am.data")
        System.setProperty("am.data", data.root.absolutePath)
        try {
            val exportLabel = Strings.get(R.string.export)
            val templateLabel = Strings.get(R.string.also_keep_a_copy_as_a)
            for ((w, h) in listOf(820 to 560, 960 to 660, 1280 to 800)) {
                runSkikoComposeUiTest(size = Size(w.toFloat(), h.toFloat())) {
                    val app = DeskAppState()
                    app.settings.apply { onboarding = ONBOARDING_DONE; tutorialAsk = 0 }
                    val scene = Scene.parse("""<scene width="1080" height="1920" fps="30" totalTime="2000"><shape id="1" startTime="0" endTime="2000" s=".rect"/></scene>""")
                    setContent { DeskApp(app) }
                    runBlocking { app.openNow(app.store.create(scene)); app.engine.awaitEffects() }
                    runOnIdle { app.editor!!.exportOpen = true }
                    waitUntil(timeoutMillis = 10_000) { onAllNodesWithText(templateLabel).fetchSemanticsNodes().isNotEmpty() }
                    val buttons = onAllNodes(hasText(exportLabel) and hasClickAction()).fetchSemanticsNodes()
                    assertTrue("${w}x${h}: no clickable Export button", buttons.isNotEmpty())
                    val b = buttons.last().boundsInRoot
                    assertTrue("${w}x${h}: export button clipped or tiny: $b", b.width >= 90f && b.height >= 32f && b.right <= w.toFloat() + 1f && b.bottom <= h.toFloat() + 1f)
                    onAllNodes(hasText(exportLabel) and hasClickAction()).onLast().assertIsDisplayed()
                    onNodeWithText(templateLabel).assertIsDisplayed()
                    File("build/shots").mkdirs()
                    ImageIO.write(onAllNodes(isRoot()).onFirst().captureToImage().toAwtImage(), "png", File("build/shots/export-$w.png"))
                }
            }
        } finally {
            if (previousData == null) System.clearProperty("am.data") else System.setProperty("am.data", previousData)
        }
    }

    @Test fun beatMarkersButtonOnAudioDetectsAndMarksTrueBeats() {
        val previousData = System.getProperty("am.data")
        System.setProperty("am.data", data.root.absolutePath)
        val wav = data.newFile("beat120.wav")
        writeWav120Bpm(wav, seconds = 8)
        val uri = wav.toURI().toString().replaceFirst("file:/", "file:///")
        try {
            runSkikoComposeUiTest(size = Size(1280f, 800f)) {
                val app = DeskAppState()
                app.settings.apply { onboarding = ONBOARDING_DONE; tutorialAsk = 0 }
                val scene = Scene.parse("""<scene width="1080" height="1920" fps="30" totalTime="8000"><media uri="$uri" filename="beat120.wav" type="audio" duration="8000000"/><audio id="2" startTime="0" endTime="8000" src="$uri"/></scene>""")
                setContent { DeskApp(app) }
                runBlocking { app.openNow(app.store.create(scene)); app.engine.awaitEffects() }
                runOnIdle { app.editor!!.selectedId = 2 }
                val toolTitle = Strings.get(R.string.beat_markers_title)
                waitUntil(timeoutMillis = 10_000) { onAllNodesWithText(toolTitle).fetchSemanticsNodes().isNotEmpty() }
                onNodeWithText(toolTitle).assertIsDisplayed().performClick()
                val applyLabel = Strings.get(R.string.menu_mark_beats)
                val addBeatLabel = Strings.get(R.string.beat_add)
                val autoLabel = Strings.get(R.string.beat_auto_generate)
                val lightLabel = Strings.get(R.string.beat_intensity_light)
                val intenseLabel = Strings.get(R.string.beat_intensity_intense)
                waitUntil(timeoutMillis = 15_000) { onAllNodesWithText("120 BPM", substring = true).fetchSemanticsNodes().isNotEmpty() }
                onNodeWithText(addBeatLabel).assertIsDisplayed()
                onNodeWithText(autoLabel).assertIsDisplayed()
                onNodeWithText(lightLabel).assertIsDisplayed()
                onNodeWithText(intenseLabel).assertIsDisplayed()
                File("build/shots").mkdirs()
                ImageIO.write(onAllNodes(isRoot()).onFirst().captureToImage().toAwtImage(), "png", File("build/shots/beat-markers.png"))
                onAllNodes(hasContentDescription(applyLabel) and hasClickAction()).onFirst().performClick()
                waitUntil(timeoutMillis = 10_000) { app.editor!!.scene.bookmarks.size >= 14 }
                val marks = app.editor!!.scene.bookmarks
                val truth = List(15) { 250 + it * 500 }
                val matched = truth.count { t -> marks.any { abs(it - t) <= 40 } }
                assertTrue("matched $matched/${truth.size} marks=$marks", matched >= 14)
            }
        } finally {
            if (previousData == null) System.clearProperty("am.data") else System.setProperty("am.data", previousData)
        }
    }
}
