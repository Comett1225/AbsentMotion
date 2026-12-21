package app.absentmotion.pc

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.runSkikoComposeUiTest
import app.absentmotion.desk.DeskApp
import app.absentmotion.desk.DeskAppState
import app.absentmotion.editor.EditorPanel
import app.absentmotion.effects.AddedEffectStore
import app.absentmotion.effects.readAddedEffects
import app.absentmotion.model.Scene
import app.absentmotion.model.addEffect
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Font
import java.awt.Polygon
import java.awt.RenderingHints
import java.awt.geom.RoundRectangle2D
import java.awt.image.BufferedImage
import java.awt.image.DataBufferByte
import java.io.File
import java.nio.file.Files
import kotlin.math.cos
import kotlin.math.sin

@OptIn(ExperimentalTestApi::class)
class ColourWheelVideoTest {
    private val out = System.getProperty("am.videos")?.let(::File)
    private val effects = System.getProperty("am.modderPack")?.let(::File)
    private val width = 1280
    private val height = 800

    private inner class Film(file: File, private val test: ComposeUiTest, private val app: DeskAppState) {
        private val process = ProcessBuilder(
            System.getProperty("am.ffmpeg") ?: "ffmpeg", "-y", "-loglevel", "error", "-f", "rawvideo", "-pix_fmt", "bgr24", "-s", "${width}x$height", "-r", "20", "-i", "-",
            "-c:v", "libx264", "-pix_fmt", "yuv420p", "-crf", "20", "-movflags", "+faststart", file.path,
        ).redirectErrorStream(true).start()
        private val pipe = process.outputStream.buffered(1 shl 20)
        var cursor = Offset(width * .5f, height * .5f)
        var caption = ""

        fun frame() {
            val shot = test.onAllNodes(isRoot()).onFirst().captureToImage().toAwtImage()
            val image = BufferedImage(width, height, BufferedImage.TYPE_3BYTE_BGR)
            val g = image.createGraphics()
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
            g.drawImage(shot, 0, 0, width, height, null)
            if (caption.isNotEmpty()) {
                g.font = Font(Font.SANS_SERIF, Font.BOLD, 22)
                val w = g.fontMetrics.stringWidth(caption) + 48
                g.color = Color(0, 0, 0, 200)
                g.fill(RoundRectangle2D.Float((width - w) / 2f, 18f, w.toFloat(), 46f, 22f, 22f))
                g.color = Color.WHITE
                g.drawString(caption, (width - w) / 2 + 24, 49)
            }
            val x = cursor.x.toInt()
            val y = cursor.y.toInt()
            val arrow = Polygon(intArrayOf(x, x, x + 5, x + 9, x + 12, x + 8, x + 14), intArrayOf(y, y + 19, y + 14, y + 22, y + 21, y + 13, y + 13), 7)
            g.color = Color.BLACK
            g.fill(arrow)
            g.color = Color.WHITE
            g.stroke = BasicStroke(1.5f)
            g.draw(arrow)
            g.dispose()
            pipe.write((image.raster.dataBuffer as DataBufferByte).data)
        }

        fun settle() {
            val before = app.engine.frame
            test.waitForIdle()
            var waited = 0
            while (app.engine.frame === before && waited < 400) { Thread.sleep(10); waited += 10 }
            test.mainClock.advanceTimeBy(50)
            test.waitForIdle()
        }

        fun hold(ms: Int) = repeat(ms / 50) { test.mainClock.advanceTimeBy(50); frame() }

        fun glide(to: Offset, ms: Int) {
            val from = cursor
            val steps = (ms / 50).coerceAtLeast(1)
            for (i in 1..steps) {
                val t = i / steps.toFloat()
                cursor = from + (to - from) * (t * t * (3 - 2 * t))
                test.mainClock.advanceTimeBy(50)
                frame()
            }
        }

        fun drag(points: List<Offset>) {
            glide(points.first(), 500)
            test.onRoot().performMouseInput { moveTo(points.first()); press() }
            settle()
            frame()
            for (p in points.drop(1)) {
                cursor = p
                test.onRoot().performMouseInput { moveTo(p) }
                settle()
                frame()
            }
            test.onRoot().performMouseInput { release() }
            settle()
            frame()
        }

        fun close() {
            pipe.close()
            check(process.waitFor() == 0) { process.inputStream.readAllBytes().decodeToString() }
        }
    }

