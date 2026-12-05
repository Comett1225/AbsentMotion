package app.absentmotion.pc

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.asSkiaPath
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.runSkikoComposeUiTest
import app.absentmotion.desk.DeskApp
import app.absentmotion.desk.DeskAppState
import app.absentmotion.editor.FreehandMode
import app.absentmotion.editor.Pressure
import app.absentmotion.editor.startFreehand
import app.absentmotion.model.BrushPreset
import app.absentmotion.model.DrawTool
import app.absentmotion.model.Scene
import app.absentmotion.model.Stroke
import app.absentmotion.model.StrokePoint
import app.absentmotion.pc.engine.DesktopEngine
import app.absentmotion.ui.editor.DeskPreviewBounds
import app.absentmotion.ui.editor.strokeShape
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

@OptIn(ExperimentalTestApi::class)
class DeskStrokeGapTest {
    private val repo = File("..").canonicalFile
    private val created = mutableListOf<Pair<DeskAppState, String>>()

    @After fun removeWhatTheTestsCreated() {
        for ((app, id) in created) runCatching { app.store.delete(id) }
        created.clear()
    }

    private fun zigzag(cx: Float, cy: Float, reach: Float = 60f, swings: Int = 14) = buildList {
        for (k in 0..swings) {
            val y = cy - 14f + k * 2f
            val from = if (k % 2 == 0) -reach else reach
            add(StrokePoint(cx + from, y, 1f))
            add(StrokePoint(cx, y + 1f, 1f))
        }
        add(StrokePoint(cx + if (swings % 2 == 0) reach else -reach, cy + 16f, 1f))
    }

    private fun gaps(points: List<StrokePoint>, covered: (Int, Int) -> Boolean): List<Pair<Int, Int>> = buildList {
        for (i in 0 until points.size - 1) for (step in 0..10) {
            val a = points[i]
            val b = points[i + 1]
            val x = Math.round(a.x + (b.x - a.x) * step / 10f)
            val y = Math.round(a.y + (b.y - a.y) * step / 10f)
            if (!covered(x, y)) add(x to y)
        }
    }

    private fun drawnWhileDrawing(points: List<StrokePoint>, tool: DrawTool, width: Float): org.jetbrains.skia.Bitmap {
        val (path, filled) = strokeShape(points, tool, width)
        val bitmap = org.jetbrains.skia.Bitmap().apply { allocN32Pixels(400, 400) }
        val canvas = org.jetbrains.skia.Canvas(bitmap)
        canvas.clear(0xFF000000.toInt())
        val paint = org.jetbrains.skia.Paint().apply {
            color = -1
            isAntiAlias = true
            if (!filled) {
                mode = org.jetbrains.skia.PaintMode.STROKE
                strokeWidth = width
                strokeCap = org.jetbrains.skia.PaintStrokeCap.ROUND
                strokeJoin = org.jetbrains.skia.PaintStrokeJoin.ROUND
            }
        }
        canvas.drawPath(path.path.asSkiaPath(), paint)
        return bitmap
    }

    @Test fun fastBackAndForthStrokesStayInOnePieceWhileDrawing() {
        val points = zigzag(200f, 200f)
        for (tool in listOf(DrawTool.Brush, DrawTool.Pen)) {
            val image = drawnWhileDrawing(points, tool, 24f)
            val holes = gaps(points) { x, y -> (image.getColor(x, y) shr 16 and 255) > 200 }
            val png = org.jetbrains.skia.Image.makeFromBitmap(image).encodeToData(org.jetbrains.skia.EncodedImageFormat.PNG)!!.bytes
            File("build/ui-shots/drawing").also { it.mkdirs() }.resolve("zigzag-live-${tool.xml}.png").writeBytes(png)
            assertTrue("$tool has ${holes.size} gaps along a fast zigzag while drawing, first at ${holes.take(4)}", holes.isEmpty())
        }
    }

