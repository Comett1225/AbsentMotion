package app.absentmotion.pc

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.test.*
import app.absentmotion.desk.DeskApp
import app.absentmotion.desk.DeskAppState
import app.absentmotion.editor.EditorPanel
import app.absentmotion.model.Scene
import app.absentmotion.model.addEffect
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

@OptIn(ExperimentalTestApi::class)
class DeskEffectCardMotionTest {
    private fun assertSameBounds(stage: String, expected: Rect, actual: Rect) {
        assertEquals("$stage left", expected.left, actual.left, 0.5f)
        assertEquals("$stage top", expected.top, actual.top, 0.5f)
        assertEquals("$stage right", expected.right, actual.right, 0.5f)
        assertEquals("$stage bottom", expected.bottom, actual.bottom, 0.5f)
    }

    @Test fun effectHeaderStaysStillWhileSettingsExpandAndCollapse() {
        System.setProperty("am.data", File("build/cardmotion-data").also { it.deleteRecursively(); it.mkdirs() }.absolutePath)
        runSkikoComposeUiTest(size = Size(1280f, 800f)) {
            val app = DeskAppState()
            setContent { DeskApp(app) }
            val id = app.store.create(Scene.parse("""<scene width="1080" height="1920" fps="30" totalTime="3000" bgcolor="#ff202020"><shape id="7" startTime="0" endTime="3000" fillType="color" s=".rect"><transform><location value="540,960,0"/></transform><property name="size" type="vec2" value="400,400"/><fillColor value="#ffff0000"/></shape></scene>"""))
            runBlocking { app.openNow(id) }
            waitUntil(timeoutMillis = 30_000) { app.engine.effects.value.definitions.isNotEmpty() && app.engine.frame != null }
            mainClock.advanceTimeBy(1000)
            val editor = app.editor!!
            val names = listOf("absent.chromakey", "absent.tile", "absent.timequant")
            runOnIdle {
                editor.selectedId = 7
                names.forEach { n -> editor.editSelected { it.addEffect(editor.engine.effects.value.find(n)!!.instance()) } }
                editor.panel = EditorPanel.Effects
                editor.effectIndex = -1
            }
            mainClock.advanceTimeBy(800)
            waitForIdle()
            val label = editor.engine.effects.value.find(names.last())!!.name
            fun bounds(): Rect {
                val nodes = onAllNodesWithText(label).fetchSemanticsNodes()
                assertEquals(1, nodes.size)
                return nodes.single().boundsInRoot
            }
            val start = bounds()
            mainClock.autoAdvance = false
            onAllNodesWithText(label).onFirst().performClick()
            mainClock.advanceTimeBy(16)
            assertSameBounds("open-start", start, bounds())
            mainClock.advanceTimeBy(104)
            assertSameBounds("open-mid", start, bounds())
            mainClock.advanceTimeBy(600)
            waitForIdle()
            assertSameBounds("open-end", start, bounds())
            val settings = onAllNodesWithText("Steps/sec").onFirst().fetchSemanticsNode().boundsInRoot
            assertTrue("settings $settings below header $start", settings.top >= start.bottom)

            onAllNodesWithText(label).onFirst().performClick()
            mainClock.advanceTimeBy(16)
            assertSameBounds("close-start", start, bounds())
            mainClock.advanceTimeBy(104)
            assertSameBounds("close-mid", start, bounds())
            mainClock.advanceTimeBy(600)
            waitForIdle()
            assertSameBounds("close-end", start, bounds())
            assertEquals(0, onAllNodesWithText("Steps/sec").fetchSemanticsNodes().size)
            mainClock.autoAdvance = true
            runBlocking { app.closeEditor() }
        }
    }
}