    private fun ComposeUiTest.wheel(label: String): Rect {
        mainClock.autoAdvance = true
        onAllNodesWithContentDescription(label).onFirst().performScrollTo()
        waitForIdle()
        mainClock.autoAdvance = false
        return onAllNodesWithContentDescription(label).onFirst().fetchSemanticsNode().boundsInRoot
    }

    private fun arc(box: Rect, from: Float, to: Float, amount: Float, steps: Int): List<Offset> = List(steps + 1) { i ->
        val a = Math.toRadians((from + (to - from) * i / steps).toDouble())
        box.center + Offset(cos(a).toFloat(), sin(a).toFloat()) * (box.width / 2f * amount)
    }

    @Test fun colourWheels() {
        assumeTrue("pass -Dam.videos=<folder> and -PmodderPack=<folder with colorista.json and advanced-color-grading-2.json>", out != null && effects != null)
        out!!.mkdirs()
        System.setProperty("am.data", File("build/colour-wheel-video").also { it.deleteRecursively(); it.mkdirs() }.absolutePath)
        val work = Files.createTempDirectory("wheel-video").toFile()
        val added = listOf("colorista", "advanced-color-grading-2").map { name ->
            effects!!.resolve("$name.json").inputStream().use { readAddedEffects("$name.json", it, work) }.single()
        }
        val store = AddedEffectStore(android.content.Context().filesDir)
        added.forEach { store.put(it, null) }
        val image = File("../testdata/media/test-image.jpg").canonicalFile.toURI().toString().replaceFirst("file:/", "file:///")
        val scene = Scene.parse("""<scene width="1920" height="1080" fps="30" totalTime="4000" bgcolor="#ff101014"><shape id="7" startTime="0" endTime="4000" s=".rect" fillType="media" fillImage="$image" mediaFillMode="fill"><transform><location value="960,540,0"/></transform><property name="size" type="vec2" value="960,540"/></shape></scene>""")
        try {
            runSkikoComposeUiTest(size = Size(width.toFloat(), height.toFloat())) {
                val app = DeskAppState()
                setContent { DeskApp(app) }
                runBlocking { app.openNow(app.store.create(scene)) }
                waitUntil(timeoutMillis = 30_000) { app.engine.effects.value.definitions.isNotEmpty() && app.engine.frame != null }
                mainClock.advanceTimeBy(1000)
                val editor = app.editor!!
                runOnIdle {
                    editor.selectedId = 7
                    added.forEach { a -> editor.editSelected { it.addEffect(editor.engine.effects.value.find(a.definition.id)!!.instance()) } }
                    editor.panel = EditorPanel.Effects
                    editor.effectIndex = 0
                }
                mainClock.advanceTimeBy(1500)
                waitForIdle()
                mainClock.autoAdvance = false
                val film = Film(out.resolve("colour-wheels-desktop.mp4"), this, app)
                try {
                    film.caption = "Colorista: Shadows, Midtones and Highlights colour wheels"
                    film.settle()
                    film.hold(1500)
                    val shadows = wheel("Shadows")
                    film.drag(arc(shadows, 200f, 200f, 0.1f, 1) + arc(shadows, 200f, 260f, 1f, 30))
                    val highlights = wheel("Highlights")
                    film.drag(arc(highlights, 30f, 30f, 0.1f, 1) + arc(highlights, 30f, -30f, 1f, 30))
                    film.hold(800)
                    film.caption = "Advanced Color Grading 2: Gain and Lift colour wheels"
                    runOnIdle { editor.effectIndex = 1 }
                    film.settle()
                    film.hold(1000)
                    val gain = wheel("Gain")
                    film.drag(arc(gain, 200f, 200f, 0.1f, 1) + arc(gain, 200f, 20f, 0.85f, 45))
                    film.hold(600)
                    val lift = wheel("Lift")
                    film.drag(arc(lift, 220f, 220f, 0.1f, 1) + arc(lift, 220f, 330f, 0.8f, 30))
                    film.hold(1500)
                } finally {
                    film.close()
                    mainClock.autoAdvance = true
                    runBlocking { app.closeEditor() }
                }
            }
        } finally {
            work.deleteRecursively()
        }
    }
}
