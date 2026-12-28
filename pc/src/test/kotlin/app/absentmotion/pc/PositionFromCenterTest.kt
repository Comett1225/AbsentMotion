package app.absentmotion.pc

import androidx.compose.foundation.layout.Column
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.*
import app.absentmotion.desk.DeskApp
import app.absentmotion.desk.DeskAppState
import app.absentmotion.editor.EditorPanel
import app.absentmotion.model.Scene
import app.absentmotion.ui.editor.panels.positionFrame
import app.absentmotion.ui.editor.panels.transformSummary
import app.absentmotion.ui.home.SettingsPage
import java.io.File
import javax.imageio.ImageIO
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class PositionFromCenterTest {
    private val shots = File("build/ui-shots/center-position").also { it.mkdirs() }
    private val saved = System.getProperty("am.data")

    @After fun restore() {
        if (saved == null) System.clearProperty("am.data") else System.setProperty("am.data", saved)
    }

    private val xml = """<scene title="Center" width="1080" height="1920" fps="30" totalTime="1000" bgcolor="#ff202020">
        <shape id="1" label="Box" startTime="0" endTime="1000" fillType="color" s=".rect"><transform><location value="640,860.1,5" /></transform><fillColor value="#ffff4040" /><property name="size" type="vec2" value="200,100" /></shape>
        <shape id="2" label="Child" parent="1" startTime="0" endTime="1000" fillType="color" s=".rect"><transform><location value="100,30,0" /></transform><fillColor value="#ff40ff40" /><property name="size" type="vec2" value="50,50" /></shape>
        </scene>"""

    private fun ComposeUiTest.shot(name: String) {
        waitForIdle()
        mainClock.advanceTimeBy(1000)
        waitForIdle()
        ImageIO.write(onAllNodes(isRoot()).onFirst().captureToImage().toAwtImage(), "png", shots.resolve("$name.png"))
    }

    @Test fun shownAndStoredAreEachOthersInverse() {
        val scene = Scene.parse(xml)
        val (box, child) = scene.layer(1L)!! to scene.layer(2L)!!
        val at = floatArrayOf(640f, 860.1f, 5f)

        val off = positionFrame(scene, box, false)
        assertArrayEquals(at, off.shown(at), 0f)
        assertArrayEquals(floatArrayOf(1f, -2f, 3f), off.stored(1f, -2f, 3f, at), 0f)

        val centred = positionFrame(scene, box, true)
        assertArrayEquals(floatArrayOf(100f, 99.9f, 5f), centred.shown(at), 1e-3f)
        assertArrayEquals(floatArrayOf(0f, 0f, 0f), centred.shown(floatArrayOf(540f, 960f, 0f)), 0f)
        val seen = centred.shown(at)
        assertArrayEquals("untouched fields keep the exact stored value", at, centred.stored(seen[0], seen[1], seen[2], at), 0f)
        assertArrayEquals(floatArrayOf(530f, 940f, 7f), centred.stored(-10f, 20f, 7f, at), 0f)

        val parented = positionFrame(scene, child, true)
        assertArrayEquals(floatArrayOf(100f, -30f, 0f), parented.shown(floatArrayOf(100f, 30f, 0f)), 0f)
        assertArrayEquals(floatArrayOf(-4f, -8f, 0f), parented.stored(-4f, 8f, 0f, floatArrayOf(100f, 30f, 0f)), 0f)

        assertEquals("X 640.00   Y 860.10   Z 5.00", transformSummary(box, null, null, null).first().second)
        assertEquals("X 100.00   Y 99.90   Z 5.00", transformSummary(box, null, null, null, centred).first().second)
    }

    @Test fun theMovePanelShowsAndTakesNumbersFromTheCentreOnlyWhenAsked() {
        System.setProperty("am.data", File("build/center-position-data-${System.nanoTime()}").also { it.mkdirs() }.path)
        runSkikoComposeUiTest(size = Size(1280f, 800f)) {
            val app = DeskAppState()
            setContent { DeskApp(app) }
            val id = app.store.create(Scene.parse(xml))
            runBlocking { app.openNow(id) }
            waitUntil(timeoutMillis = 30_000) { app.engine.frame != null }
            mainClock.advanceTimeBy(1000)
            val editor = app.editor!!
            fun location(layer: Long) = editor.scene.layer(layer)!!.location.toList()
            fun settle() { mainClock.advanceTimeBy(800); waitForIdle() }

            runOnIdle { editor.selectedId = 1L; editor.panel = EditorPanel.MoveTransform }
            settle()
            onNodeWithText("640.00").assertExists()
            onNodeWithText("860.10").assertExists()

            runOnIdle { app.settings.centerPosition = true }
            settle()
            onNodeWithText("100.00").assertExists()
            onNodeWithText("99.90").assertExists()
            shot("move-panel")
            assertEquals("turning it on changes no stored number", listOf(640f, 860.1f, 5f), location(1L))

            onNodeWithText("100.00").performMouseInput { doubleClick() }
            settle()
            val pad = editor.keypad!!
            assertEquals(100f, pad.fields[0].value, 0f)
            runOnIdle { pad.onDone(listOf(-40f, pad.fields[1].value, pad.fields[2].value)); editor.keypad = null }
            settle()
            assertEquals(listOf(500f, 860.1f, 5f), location(1L))

            runOnIdle { editor.selectedId = 2L }
            settle()
            onNodeWithText("-30.00").assertExists()

            runOnIdle { app.settings.centerPosition = false }
            settle()
            onNodeWithText("30.00").assertExists()
        }
    }

    @Test fun theSwitchIsInTheEditorSettingsAndStartsOff() {
        System.setProperty("am.data", File("build/center-position-settings-${System.nanoTime()}").also { it.mkdirs() }.path)
        runSkikoComposeUiTest(size = Size(1280f, 800f)) {
            val app = DeskAppState()
            assertEquals(false, app.settings.centerPosition)
            setContent { Column { SettingsPage(app.settings, onRestored = {}) {} } }
            onNodeWithText("Editor").performClick()
            onNodeWithText("Position from the center").performScrollTo().performClick()
            assertEquals(true, app.settings.centerPosition)
            shot("settings-editor")
        }
    }
}
