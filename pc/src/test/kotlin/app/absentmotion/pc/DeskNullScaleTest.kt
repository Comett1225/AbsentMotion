package app.absentmotion.pc

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.*
import androidx.compose.ui.unit.dp
import app.absentmotion.desk.DeskApp
import app.absentmotion.desk.DeskAppState
import app.absentmotion.editor.EditorPanel
import app.absentmotion.editor.EditorState
import app.absentmotion.editor.toggleKeyframe
import app.absentmotion.model.PropRef
import app.absentmotion.model.Scene
import app.absentmotion.ui.editor.panels.TransformSummary
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.hypot
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class DeskNullScaleTest {
    private val shots = File("build/ui-shots/null-scale").also { it.mkdirs() }
    private val saved = System.getProperty("am.data")

    @After fun restore() {
        if (saved == null) System.clearProperty("am.data") else System.setProperty("am.data", saved)
    }

    private val xml = """<scene title="Null" width="1080" height="1080" fps="30" totalTime="1000" bgcolor="#ff202020">
        <nullobj id="9" label="Null 1" startTime="0" endTime="1000"><transform><location value="540,540,0" /></transform></nullobj>
        <shape id="1" label="Box" parent="9" startTime="0" endTime="1000" fillType="color" s=".rect"><transform><location value="100,0,0" /></transform><fillColor value="#ffff4040" /><property name="size" type="vec2" value="200,100" /></shape>
        </scene>"""

    private fun ComposeUiTest.shot(name: String) {
        waitForIdle()
        mainClock.advanceTimeBy(600)
        waitForIdle()
        ImageIO.write(onAllNodes(isRoot()).onFirst().captureToImage().toAwtImage(), "png", shots.resolve("$name.png"))
    }

    private fun ComposeUiTest.settle(ms: Long = 600) {
        mainClock.advanceTimeBy(ms)
        waitForIdle()
    }

    private fun ComposeUiTest.open(app: DeskAppState): EditorState {
        val id = app.store.create(Scene.parse(xml))
        runBlocking { app.openNow(id) }
        waitUntil(timeoutMillis = 30_000) { app.engine.frame != null }
        mainClock.advanceTimeBy(1000)
        return app.editor!!
    }

    private fun ComposeUiTest.sizeTab(editor: EditorState, id: Long) {
        runOnIdle { editor.selectedId = id; editor.panel = EditorPanel.MoveTransform }
        settle()
        onNode(hasText("Size") and hasClickAction()).performClick()
        settle(1200)
    }

    private fun sides(editor: EditorState, id: Long): Pair<Float, Float> {
        val q = runBlocking { editor.engine.layerQuad(id, 0) }!!
        return hypot(q[2] - q[0], q[3] - q[1]) to hypot(q[6] - q[0], q[7] - q[1])
    }

    private fun EditorState.scaleOf(id: Long) = scene.layers.single { it.id == id }.scale.toList()

    @Test fun aNullIsScaledInPercentByTheRulerAndByTypingAndItsChildFollows() {
        System.setProperty("am.data", File("build/null-scale-data-${System.nanoTime()}").also { it.mkdirs() }.path)
        runSkikoComposeUiTest(size = Size(1280f, 800f)) {
            val app = DeskAppState()
            setContent { DeskApp(app) }
            val editor = open(app)
            sizeTab(editor, 9L)
            shot("null-size-tab")
            val before = sides(editor, 1L)
            assertEquals(400f, before.first, 0.5f)

            val boxes = onAllNodesWithText("100.0%").fetchSemanticsNodes()
            assertEquals("both scale boxes read 100.0%", 2, boxes.size)
            assertEquals(0, onAllNodesWithText("Width").fetchSemanticsNodes().size)
            assertEquals(1, onAllNodesWithText("X").fetchSemanticsNodes().size)
            assertEquals(1, onAllNodesWithText("Y").fetchSemanticsNodes().size)

            val box = boxes.minBy { it.boundsInRoot.left }.boundsInRoot
            val unit = box.height / 70f
            val rulerY = box.top + (160f + 189f - 42f) * unit
            onAllNodes(isRoot()).onFirst().performTouchInput {
                down(Offset(box.right + 40f * unit, rulerY))
                repeat(10) { moveBy(Offset(-12f, 0f)); advanceEventTime(16) }
                up()
            }
            settle()
            val dragged = editor.scaleOf(9L)
            println("DRAGGED $dragged")
            assertTrue("the ruler grows the null from 100% smoothly: $dragged", dragged[0] > 1.05f && dragged[0] < 3f)
            assertEquals(dragged[0], dragged[1], 1e-4f)
            shot("null-size-tab-dragged")
            val grown = sides(editor, 1L)
            assertEquals("the child follows the null", before.first * dragged[0], grown.first, 0.5f)
            assertEquals(before.second * dragged[1], grown.second, 0.5f)

            onAllNodes(hasText("%", substring = true)).filter(SemanticsMatcher("left box") { it.boundsInRoot.left == box.left }).onFirst().performMouseInput { click() }
            settle()
            val pad = editor.keypad
            assertNotNull("a click opens typing for the X scale", pad)
            assertEquals("%", pad!!.fields.single().unit)
            assertEquals(dragged[0] * 100f, pad.fields.single().value, 0.05f)
            runOnIdle { pad.onDone(listOf(250f)) }
            settle()
            assertEquals(listOf(2.5f, 2.5f), editor.scaleOf(9L))
            assertEquals(2, onAllNodesWithText("250.0%").fetchSemanticsNodes().size)
            val typed = sides(editor, 1L)
            assertEquals(before.first * 2.5f, typed.first, 0.5f)
            assertEquals(before.second * 2.5f, typed.second, 0.5f)
            shot("null-size-tab-typed")
        }
    }

    @Test fun aNullsScaleIsKeyframedFromTheSizeTab() {
        System.setProperty("am.data", File("build/null-scale-keys-${System.nanoTime()}").also { it.mkdirs() }.path)
        runSkikoComposeUiTest(size = Size(1280f, 800f)) {
            val app = DeskAppState()
            setContent { DeskApp(app) }
            val editor = open(app)
            sizeTab(editor, 9L)
            runOnIdle { editor.toggleKeyframe() }
            settle()
            runOnIdle { editor.frame = 18 }
            settle()
            val box = onAllNodesWithText("100.0%").fetchSemanticsNodes().minBy { it.boundsInRoot.left }.boundsInRoot
            onAllNodes(hasText("100.0%")).filter(SemanticsMatcher("left box") { it.boundsInRoot.left == box.left }).onFirst().performMouseInput { click() }
            settle()
            runOnIdle { editor.keypad!!.onDone(listOf(50f)) }
            settle()
            val keys = editor.scene.layers.single { it.id == 9L }.keyframes(PropRef.Scale)
            assertEquals(2, keys.size)
            assertEquals(listOf(0.5f, 0.5f), keys.last().v.split(",").map { it.trim().toFloat() })
        }
    }

    @Test fun otherLayersStillShowWidthAndHeightInPixels() {
        System.setProperty("am.data", File("build/null-scale-shape-${System.nanoTime()}").also { it.mkdirs() }.path)
        runSkikoComposeUiTest(size = Size(1280f, 800f)) {
            val app = DeskAppState()
            setContent { DeskApp(app) }
            val editor = open(app)
            sizeTab(editor, 1L)
            shot("shape-size-tab")
            assertEquals(1, onAllNodesWithText("400.0").fetchSemanticsNodes().size)
            assertEquals(1, onAllNodesWithText("200.0").fetchSemanticsNodes().size)
            assertEquals(0, onAllNodesWithText(".0%", substring = true).fetchSemanticsNodes().size)
            assertEquals(1, onAllNodesWithText("Width").fetchSemanticsNodes().size)
            onAllNodesWithText("400.0").onFirst().performMouseInput { click() }
            settle()
            val pad = editor.keypad!!
            assertEquals("Width", pad.fields.single().label)
            assertEquals(400f, pad.fields.single().value, 0.05f)
            assertEquals("", pad.fields.single().unit)
            runOnIdle { pad.onDone(listOf(800f)) }
            settle()
            assertEquals(listOf(2f, 2f), editor.scaleOf(1L))
            assertEquals(1, onAllNodesWithText("800.0").fetchSemanticsNodes().size)
        }
    }

    private fun ComposeUiTest.screen(editor: EditorState): (Float, Float) -> Offset {
        val b = app.absentmotion.ui.editor.DeskPreviewBounds.bounds
        val (scale, dx, dy) = app.absentmotion.ui.editor.previewFrame(b.width, b.height, 0f, 1080f, 1080f, editor.canvasZoom, editor.canvasPan)
        return { x, y -> Offset(b.left + dx + x * scale, b.top + dy + y * scale) }
    }

    @Test fun aSelectedNullHasAFrameAndDraggingItsCornerScalesItAndItsChild() {
        System.setProperty("am.data", File("build/null-scale-drag-${System.nanoTime()}").also { it.mkdirs() }.path)
        runSkikoComposeUiTest(size = Size(1280f, 800f)) {
            val app = DeskAppState()
            setContent { DeskApp(app) }
            val editor = open(app)
            runOnIdle { editor.selectedId = 9L; editor.panel = EditorPanel.Tools }
            settle(800)
            shot("null-preview-selected")
            val q = runBlocking { editor.engine.layerQuad(9L, 0) }!!
            println("NULLQUAD ${q.toList()}")
            assertEquals("the null has a frame a fifth of the picture wide", 216f, hypot(q[2] - q[0], q[3] - q[1]), 0.5f)
            val child = sides(editor, 1L)
            val at = screen(editor)
            val corner = at(q[4], q[5])
            val centre = at(540f, 540f)
            val target = centre + (corner - centre) * 1.5f
            onRoot().performMouseInput { moveTo(corner); press(); moveTo(corner + (target - corner) * 0.5f); moveTo(target); release() }
            settle(800)
            shot("null-preview-dragged")
            val s = editor.scaleOf(9L)
            assertEquals(1.5f, s[0], 0.02f)
            assertEquals(1.5f, s[1], 0.02f)
            val grown = sides(editor, 1L)
            assertEquals(child.first * s[0], grown.first, 0.5f)
            assertEquals(child.second * s[1], grown.second, 0.5f)
        }
    }

    @Test fun aPinchStartingOnASelectedNullScalesIt() {
        System.setProperty("am.data", File("build/null-scale-pinch-${System.nanoTime()}").also { it.mkdirs() }.path)
        runSkikoComposeUiTest(size = Size(1280f, 800f)) {
            val app = DeskAppState()
            setContent { DeskApp(app) }
            val editor = open(app)
            runOnIdle { editor.selectedId = 9L; editor.panel = EditorPanel.Tools }
            settle(800)
            val centre = screen(editor)(540f, 540f)
            onRoot().performTouchInput {
                down(0, centre)
                down(1, centre + Offset(40f, 0f))
                repeat(8) { moveTo(1, centre + Offset(40f + 5f * (it + 1), 0f)); advanceEventTime(16) }
                up(1)
                up(0)
            }
            settle()
            val s = editor.scaleOf(9L)
            println("PINCH $s")
            assertEquals(2f, s[0], 0.05f)
            assertEquals(2f, s[1], 0.05f)
        }
    }

    @Test fun theTransformSummaryShowsANullsScaleInPercentAndOtherLayersInPixels() {
        System.setProperty("am.data", File("build/null-scale-summary-${System.nanoTime()}").also { it.mkdirs() }.path)
        runSkikoComposeUiTest(size = Size(1280f, 800f)) {
            val app = DeskAppState()
            setContent {
                Box {
                    DeskApp(app)
                    app.editor?.let { e ->
                        Column(Modifier.align(Alignment.BottomStart)) {
                            for (id in listOf(9L, 1L)) e.scene.layers.firstOrNull { it.id == id }?.let { TransformSummary(e, it, Modifier.size(360.dp, 140.dp)) }
                        }
                    }
                }
            }
            val editor = open(app)
            settle(1200)
            assertEquals(1, onAllNodesWithText("X 100.0%   Y 100.0%").fetchSemanticsNodes().size)
            assertEquals(1, onAllNodesWithText("W 400.0   H 200.0").fetchSemanticsNodes().size)
            runOnIdle { editor.selectedId = 9L; editor.editSelected { it.withTransform("scale", 0.5f, 1.25f) } }
            settle(1200)
            assertEquals(1, onAllNodesWithText("X 50.0%   Y 125.0%").fetchSemanticsNodes().size)
            assertEquals(1, onAllNodesWithText("W 400.0   H 200.0").fetchSemanticsNodes().size)
        }
    }
}
