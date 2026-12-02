package app.absentmotion.pc

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performMultiModalInput
import androidx.compose.ui.test.runSkikoComposeUiTest
import app.absentmotion.desk.DeskAppState
import app.absentmotion.editor.MultiSelect
import app.absentmotion.editor.toggleLock
import app.absentmotion.model.Scene
import app.absentmotion.ui.editor.LocalWide
import app.absentmotion.ui.editor.Timeline
import app.absentmotion.ui.theme.Am
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

internal fun manyRows(rows: Int, endTime: Int = 2999) = Scene.parse(
    """<?xml version='1.0' encoding='UTF-8' ?><scene title="Rows" width="1080" height="1920" totalTime="2999" fps="30" bgcolor="#ff101820">""" +
        (1..rows).joinToString("") { """<shape id="${9000 + it}" label="Clip $it" startTime="0" endTime="$endTime" fillType="color" mediaFillMode="fill" s=".rect"><fillColor value="#ff${listOf("1d6bd6", "d6731d", "2fa36b", "a33f9e")[it % 4]}" /><property name="size" type="vec2"><kf t="0" v="${100 + it * 10},${100 + it * 10}" /></property></shape>""" } +
        "</scene>",
)

@OptIn(ExperimentalTestApi::class)
class DeskBoxSelectTest {
    private val commandKey = if (System.getProperty("os.name").lowercase().contains("mac")) Key.MetaLeft else Key.CtrlLeft

    @Test fun shiftDragOverClipsDrawsABoxThatScrolls() {
        System.setProperty("am.data", File("build/box-select").also { it.deleteRecursively() }.absolutePath)
        val app = DeskAppState()
        val state = runBlocking { app.openNow(app.store.create(manyRows(40)))!! }
        val ids = state.scene.layers.reversed().map { it.id }
        runSkikoComposeUiTest(size = Size(1280f, 360f)) {
            setContent { CompositionLocalProvider(LocalWide provides true) { Box(Modifier.fillMaxSize().background(Am.TimelineBg)) { Timeline(state, Modifier.fillMaxSize()) } } }
            waitForIdle()
            runOnIdle { state.selectedId = null; MultiSelect.clear(); state.toggleLock(ids[3]) }
            mainClock.autoAdvance = false
            onRoot().performMultiModalInput {
                key { keyDown(Key.ShiftLeft) }
                mouse { moveTo(Offset(500f, 57f + 30f)); press(); moveTo(Offset(700f, 200f)) }
            }
            mainClock.advanceTimeBy(100)
            val first = MultiSelect.ids.toSet()
            assertTrue("first box $first", ids[1] in first && ids[2] in first && ids[3] !in first && ids[0] !in first)
            onRoot().performMultiModalInput { mouse { moveTo(Offset(700f, 355f)) } }
            mainClock.advanceTimeBy(1500)
            onRoot().performMultiModalInput { mouse { release() }; key { keyUp(Key.ShiftLeft) } }
            mainClock.autoAdvance = true
            waitForIdle()
            val scrolled = MultiSelect.ids.toSet()
            assertTrue("after scrolling ${scrolled.size}", scrolled.containsAll(first) && scrolled.size > 14 && ids[3] !in scrolled)
            runOnIdle { state.toggleLock(ids[3]); state.selectedId = null; MultiSelect.clear() }
        }
        runSkikoComposeUiTest(size = Size(1280f, 360f)) {
            setContent { CompositionLocalProvider(LocalWide provides true) { Box(Modifier.fillMaxSize().background(Am.TimelineBg)) { Timeline(state, Modifier.fillMaxSize()) } } }
            waitForIdle()
            onRoot().performMouseInput { moveTo(Offset(600f, 57f)); press(); release() }
            runOnIdle { assertEquals(ids[0], state.selectedId) }
            mainClock.advanceTimeBy(600)
            onRoot().performMultiModalInput {
                key { keyDown(Key.ShiftLeft) }
                mouse { moveTo(Offset(600f, 57f + 2 * 30f)); press(); release() }
                key { keyUp(Key.ShiftLeft) }
            }
            runOnIdle { assertEquals(ids.take(3).toSet(), MultiSelect.ids) }
            mainClock.advanceTimeBy(600)
            onRoot().performMultiModalInput {
                key { keyDown(commandKey) }
                mouse { moveTo(Offset(400f, 57f + 5 * 30f)); press(); moveTo(Offset(450f, 57f + 6 * 30f)); release() }
                key { keyUp(commandKey) }
            }
            runOnIdle { assertEquals((ids.take(3) + ids[5] + ids[6]).toSet(), MultiSelect.ids); state.selectedId = null; MultiSelect.clear() }
        }
        app.engine.close()
    }
}
