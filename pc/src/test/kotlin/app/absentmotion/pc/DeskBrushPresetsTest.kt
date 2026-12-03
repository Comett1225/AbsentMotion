package app.absentmotion.pc

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.runSkikoComposeUiTest
import app.absentmotion.desk.DeskApp
import app.absentmotion.desk.DeskAppState
import app.absentmotion.editor.FreehandMode
import app.absentmotion.editor.Pressure
import app.absentmotion.editor.startFreehand
import app.absentmotion.model.BrushLook
import app.absentmotion.model.BrushPreset
import app.absentmotion.model.DrawTool
import app.absentmotion.model.Scene
import app.absentmotion.model.Stroke
import app.absentmotion.model.StrokePoint
import app.absentmotion.model.XmlNode
import app.absentmotion.model.strokes
import app.absentmotion.pc.engine.DesktopEngine
import app.absentmotion.ui.editor.DeskPreviewBounds
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.sqrt

@OptIn(ExperimentalTestApi::class)
class DeskBrushPresetsTest {
    private val repo = File("..").canonicalFile
    private val created = mutableListOf<Pair<DeskAppState, String>>()

    @After fun removeWhatTheTestsCreated() {
        for ((app, id) in created) runCatching { app.store.delete(id) }
        created.clear()
    }

    private fun line(pressure: (Float) -> Float = { 1f }, vararg xy: Float) = xy.toList().chunked(2).let { pts ->
        pts.mapIndexed { i, p -> StrokePoint(p[0], p[1], pressure(i / (pts.size - 1f).coerceAtLeast(1f))) }
    }

    private fun straight(y: Float, pressure: (Float) -> Float = { 1f }) = line(pressure, *FloatArray(62) { if (it % 2 == 0) -150f + it / 2 * 10f else y })

    private fun stroke(preset: BrushPreset, points: List<StrokePoint>, width: Float = 40f) =
        Stroke(points, -1, DrawTool.Brush, width, preset.hardness, preset.look)

    @Test fun brushLooksAreSavedOnTheStrokeAndOldStrokesHaveNone() {
        for (preset in BrushPreset.entries) {
            val s = stroke(preset, straight(0f))
            assertEquals(preset.name, s, Stroke.parse(s.toNode()))
            assertEquals(preset.look?.brush, s.toNode()["brush"])
        }
        val classic = stroke(BrushPreset.Classic, straight(0f)).toNode()
        assertEquals(setOf("color", "width", "type", "points"), classic.attrs.keys)
        val old = XmlNode("stroke", mapOf("color" to "#ffff0000", "width" to "8.0", "type" to "brush", "points" to "0.00,0.00,0.50;10.00,10.00,1.00"))
        assertNull(Stroke.parse(old).look)
        val dip = stroke(BrushPreset.DipPen, straight(0f))
        assertTrue("a dip pen is thin under light pressure", dip.radius(0.1f) < dip.radius(1f) / 8)
        assertEquals("hard ignores pressure", stroke(BrushPreset.Hard, straight(0f)).radius(0.1f), 20f, 1e-4f)
    }

    private fun scene(strokes: List<Stroke>, effects: String = "") = Scene.parse("""<scene width="400" height="400" fps="30" totalTime="1000" bgcolor="#ff000000">
<drawing id="1" label="D" startTime="0" endTime="1000" fillType="none"><transform><location value="200,200,0"/></transform>${strokes.joinToString("") { it.toNode().toXml().substringAfter("?>").trim() }}$effects</drawing></scene>""")

    private fun DesktopEngine.draw(strokes: List<Stroke>, effects: String = ""): BufferedImage {
        setScene(scene(strokes, effects), repo)
        return BufferedImage(400, 400, BufferedImage.TYPE_INT_ARGB).also { it.createGraphics().drawImage(render(0, 400, 400), 0, 0, null) }
    }

    private fun BufferedImage.level(x: Int, y: Int) = getRGB(x, y) and 255

    private fun BufferedImage.same(other: BufferedImage) = (0 until 400).all { y -> (0 until 400).all { x -> getRGB(x, y) == other.getRGB(x, y) } }

