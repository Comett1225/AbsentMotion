package app.absentmotion.pc

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runSkikoComposeUiTest
import app.absentmotion.desk.DeskAppState
import app.absentmotion.editor.MultiSelect
import app.absentmotion.editor.jumpAlong
import app.absentmotion.model.Scene
import app.absentmotion.ui.editor.DeskTimelineControls
import app.absentmotion.ui.editor.LocalWide
import app.absentmotion.ui.editor.Timeline
import app.absentmotion.ui.editor.TimelineMath
import app.absentmotion.ui.theme.Am
import java.awt.image.BufferedImage
import java.io.File
import java.util.Locale
import javax.imageio.ImageIO
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class DeskKeyControlsTest {
    private val scene = """<?xml version='1.0' encoding='UTF-8' ?><scene title="Keys" width="1080" height="1920" totalTime="4000" fps="30" bgcolor="#ff000000">""" +
        """<shape id="1" label="Back" startTime="0" endTime="4000" fillType="color" s=".rect"><fillColor value="#ff2a3550" /></shape>""" +
        """<shape id="2" label="Ball" startTime="0" endTime="2400" fillType="color" s=".circle"><fillColor value="#fff2c049" /><transform><location>""" +
        """<kf t="0.25" v="100,100,0"/><kf t="0.5" v="500,300,0"/><kf t="0.75" v="900,900,0"/></location></transform></shape></scene>"""

    @Test fun percentText() {
        assertEquals("(50,0%)", TimelineMath.keyPercent(1200, 2400, Locale.GERMANY))
        assertEquals("(50.0%)", TimelineMath.keyPercent(1200, 2400, Locale.US))
        assertEquals("(33.3%)", TimelineMath.keyPercent(800, 2400, Locale.US))
    }

    @Test fun keyframeControls() {
        DeskTimelineControls.headerDp = 180f
        System.setProperty("am.data", File("build/keyctl-data").absolutePath)
        val app = DeskAppState()
        val id = app.store.create(Scene.parse(scene))
        val state = runBlocking { app.openNow(id)!! }
        val ball = state.scene.layer(2L)!!
        val shots = File("build/keyctl").also { it.mkdirs() }
        val accent = Am.Accent.toArgb()
        fun near(a: Int, b: Int) = (0..2).all { kotlin.math.abs((a shr (it * 8) and 0xFF) - (b shr (it * 8) and 0xFF)) < 40 }
        fun accentInRow(image: BufferedImage) = (180 until image.width).sumOf { x -> (44 until 72).count { y -> near(image.getRGB(x, y), accent) } }
        runSkikoComposeUiTest(size = Size(1280f, 300f)) {
            setContent {
                CompositionLocalProvider(LocalWide provides true) {
                    Box(Modifier.fillMaxSize().background(Am.TimelineBg)) { Timeline(state, Modifier.fillMaxSize()) }
                }
            }
            runOnIdle { MultiSelect.clear(); state.selectedId = ball.id; state.frame = 10 }
            waitForIdle()
            val off = onRoot().captureToImage().toAwtImage()
            ImageIO.write(off, "png", shots.resolve("desk-off-key.png"))
            val previous = onAllNodesWithContentDescription("Previous keyframe").onFirst()
            val next = onAllNodesWithContentDescription("Next keyframe").onFirst()

            next.performClick()
            runOnIdle { assertEquals(18, state.frame) }
            next.performClick()
            runOnIdle { assertEquals(36, state.frame) }
            waitForIdle()
            val expected = "00:01:06 " + TimelineMath.keyPercent(1200, 2400, Locale.getDefault())
            onNode(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, expected)).assertExists()
            val on = onRoot().captureToImage().toAwtImage()
            ImageIO.write(on, "png", shots.resolve("desk-on-key.png"))
            val lit = accentInRow(on)
            val unlit = accentInRow(off)
            assertTrue("active diamond accent pixels on $lit off $unlit", lit > unlit + 40)
            val ruler = (180 until 1280).sumOf { x -> (16 until 38).count { y -> near(on.getRGB(x, y), accent) } }
            assertTrue("percent readout pixels $ruler", ruler > 20)

            next.performClick()
            runOnIdle { assertEquals(54, state.frame) }
            next.performClick()
            runOnIdle { assertEquals(54, state.frame) }
            previous.performClick()
            runOnIdle { assertEquals(36, state.frame) }
            onNode(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, expected)).assertExists()
            previous.performClick()
            previous.performClick()
            runOnIdle { assertEquals(18, state.frame) }
            previous.performClick()
            runOnIdle { assertEquals(18, state.frame) }
            runOnIdle { state.frame = 40 }
            waitForIdle()
            onNode(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, expected)).assertDoesNotExist()
            ImageIO.write(onRoot().captureToImage().toAwtImage(), "png", shots.resolve("desk-between-keys.png"))

            runOnIdle {
                val layer = state.scene.layer(ball.id)!!
                state.frame = 10
                state.jumpAlong(layer, later = false)
                assertEquals(0, state.frame)
                state.jumpAlong(layer, later = false)
                assertEquals(0, state.frame)
                state.jumpAlong(layer, later = true)
                assertEquals(18, state.frame)
                state.frame = 60
                state.jumpAlong(layer, later = true)
                assertEquals(72, state.frame)
                state.jumpAlong(layer, later = true)
                assertEquals(72, state.frame)
                state.jumpAlong(layer, later = false)
                assertEquals(54, state.frame)
                state.frame = 100
                state.jumpAlong(layer, later = false)
                assertEquals(72, state.frame)
                state.selectedId = null
            }
        }
        app.engine.close()
    }
}
