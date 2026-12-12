package app.absentmotion.pc

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.test.*
import app.absentmotion.desk.DeskApp
import app.absentmotion.desk.DeskAppState
import app.absentmotion.desk.DeskKeys
import app.absentmotion.desk.DeskTyping
import app.absentmotion.editor.EditorPanel
import app.absentmotion.editor.addText
import app.absentmotion.model.Scene
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

@OptIn(ExperimentalTestApi::class, androidx.compose.ui.InternalComposeUiApi::class)
class TextTypingTest {
    @Test fun clickingTheCanvasWhileEditingTextKeepsTypingInTheTextBox() {
        System.setProperty("am.data", File("build/text-typing-data").also { it.deleteRecursively(); it.mkdirs() }.absolutePath)
        runSkikoComposeUiTest(size = Size(1280f, 800f)) {
            val app = DeskAppState()
            setContent { DeskApp(app) }
            val id = app.store.create(Scene.parse("""<scene width="640" height="360" fps="30" totalTime="2999" bgcolor="#ff202020"><shape id="7" startTime="0" endTime="2999" fillType="color" s=".rect"><transform><location value="320,180,0"/></transform><property name="size" type="vec2" value="200,200"/><fillColor value="#ffff0000"/></shape></scene>"""))
            runBlocking { app.openNow(id) }
            waitUntil(timeoutMillis = 30_000) { app.engine.frame != null }
            mainClock.advanceTimeBy(1000)
            val editor = app.editor!!
            runOnIdle { editor.frame = 15; editor.addText() }
            mainClock.advanceTimeBy(500)
            waitForIdle()
            val text = runOnIdle { editor.selectedId!! }
            runOnIdle { assertEquals(EditorPanel.EditText, editor.panel); assertTrue("the text box starts focused", DeskTyping.active > 0) }
            val field = onNode(isFocused()).fetchSemanticsNode().boundsInRoot
            val end = runOnIdle { editor.scene.layer(text)!!.endTime }
            onRoot().performMouseInput { moveTo(Offset(field.left * 0.55f, 260f)); press(); release() }
            mainClock.advanceTimeBy(500)
            waitForIdle()
            runOnIdle {
                assertEquals(EditorPanel.EditText, editor.panel)
                assertTrue("the text box keeps focus after a canvas click", DeskTyping.active > 0)
                assertFalse("W types instead of trimming", DeskKeys.handle(app, KeyEvent(Key.W, KeyEventType.KeyDown)))
                DeskKeys.handle(app, KeyEvent(Key.W, KeyEventType.KeyUp))
                assertEquals(end, editor.scene.layer(text)!!.endTime)
            }
            runBlocking { app.closeEditor() }
        }
    }
}
