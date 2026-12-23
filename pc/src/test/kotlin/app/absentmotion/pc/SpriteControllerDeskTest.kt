package app.absentmotion.pc

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.runSkikoComposeUiTest
import androidx.compose.ui.test.swipe
import app.absentmotion.desk.DeskAppState
import app.absentmotion.editor.SteerPoint
import app.absentmotion.editor.withSteeredPath
import app.absentmotion.model.PropRef
import app.absentmotion.model.Scene
import app.absentmotion.ui.editor.LocalEditorScope
import app.absentmotion.ui.editor.panels.SpriteControllerPanel
import app.absentmotion.ui.editor.panels.SpriteInput
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.imageio.ImageIO

@OptIn(ExperimentalTestApi::class)
class SpriteControllerDeskTest {
    @Test fun timeBarSeeksAndTheHandleResizesTheStick() {
        System.setProperty("am.data", File("build/sprite-desk-data").absolutePath)
        val app = DeskAppState()
        val keys = (0..20).joinToString("") { """<kf t="${it / 40f}" v="${500 + it * 10},540,0" gen="sprite"/>""" }
        val id = app.store.create(Scene.parse("""<?xml version='1.0' encoding='UTF-8' ?><scene title="Kid" width="1080" height="1080" totalTime="10000" fps="30" bgcolor="#ff000000">
            <shape id="10" label="Kid" startTime="0" endTime="9999" fillType="media" fillImage="amproj:media/kid.png" s=".rect"><transform><location>$keys</location></transform>
            <effect id="absent.spritecontroller" hidden="false"><property name="run" type="bool" value="true"/><property name="sprint" type="bool" value="true"/></effect></shape></scene>"""))
        val state = runBlocking { app.openNow(id)!! }
        val layer = state.scene.layer(10L)!!
        SpriteInput.padHeight = 160f
        val shots = File("build/sprite-desk-shots").apply { mkdirs() }
        runSkikoComposeUiTest(size = Size(400f, 460f)) {
            setContent {
                CompositionLocalProvider(LocalEditorScope provides rememberCoroutineScope()) {
                    SpriteControllerPanel(state, state.scene.layer(10L) ?: layer, Modifier.fillMaxSize())
                }
            }
            waitForIdle()
            onAllNodesWithText("00:10:00").onFirst().assertExists()
            ImageIO.write(onAllNodes(isRoot()).onFirst().captureToImage().toAwtImage(), "png", shots.resolve("controller.png"))
            onRoot().performMouseInput { click(Offset(200f, 20f)) }
            waitForIdle()
            runOnIdle { assertTrue("seeked to ${state.frame}", state.frame in 120..180) }
            onNodeWithContentDescription("Drag to Adjust").performTouchInput { swipe(center, center + Offset(0f, 80f), 300) }
            waitForIdle()
            runOnIdle { assertTrue("pad ${SpriteInput.padHeight}", SpriteInput.padHeight > 200f) }
            ImageIO.write(onAllNodes(isRoot()).onFirst().captureToImage().toAwtImage(), "png", shots.resolve("controller-bigger.png"))
            onNodeWithContentDescription("Drag to Adjust").performTouchInput { swipe(center, center - Offset(0f, 400f), 300) }
            waitForIdle()
            runOnIdle { assertEquals(0f, SpriteInput.padHeight, 0.5f) }
            onNodeWithText("Record").assertDoesNotExist()
            ImageIO.write(onAllNodes(isRoot()).onFirst().captureToImage().toAwtImage(), "png", shots.resolve("controller-hidden.png"))
            onNodeWithContentDescription("Drag to Adjust").performTouchInput { swipe(center, center + Offset(0f, 100f), 300) }
            waitForIdle()
            runOnIdle { assertEquals(132f, SpriteInput.padHeight, 0.5f) }
            onNodeWithContentDescription("Drag to Adjust").performClick()
            waitForIdle()
            runOnIdle { assertEquals(0f, SpriteInput.padHeight, 0.5f) }
            onNodeWithContentDescription("Drag to Adjust").performClick()
            waitForIdle()
            runOnIdle { assertEquals(132f, SpriteInput.padHeight, 0.5f) }
            ImageIO.write(onAllNodes(isRoot()).onFirst().captureToImage().toAwtImage(), "png", shots.resolve("controller-small.png"))
        }
        SpriteInput.padHeight = 160f
        val before = state.scene.layer(10L)!!.keyframes(PropRef.Location)
        val path = (0..60).map { SteerPoint(it, 300f, 200f + it * 5f) }
        state.edit { s -> s.update(10L) { it.withSteeredPath(path, s, 0.35f) } }
        val after = state.scene.layer(10L)!!.keyframes(PropRef.Location)
        assertTrue(after != before && after.first().v.startsWith("300.0"))
        state.undo()
        assertEquals(before, state.scene.layer(10L)!!.keyframes(PropRef.Location))
        state.redo()
        assertEquals(after, state.scene.layer(10L)!!.keyframes(PropRef.Location))
    }
}
