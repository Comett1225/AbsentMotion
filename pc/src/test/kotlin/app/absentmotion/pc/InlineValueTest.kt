package app.absentmotion.pc

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.*
import app.absentmotion.R
import app.absentmotion.desk.DeskApp
import app.absentmotion.desk.DeskAppState
import app.absentmotion.desk.Strings
import app.absentmotion.editor.EditorPanel
import app.absentmotion.model.Scene
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

@OptIn(ExperimentalTestApi::class)
class InlineValueTest {
    @Test fun aClickedValueBoxTakesTypingInPlaceAndATouchStillOpensTheKeypad() {
        System.setProperty("am.data", File("build/inline-value-data").also { it.deleteRecursively(); it.mkdirs() }.absolutePath)
        runSkikoComposeUiTest(size = Size(1280f, 800f)) {
            val app = DeskAppState()
            setContent { DeskApp(app) }
            val id = app.store.create(Scene.parse("""<scene width="1080" height="1920" fps="30" totalTime="3000" bgcolor="#ff202020"><shape id="7" startTime="0" endTime="3000" fillType="color" s=".rect"><transform><location value="540,960,0"/></transform><property name="size" type="vec2" value="400,400"/><fillColor value="#ffff0000"/></shape></scene>"""))
            runBlocking { app.openNow(id) }
            waitUntil(timeoutMillis = 30_000) { app.engine.frame != null }
            mainClock.advanceTimeBy(1000)
            val editor = app.editor!!
            fun settle() { mainClock.advanceTimeBy(700); waitForIdle() }
            fun layer() = editor.scene.layer(7)!!
            fun box(text: String) = onAllNodes(hasText(text) and hasClickAction()).onFirst()
            fun inspector(text: String) = onAllNodes(hasText(text) and hasClickAction()).let { all -> all[all.fetchSemanticsNodes().withIndex().maxBy { it.value.boundsInRoot.left }.index] }
            fun field(text: String) = onNode(hasSetTextAction() and hasText(text))
            fun keypads() = onAllNodesWithContentDescription(Strings.get(R.string.a11y_backspace)).fetchSemanticsNodes().size
            fun assertOver(cell: Rect, text: String) {
                val at = field(text).fetchSemanticsNode().boundsInRoot
                assertEquals(cell.left, at.left, 1f)
                assertEquals(cell.right, at.right, 1f)
                assertEquals(cell.center.y, at.center.y, 1f)
            }
            runOnIdle { editor.selectedId = 7; editor.panel = EditorPanel.MoveTransform }
            settle()

            val x = box("540.00").fetchSemanticsNode().boundsInRoot
            val y = box("960.00").fetchSemanticsNode().boundsInRoot
            box("540.00").performMouseInput { doubleClick() }
            settle()
            assertNotNull(editor.keypad)
            assertEquals(0, keypads())
            assertOver(x, "540")
            field("540").performTextInput("120")
            field("120").performKeyInput { pressKey(Key.Enter) }
            settle()
            assertNull(editor.keypad)
            assertEquals(120f, layer().location[0], 1e-3f)
            runOnIdle { editor.undo() }
            settle()
            assertEquals(540f, layer().location[0], 1e-3f)

            box("540.00").performMouseInput { doubleClick() }
            settle()
            field("540").performTextInput("77")
            field("77").performKeyInput { pressKey(Key.Escape) }
            settle()
            assertNull(editor.keypad)
            assertEquals(540f, layer().location[0], 1e-3f)

            box("540.00").performMouseInput { doubleClick() }
            settle()
            field("540").performTextInput("33")
            runOnIdle { editor.keypad = null }
            settle()
            assertEquals(540f, layer().location[0], 1e-3f)

            box("540.00").performMouseInput { doubleClick() }
            settle()
            field("540").performTextInput("5")
            field("5").performKeyInput { pressKey(Key.Tab) }
            settle()
            assertOver(y, "960")
            field("960").performTextInput("7")
            field("7").performKeyInput { pressKey(Key.Enter) }
            settle()
            assertEquals(5f, layer().location[0], 1e-3f)
            assertEquals(7f, layer().location[1], 1e-3f)

            box("5.00").performTouchInput { doubleClick() }
            settle()
            assertNotNull(editor.keypad)
            assertTrue(keypads() > 0)
            assertEquals(0, onAllNodes(hasSetTextAction() and hasText("5")).fetchSemanticsNodes().size)
            runOnIdle { editor.keypad = null; editor.panel = EditorPanel.Blending }
            settle()

            inspector("100%").performMouseInput { doubleClick() }
            settle()
            field("100%").performTextInput("12,5")
            field("12,5%").performKeyInput { pressKey(Key.NumPadEnter) }
            settle()
            assertEquals(0.125f, layer().opacity, 1e-4f)
            inspector("13%").performMouseInput { doubleClick() }
            settle()
            field("12.5%").performTextInput("-20")
            field("-20%").performKeyInput { pressKey(Key.Enter) }
            settle()
            assertEquals(0f, layer().opacity, 0f)
            runBlocking { app.closeEditor() }
        }
    }
}
