package app.absentmotion.pc

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.runSkikoComposeUiTest
import app.absentmotion.desk.DeskApp
import app.absentmotion.desk.DeskAppState
import app.absentmotion.editor.FreehandMode
import app.absentmotion.model.DrawTool
import app.absentmotion.model.Layer
import app.absentmotion.model.Scene
import app.absentmotion.model.Stroke
import app.absentmotion.model.StrokePoint
import app.absentmotion.model.StrokeTarget
import app.absentmotion.model.XmlNode
import app.absentmotion.model.strokes
import app.absentmotion.model.strokesIn
import app.absentmotion.model.withStroke
import app.absentmotion.model.withoutStrokes
import app.absentmotion.pc.engine.DesktopEngine
import app.absentmotion.ui.editor.DeskPreviewBounds
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.abs

@OptIn(ExperimentalTestApi::class)
class DeskPaintOnLayerTest {
    private val repo = File("..").canonicalFile
    private val created = mutableListOf<Pair<DeskAppState, String>>()

    @After fun removeWhatTheTestsCreated() {
        for ((app, id) in created) runCatching { app.store.delete(id) }
        created.clear()
    }

    private fun line(vararg xy: Float) = xy.toList().chunked(2).map { StrokePoint(it[0], it[1], 1f) }

    @Test fun paintStrokesLiveInsideTheLayerAndSurviveSaving() {
        val base = Layer(XmlNode("shape", mapOf("id" to "1", "s" to ".rect"), listOf(XmlNode("transform"))))
        val pen = Stroke(line(0f, 0f, 10f, 10f), 0xFFFF0000.toInt(), DrawTool.Pen, 6f)
        val eraser = Stroke(line(5f, 5f), -1, DrawTool.Eraser, 12f, 0.5f)
        val painted = base.withStroke(pen, StrokeTarget.Paint).withStroke(eraser, StrokeTarget.Paint)
        assertEquals(listOf(pen, eraser), painted.strokesIn(StrokeTarget.Paint))
        assertEquals("paint is not a drawing", emptyList<Stroke>(), painted.strokes)
        assertEquals(listOf("transform", "paint"), painted.node.children.map { it.name })
        val saved = Scene(XmlNode("scene", mapOf("width" to "100", "height" to "100"), listOf(painted.node))).toXml()
        assertEquals(listOf(pen, eraser), Scene.parse(saved).layers.single().strokesIn(StrokeTarget.Paint))
        assertEquals(listOf(eraser), painted.withoutStrokes(setOf(0), StrokeTarget.Paint).strokesIn(StrokeTarget.Paint))
        val drawing = Layer(XmlNode("drawing", mapOf("id" to "2"), listOf(XmlNode("transform")))).withStroke(pen)
        assertEquals(listOf("transform", "stroke"), drawing.node.children.map { it.name })
    }

    private val paint = """<paint>
<stroke color="#ffff0000" width="20.0" type="pen" points="-150.00,-50.00,1.00;150.00,-50.00,1.00" />
<stroke color="#ffffffff" width="30.0" type="eraser" points="50.00,-150.00,1.00;50.00,150.00,1.00" />
</paint>"""

    private fun shape(location: String = "200,200,0", scale: String = "1,1", opacity: String = "1", extra: String = paint) =
        """<shape id="1" label="Box" startTime="0" endTime="1000" fillType="color" s=".rect"><transform><location value="$location"/><scale value="$scale"/><opacity value="$opacity"/></transform>
<property name="size" type="vec2" value="100,100"/><fillColor value="#ff2040ff"/>$extra</shape>"""

    private fun scene(body: String) = Scene.parse("""<scene width="400" height="400" fps="30" totalTime="1000" bgcolor="#ff000000">$body</scene>""")

    private fun rgb(p: Int) = Triple(p shr 16 and 255, p shr 8 and 255, p and 255)
    private fun red(p: Int) = rgb(p).let { (r, g, b) -> r > 220 && g < 30 && b < 30 }
    private fun blue(p: Int) = rgb(p).let { (r, g, b) -> r in 20..50 && g in 50..80 && b > 230 }
    private fun black(p: Int) = rgb(p).let { (r, g, b) -> r < 12 && g < 12 && b < 12 }
    private fun expect(what: String, image: BufferedImage, x: Int, y: Int, test: (Int) -> Boolean) = assertTrue("$what at $x,$y: ${rgb(image.getRGB(x, y))}", test(image.getRGB(x, y)))