    @Test fun eachBrushDrawsItsOwnWay() {
        DesktopEngine(repo.resolve("shared/assets"), repo).use { engine ->
            val classic = engine.draw(listOf(stroke(BrushPreset.Classic, straight(0f))))
            assertTrue("a hard brush at full pressure draws exactly like the classic brush", engine.draw(listOf(stroke(BrushPreset.Hard, straight(0f)))).same(classic))
            assertTrue(classic.level(200, 216) > 240)
            val soft = engine.draw(listOf(stroke(BrushPreset.Soft, straight(0f))))
            assertTrue("soft is strong in the middle: ${soft.level(200, 200)}", soft.level(200, 200) > 150)
            assertTrue("and fades towards its edge: ${soft.level(200, 216)}", soft.level(200, 216) < 150)
            val once = engine.draw(listOf(stroke(BrushPreset.Airbrush, straight(0f)))).level(200, 200)
            val twice = engine.draw(listOf(stroke(BrushPreset.Airbrush, straight(0f) + straight(0f).reversed()))).level(200, 200)
            assertTrue("airbrush builds up where it passes again: $once then $twice", once in 40..215 && twice > once + 20)
            val felt = engine.draw(listOf(stroke(BrushPreset.FeltTip, straight(0f)), stroke(BrushPreset.FeltTip, line({ 1f }, 0f, -150f, 0f, 150f))))
            val single = felt.level(100, 200)
            assertTrue("felt tip is a little see-through: $single", single in 150..215)
            assertTrue("and darker where two strokes cross: ${felt.level(200, 200)}", felt.level(200, 200) > single + 20)
            val looped = engine.draw(listOf(stroke(BrushPreset.FeltTip, straight(0f) + straight(0f).reversed())))
            assertEquals("but not where one stroke crosses itself", single.toDouble(), looped.level(100, 200).toDouble(), 3.0)
            val dip = engine.draw(listOf(stroke(BrushPreset.DipPen, straight(0f) { it })))
            fun thickness(image: BufferedImage, x: Int) = (150..250).count { image.level(x, it) > 128 }
            assertTrue("a dip pen grows with pressure: ${thickness(dip, 70)} then ${thickness(dip, 330)}", thickness(dip, 70) < 8 && thickness(dip, 330) > 30)
            fun roughness(image: BufferedImage): Double {
                val v = (60..340).map { image.level(it, 200).toDouble() }
                val mean = v.average()
                return sqrt(v.sumOf { (it - mean) * (it - mean) } / v.size)
            }
            val smooth = roughness(soft)
            for (preset in listOf(BrushPreset.Pencil, BrushPreset.Chalk)) {
                val grain = roughness(engine.draw(listOf(stroke(preset, straight(0f)))))
                assertTrue("${preset.name} has a grain: $grain against $smooth", grain > smooth + 10)
            }
            val half = engine.draw(listOf(stroke(BrushPreset.Airbrush, straight(0f))), """<effect id="absent.drawingprogress"><property name="end" type="float" value="0.5"/></effect>""")
            assertTrue("drawing progress reveals stamped strokes too", half.level(120, 200) > 20 && half.level(300, 200) == 0)
        }
    }

    private fun ComposeUiTest.shot(name: String) {
        waitForIdle()
        val dir = File("build/ui-shots/brushes").also { it.mkdirs() }
        ImageIO.write(onAllNodes(isRoot()).onFirst().captureToImage().toAwtImage(), "png", dir.resolve("$name.png"))
    }

    @Test fun theBrushTypeIsPickedInTheBrushSettings() {
        for ((w, h) in listOf(1280 to 800, 430 to 900)) runSkikoComposeUiTest(size = Size(w.toFloat(), h.toFloat())) {
            val app = DeskAppState()
            setContent { DeskApp(app) }
            val id = app.store.create(Scene.parse(repo.resolve("testdata/scenes/styles.xml").readText())).also { created += app to it }
            runBlocking { app.openNow(id) }
            waitUntil(timeoutMillis = 30_000) { app.engine.frame != null }
            mainClock.advanceTimeBy(1000)
            val editor = app.editor!!
            runOnIdle { editor.startFreehand() }
            mainClock.advanceTimeBy(500)
            val mode = editor.drawing as FreehandMode
            runOnIdle { mode.pick(DrawTool.Brush); mode.pressure = Pressure.Off; mode.choose(BrushPreset.Classic); mode.resize(24f); mode.settings.smoothing = 0f }
            if (w < 700) {
                onAllNodesWithContentDescription("Brush settings").onFirst().performClick()
                mainClock.advanceTimeBy(400)
            }
            onAllNodesWithText("Classic").onFirst().performScrollTo().performClick()
            mainClock.advanceTimeBy(400)
            shot("${w}x$h-brush-types")
            onAllNodesWithText("Airbrush").onLast().performClick()
            mainClock.advanceTimeBy(400)
            assertEquals(BrushPreset.Airbrush, runOnIdle { mode.preset })
            assertEquals(0f, runOnIdle { mode.settings.hardness })
            onAllNodesWithText("Advanced").onLast().performScrollTo().performClick()
            mainClock.advanceTimeBy(400)
            shot("${w}x$h-brush-advanced")
            runOnIdle { mode.look = mode.look!!.copy(spacing = 0.1f) }
            val c = DeskPreviewBounds.bounds.center
            onRoot().performMouseInput { moveTo(c - Offset(60f, 0f)); press(); for (i in 1..12) moveTo(c - Offset(60f - i * 10f, 0f), 16); release() }
            mainClock.advanceTimeBy(400)
            val look = runOnIdle { editor.scene.layer(mode.layerId)!!.strokes.single().look }
            assertEquals(BrushLook("airbrush", minSize = 1f, spacing = 0.1f, flow = 0.05f, fade = 0.8f), look)
            runOnIdle { mode.choose(BrushPreset.Classic); mode.settings.hardness = 1f }
            runBlocking { app.closeEditor() }
        }
    }
}
