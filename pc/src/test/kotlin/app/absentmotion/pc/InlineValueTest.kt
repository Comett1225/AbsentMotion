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
import app.absentmotion.editor.FullColor
import app.absentmotion.model.Scene
import app.absentmotion.model.addEffect
import app.absentmotion.model.effectProperty
import app.absentmotion.model.effects
import kotlinx.coroutines.runBlocking
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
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
            waitUntil(timeoutMillis = 30_000) { app.engine.effects.value.definitions.isNotEmpty() && app.engine.frame != null }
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

    @Test fun widthHeightAndEffectValuesTakeTypingOnOneClick() {
        System.setProperty("am.data", File("build/inline-size-data").also { it.deleteRecursively(); it.mkdirs() }.absolutePath)
        runSkikoComposeUiTest(size = Size(1280f, 800f)) {
            val app = DeskAppState()
            setContent { DeskApp(app) }
            val id = app.store.create(Scene.parse("""<scene width="1000" height="700" fps="30" totalTime="3000" bgcolor="#ff202020"><shape id="7" startTime="0" endTime="3000" fillType="color" s=".rect"><transform><location value="500,350,0"/></transform><property name="size" type="vec2" value="400,400"/><fillColor value="#ffff0000"/></shape></scene>"""))
            runBlocking { app.openNow(id) }
            waitUntil(timeoutMillis = 30_000) { app.engine.effects.value.definitions.isNotEmpty() && app.engine.frame != null }
            mainClock.advanceTimeBy(1000)
            val editor = app.editor!!
            fun settle() { mainClock.advanceTimeBy(700); waitForIdle() }
            fun layer() = editor.scene.layer(7)!!
            fun box(text: String) = onAllNodes(hasText(text) and hasClickAction()).onFirst()
            fun field(text: String) = onNode(hasSetTextAction() and hasText(text))
            fun keypads() = onAllNodesWithContentDescription(Strings.get(R.string.a11y_backspace)).fetchSemanticsNodes().size
            fun selection(text: String) = field(text).fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.TextSelectionRange]
            runOnIdle { editor.selectedId = null }
            settle()

            field("1000").performMouseInput { click() }
            settle()
            field("1000").assertIsFocused()
            assertEquals(androidx.compose.ui.text.TextRange(0, 4), selection("1000"))
            field("1000").performTextInput("720")
            field("720").performKeyInput { pressKey(Key.Enter) }
            settle()
            assertEquals(720, editor.scene.width)
            runOnIdle { editor.undo() }
            settle()
            assertEquals(1000, editor.scene.width)
            field("700").performMouseInput { doubleClick() }
            settle()
            assertEquals(androidx.compose.ui.text.TextRange(0, 3), selection("700"))
            field("700").performTextInput("555")
            field("555").performKeyInput { pressKey(Key.Escape) }
            settle()
            field("700").assertIsNotFocused()
            assertEquals(700, editor.scene.height)
            field("1000").performMouseInput { click() }
            settle()
            field("1000").performTextInput("1200")
            field("1200").performKeyInput { pressKey(Key.Tab) }
            settle()
            assertEquals(1200, editor.scene.width)
            field("700").assertIsFocused()
            assertEquals(androidx.compose.ui.text.TextRange(0, 3), selection("700"))
            field("700").performKeyInput { pressKey(Key.Escape) }
            settle()
            field("700").assertIsNotFocused()

            runOnIdle { editor.selectedId = 7; editor.panel = EditorPanel.MoveTransform }
            settle()
            onAllNodes(hasText(Strings.get(R.string.panel_size)) and hasClickAction()).onFirst().performClick()
            settle()
            val width = box("800.0").fetchSemanticsNode().boundsInRoot
            box("800.0").performMouseInput { click() }
            settle()
            assertNotNull(editor.keypad)
            assertEquals(0, keypads())
            assertEquals(width.center.y, field("800").fetchSemanticsNode().boundsInRoot.center.y, 1f)
            field("800").performTextInput("400")
            field("400").performKeyInput { pressKey(Key.Enter) }
            settle()
            assertNull(editor.keypad)
            assertEquals(0.5f, layer().scale[0], 1e-3f)
            runOnIdle { editor.undo() }
            settle()
            assertEquals(1f, layer().scale[0], 1e-3f)
            box("800.0").performMouseInput { click() }
            settle()
            field("800").performTextInput("90")
            field("90").performKeyInput { pressKey(Key.Escape) }
            settle()
            assertNull(editor.keypad)
            assertEquals(1f, layer().scale[0], 1e-3f)
            runOnIdle { editor.settings.basicTransform = false }
            settle()
            onAllNodes(hasText(Strings.get(R.string.a11y_tab_pivot)) and hasClickAction()).onFirst().performClick()
            settle()
            box("0.00").performMouseInput { click() }
            settle()
            assertNotNull(editor.keypad)
            assertEquals(0, keypads())
            field("0").performTextInput("12")
            field("12").performKeyInput { pressKey(Key.Enter) }
            settle()
            assertEquals(12f, layer().pivot[0], 1e-3f)
            runOnIdle { editor.undo(); editor.settings.basicTransform = true }
            settle()

            runOnIdle {
                editor.editSelected { it.addEffect(editor.engine.effects.value.find("absent.motionblur")!!.instance()) }
                editor.panel = EditorPanel.Effects
                editor.effectIndex = 0
            }
            settle()
            box("1.00").performMouseInput { click() }
            settle()
            assertNotNull(editor.keypad)
            assertEquals(0, keypads())
            field("1").performTextInput("2")
            field("2").performKeyInput { pressKey(Key.Enter) }
            settle()
            assertNull(editor.keypad)
            assertEquals(2f, layer().effects[0].effectProperty("tune")!!["value"]!!.toFloat(), 1e-3f)
            runBlocking { app.closeEditor() }
        }
    }

    @Test fun numbersBesideSlidersTakeTypingOnOneClick() = runSkikoComposeUiTest(size = Size(800f, 400f)) {
        var steps by mutableStateOf(100)
        var edge by mutableStateOf(0)
        var ends = 0
        var ms by mutableStateOf(1000)
        setContent {
            Column {
                Row { app.absentmotion.ui.editor.Steps(steps, 50..200, 10, "$steps%", "%") { steps = it } }
                app.absentmotion.ui.editor.panels.EdgeSlider("Grow", edge, -20..20, { ends++ }) { edge = it }
                app.absentmotion.ui.editor.DurationLine(ms, 300, 5000, { ms = it }) { ends++ }
            }
        }
        fun field(text: String) = onNode(hasSetTextAction() and hasText(text))
        fun keypads() = onAllNodesWithContentDescription(Strings.get(R.string.a11y_backspace)).fetchSemanticsNodes().size
        val readout = onNode(hasText("100%") and hasClickAction()).fetchSemanticsNode().boundsInWindow
        onNode(hasText("100%") and hasClickAction()).performMouseInput { click() }
        waitForIdle()
        val typing = field("100%").fetchSemanticsNode().boundsInWindow
        assertEquals(readout.left, typing.left, 1f)
        assertEquals(readout.right, typing.right, 1f)
        assertEquals(readout.center.y, typing.center.y, 1f)
        field("100%").performTextInput("135")
        field("135%").performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals(135, steps)
        onNode(hasText("135%") and hasClickAction()).performMouseInput { click() }
        waitForIdle()
        field("135%").performTextInput("500")
        field("500%").performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals(200, steps)
        onNode(hasText("200%") and hasClickAction()).performMouseInput { click() }
        waitForIdle()
        field("200%").performTextInput("60")
        field("60%").performKeyInput { pressKey(Key.Escape) }
        waitForIdle()
        assertEquals(200, steps)
        assertEquals(0, onAllNodes(hasSetTextAction()).fetchSemanticsNodes().size)

        onNode(hasText("0") and hasClickAction()).performMouseInput { click() }
        waitForIdle()
        field("0").performTextInput("-7")
        field("-7").performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals(-7, edge)
        assertEquals(1, ends)

        onNode(hasText("1.0 s") and hasClickAction()).performMouseInput { click() }
        waitForIdle()
        field("1s").performTextInput("2.46")
        field("2.46s").performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals(2500, ms)
        assertEquals(2, ends)

        mainClock.advanceTimeBy(1000)
        onNode(hasText("2.5 s") and hasClickAction()).performTouchInput { click() }
        waitForIdle()
        assertEquals(0, onAllNodes(hasSetTextAction()).fetchSemanticsNodes().size)
        mainClock.advanceTimeBy(1000)
        onNode(hasText("2.5 s") and hasClickAction()).performTouchInput { doubleClick() }
        waitForIdle()
        assertTrue(keypads() > 0)
        assertEquals(0, onAllNodes(hasSetTextAction()).fetchSemanticsNodes().size)
    }

    @Test fun theFreezeFrameChipAndColourNumbersTakeTypingInPlace() {
        System.setProperty("am.data", File("build/inline-freeze-data").also { it.deleteRecursively(); it.mkdirs() }.absolutePath)
        runSkikoComposeUiTest(size = Size(1280f, 800f)) {
            val app = DeskAppState()
            setContent { DeskApp(app) }
            val id = app.store.create(Scene.parse("""<scene width="1080" height="1920" fps="30" totalTime="3000" bgcolor="#ff202020"><audio id="8" src="tone" startTime="0" endTime="3000"/></scene>"""))
            runBlocking { app.openNow(id) }
            waitUntil(timeoutMillis = 30_000) { app.engine.effects.value.definitions.isNotEmpty() && app.engine.frame != null }
            mainClock.advanceTimeBy(1000)
            val editor = app.editor!!
            fun settle() { mainClock.advanceTimeBy(700); waitForIdle() }
            fun field(text: String) = onNode(hasSetTextAction() and hasText(text))
            fun keypads() = onAllNodesWithContentDescription(Strings.get(R.string.a11y_backspace)).fetchSemanticsNodes().size
            fun frozen() = editor.scene.layer(8)!!.node.child("speedMap") != null
            waitUntil(timeoutMillis = 10_000) { onAllNodes(isDialog()).fetchSemanticsNodes().isNotEmpty() }
            onNode(hasText(Strings.get(R.string.ok)) and hasClickAction() and hasAnyAncestor(isDialog())).performClick()
            runOnIdle { editor.selectedId = 8; editor.frame = 30; editor.panel = EditorPanel.Speed }
            settle()
            val chip = onNode(hasText(Strings.get(R.string.speed_freeze_frame)) and hasClickAction())
            chip.assertIsEnabled().performScrollTo()
            settle()
            val at = chip.fetchSemanticsNode().boundsInRoot
            chip.performMouseInput { click() }
            settle()
            assertNotNull(editor.keypad)
            assertEquals(0, keypads())
            val typing = field("2s").fetchSemanticsNode().boundsInRoot
            assertEquals(at.center.x, typing.center.x, 1f)
            assertEquals(at.center.y, typing.center.y, 1f)
            field("2s").performTextInput("1.5")
            field("1.5s").performKeyInput { pressKey(Key.Escape) }
            settle()
            assertNull(editor.keypad)
            assertTrue(!frozen())
            chip.performMouseInput { click() }
            settle()
            assertNotNull(editor.keypad)
            onAllNodes(hasText("1.00x")).onFirst().performMouseInput { click() }
            settle()
            assertNull(editor.keypad)
            assertTrue(!frozen())
            chip.performMouseInput { click() }
            settle()
            field("2s").performTextInput("1.5")
            field("1.5s").performKeyInput { pressKey(Key.Enter) }
            settle()
            assertNull(editor.keypad)
            assertTrue(frozen())
            runOnIdle { editor.undo() }
            settle()
            assertTrue(!frozen())

            var picked = 0
            runOnIdle { editor.fullColor = FullColor(0xFFFF8080.toInt()) { c, _ -> picked = c } }
            settle()
            onNode(hasText("50%") and hasClickAction()).performMouseInput { click() }
            settle()
            field("50%").performTextInput("25")
            field("25%").performKeyInput { pressKey(Key.Enter) }
            settle()
            assertEquals(255, (picked shr 16) and 255)
            assertEquals(191f, ((picked shr 8) and 255).toFloat(), 1f)
            onNode(hasText("0°") and hasClickAction()).performMouseInput { click() }
            settle()
            field("0°").performTextInput("240")
            field("240°").performKeyInput { pressKey(Key.Enter) }
            settle()
            assertEquals(255, picked and 255)
            assertEquals(191f, ((picked shr 16) and 255).toFloat(), 1f)
            runOnIdle { editor.fullColor = null }
            settle()
            picked = 0
            runOnIdle { editor.fullColor = FullColor(0xFFFFDFDF.toInt()) { c, _ -> picked = c } }
            settle()
            onNode(hasText("13%") and hasClickAction()).performMouseInput { click() }
            settle()
            field("13%").performKeyInput { pressKey(Key.Enter) }
            settle()
            assertTrue(picked == 0 || picked == 0xFFFFDFDF.toInt())
            runOnIdle { editor.fullColor = null }
            runBlocking { app.closeEditor() }
        }
    }
}