    @Test fun paintMovesWithTheLayerAndTheEraserCutsTheLayerItself() {
        DesktopEngine(repo.resolve("shared/assets"), repo).use { engine ->
            fun render(body: String): BufferedImage {
                engine.setScene(scene(body), repo)
                return BufferedImage(400, 400, BufferedImage.TYPE_INT_ARGB).also { it.createGraphics().drawImage(engine.render(0, 400, 400), 0, 0, null) }
            }
            val plain = render(shape(extra = ""))
            val painted = render(shape())
            expect("blue", plain, 200, 150, ::blue)
            expect("the pen stroke is on the box", painted, 200, 150, ::red)
            expect("the box shows where nothing was painted", painted, 200, 250, ::blue)
            expect("the eraser removes the box's own pixels", painted, 250, 250, ::black)
            expect("and the paint under it", painted, 250, 150, ::black)
            expect("paint stays inside the layer's box", painted, 60, 150, ::black)
            val moved = render(shape(location = "240,220,0"))
            expect("red", moved, 240, 170, ::red)
            expect("black", moved, 290, 270, ::black)
            val small = render(shape(scale = "0.5,0.5"))
            expect("paint scales with the layer", small, 200, 175, ::red)
            expect("blue", small, 200, 165, ::blue)
            val faded = render(shape(opacity = "0.5"))
            val (r, g, b) = rgb(faded.getRGB(200, 150))
            assertTrue("half opacity fades layer and paint together: $r,$g,$b", abs(r - 128) < 8 && g < 10 && b < 10)
            val nested = render("""<embedScene id="10" label="Group" startTime="0" endTime="1000"><transform><location value="200,200,0"/></transform>
<scene width="400" height="400" fps="30" totalTime="1000" bgcolor="#00000000">${shape()}</scene></embedScene>""")
            assertTrue("paint inside a group", red(nested.getRGB(200, 150)) && blue(nested.getRGB(200, 250)) && black(nested.getRGB(250, 250)) && black(nested.getRGB(60, 150)))
            val empty = render(shape(extra = "<paint/>"))
            assertTrue("an empty paint list draws like none", (0 until 400).all { y -> (0 until 400).all { x -> empty.getRGB(x, y) == plain.getRGB(x, y) } })
        }
    }

    private fun ComposeUiTest.shot(name: String) {
        waitForIdle()
        val dir = File("build/ui-shots/paint").also { it.mkdirs() }
        ImageIO.write(onAllNodes(isRoot()).onFirst().captureToImage().toAwtImage(), "png", dir.resolve("$name.png"))
    }

    @Test fun drawOnLayerPaintsTheSelectedLayerAndUndoes() {
        runSkikoComposeUiTest(size = Size(1280f, 800f)) {
            val app = DeskAppState()
            setContent { DeskApp(app) }
            val id = app.store.create(scene(shape(scale = "2,2", extra = ""))).also { created += app to it }
            runBlocking { app.openNow(id) }
            waitUntil(timeoutMillis = 30_000) { app.engine.frame != null }
            mainClock.advanceTimeBy(1000)
            val editor = app.editor!!
            runOnIdle { editor.selectedId = 1 }
            mainClock.advanceTimeBy(500)
            onAllNodesWithText("Draw on Layer").onFirst().performClick()
            mainClock.advanceTimeBy(500)
            val mode = editor.drawing as FreehandMode
            assertEquals(StrokeTarget.Paint, mode.target)
            assertEquals(1L, mode.layerId)
            runOnIdle { mode.pick(DrawTool.Pen); mode.resize(20f); mode.settings.smoothing = 0f }
            val c = DeskPreviewBounds.bounds.center
            onRoot().performMouseInput { moveTo(c - Offset(60f, 20f)); press(); for (i in 1..12) moveTo(c - Offset(60f - i * 10f, 20f), 16); release() }
            mainClock.advanceTimeBy(400)
            val layer = runOnIdle { editor.scene.layer(1)!! }
            val stroke = layer.strokesIn(StrokeTarget.Paint).single()
            assertEquals("the brush keeps its size on screen when the layer is scaled", 10f, stroke.width, 0.01f)
            assertTrue(layer.strokes.isEmpty())
            assertEquals("shape", layer.kind)
            shot("draw-on-layer")
            runOnIdle { editor.undo() }
            assertTrue(runOnIdle { editor.scene.layer(1)!!.strokesIn(StrokeTarget.Paint).isEmpty() })
            runBlocking { app.closeEditor() }
        }
    }
}