    @Test fun fastBackAndForthStrokesStayInOnePieceWhenSaved() {
        val points = zigzag(0f, 0f)
        DesktopEngine(repo.resolve("shared/assets"), repo).use { engine ->
            for (preset in listOf(BrushPreset.Classic, BrushPreset.Hard, BrushPreset.Airbrush, BrushPreset.Pencil)) for (tool in listOf(DrawTool.Brush, DrawTool.Pen)) {
                if (tool == DrawTool.Pen && preset != BrushPreset.Classic) continue
                val stroke = Stroke(points, -1, tool, 24f, preset.hardness, preset.look.takeIf { tool == DrawTool.Brush })
                engine.setScene(Scene.parse("""<scene width="400" height="400" fps="30" totalTime="1000" bgcolor="#ff000000">
<drawing id="1" label="D" startTime="0" endTime="1000" fillType="none"><transform><location value="200,200,0"/></transform>${stroke.toNode().toXml().substringAfter("?>").trim()}</drawing></scene>"""), repo)
                val image = BufferedImage(400, 400, BufferedImage.TYPE_INT_ARGB).also { it.createGraphics().drawImage(engine.render(0, 400, 400), 0, 0, null) }
                val holes = gaps(points.map { StrokePoint(it.x + 200f, it.y + 200f, 1f) }) { x, y -> (image.getRGB(x, y) and 255) > 25 }
                assertTrue("${preset.name} ${tool.xml} has ${holes.size} gaps along a fast zigzag, first at ${holes.take(4)}", holes.isEmpty())
            }
        }
    }

    private fun ComposeUiTest.shot(name: String) {
        waitForIdle()
        val dir = File("build/ui-shots/drawing").also { it.mkdirs() }
        ImageIO.write(onAllNodes(isRoot()).onFirst().captureToImage().toAwtImage(), "png", dir.resolve("$name.png"))
    }

    @Test fun aFastZigzagWithTheMouseShowsNoGapsWhileTheButtonIsDown() {
        runSkikoComposeUiTest(size = Size(1280f, 800f)) {
            val app = DeskAppState()
            setContent { DeskApp(app) }
            val id = app.store.create(Scene.parse("""<scene width="1080" height="1080" fps="30" totalTime="3000" bgcolor="#ff202020"></scene>""")).also { created += app to it }
            runBlocking { app.openNow(id) }
            waitUntil(timeoutMillis = 30_000) { app.engine.frame != null }
            mainClock.advanceTimeBy(1000)
            val editor = app.editor!!
            runOnIdle { editor.startFreehand() }
            mainClock.advanceTimeBy(500)
            val mode = editor.drawing as FreehandMode
            runOnIdle { mode.pick(DrawTool.Brush); mode.pressure = Pressure.Off; mode.choose(BrushPreset.Classic); mode.resize(48f); mode.settings.smoothing = 0f; mode.recolour(0xFFFFFFFF.toInt()) }
            val c = DeskPreviewBounds.bounds.center
            val path = zigzag(c.x, c.y, 90f)
            onRoot().performMouseInput {
                moveTo(Offset(path[0].x, path[0].y)); press()
                for (p in path.drop(1)) moveTo(Offset(p.x, p.y), 8)
            }
            mainClock.advanceTimeBy(100)
            waitForIdle()
            val live = onAllNodes(isRoot()).onFirst().captureToImage().toAwtImage()
            shot("zigzag-mouse-while-drawing")
            val last = path.last()
            val holes = gaps(path) { x, y -> live.getRGB(x, y) and 255 > 200 || Math.hypot(x - last.x.toDouble(), y - last.y.toDouble()) < 40 }
            onRoot().performMouseInput { release() }
            mainClock.advanceTimeBy(400)
            shot("zigzag-mouse-after-release")
            assertTrue("the live stroke has ${holes.size} gaps, first at ${holes.take(4)}", holes.isEmpty())
            runBlocking { app.closeEditor() }
        }
    }
}
