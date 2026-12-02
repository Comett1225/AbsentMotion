package app.absentmotion.pc

import androidx.compose.foundation.layout.Box
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.SkikoComposeUiTest
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropTransferAction
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.filter
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMultiModalInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.runSkikoComposeUiTest
import app.absentmotion.desk.DeskApp
import app.absentmotion.desk.DeskAppState
import app.absentmotion.desk.DeskKeys
import app.absentmotion.desk.DeskLibrary
import app.absentmotion.editor.EditorState
import app.absentmotion.editor.MultiSelect
import app.absentmotion.model.Scene
import app.absentmotion.ui.editor.DeskDrop
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Font
import java.awt.GradientPaint
import java.awt.Graphics2D
import java.awt.Polygon
import java.awt.RenderingHints
import java.awt.Toolkit
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.Transferable
import java.awt.geom.RoundRectangle2D
import java.awt.image.BufferedImage
import java.awt.image.DataBufferByte
import java.io.File
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageTypeSpecifier
import javax.imageio.metadata.IIOMetadataNode

@OptIn(ExperimentalTestApi::class)
class PasteDropVideoTest {
    private val out = System.getProperty("am.videos")?.let(::File)
    private val mac = System.getProperty("os.name").lowercase().contains("mac")
    private val commandKey = if (mac) Key.MetaLeft else Key.CtrlLeft
    private val paste = if (mac) "⌘ V" else "Ctrl + V"
    private val width = 1280
    private val height = 800

    private inner class Film(name: String, private val test: ComposeUiTest) {
        private val process = ProcessBuilder(
            System.getProperty("am.ffmpeg") ?: "ffmpeg", "-y", "-loglevel", "error", "-f", "rawvideo", "-pix_fmt", "bgr24", "-s", "${width}x$height", "-r", "20", "-i", "-",
            "-c:v", "libx264", "-pix_fmt", "yuv420p", "-crf", "20", "-movflags", "+faststart", out!!.resolve("$name.mp4").path,
        ).redirectErrorStream(true).start()
        private val pipe = process.outputStream.buffered(1 shl 20)
        var cursor = Offset(width * .75f, height * .45f)
        var ghost: BufferedImage? = null
        var caption = ""
        var keys = ""
        var clipboard: BufferedImage? = null
        var clipboardLabel = ""
        private var last: ByteArray? = null

        fun frame() {
            val shot = test.onAllNodes(isRoot()).onFirst().captureToImage().toAwtImage()
            val image = BufferedImage(width, height, BufferedImage.TYPE_3BYTE_BGR)
            val g = image.createGraphics()
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
            g.drawImage(shot, 0, 0, width, height, null)
            clipboard?.let { card(g, it) }
            if (caption.isNotEmpty()) captionBar(g)
            if (keys.isNotEmpty()) badge(g)
            ghost?.let { g.composite = java.awt.AlphaComposite.getInstance(java.awt.AlphaComposite.SRC_OVER, .75f); g.drawImage(it, cursor.x.toInt() + 14, cursor.y.toInt() + 16, null); g.composite = java.awt.AlphaComposite.SrcOver }
            arrow(g)
            g.dispose()
            last = (image.raster.dataBuffer as DataBufferByte).data
            pipe.write(last!!)
        }

        fun hold(ms: Int) = repeat(ms / 50) { test.mainClock.advanceTimeBy(50); frame() }

        fun until(timeoutMs: Int = 30_000, done: () -> Boolean) {
            var waited = 0
            while (!done()) {
                check(waited < timeoutMs) { "timed out" }
                last?.let { pipe.write(it) }
                Thread.sleep(50)
                waited += 50
            }
            test.waitForIdle()
            frame()
        }

        fun glide(to: Offset, ms: Int, each: (Offset) -> Unit = {}) {
            val from = cursor
            val steps = (ms / 50).coerceAtLeast(1)
            for (i in 1..steps) {
                val t = i / steps.toFloat()
                val eased = t * t * (3 - 2 * t)
                cursor = from + (to - from) * eased
                each(cursor)
                test.mainClock.advanceTimeBy(50)
                frame()
            }
        }

        fun idle(block: () -> Unit) = test.runOnIdle(block)

        fun onRootInput(block: androidx.compose.ui.test.MultiModalInjectionScope.() -> Unit) = test.onRoot().performMultiModalInput(block)

        fun pasteKeys() {
            keys = paste
            hold(500)
            test.onRoot().performKeyInput { keyDown(commandKey); pressKey(Key.V); keyUp(commandKey) }
        }

        @OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.ui.InternalComposeUiApi::class)
        @Suppress("INVISIBLE_REFERENCE", "INVISIBLE_MEMBER")
        fun dragTo(to: Offset, transfer: Transferable, ms: Int, via: Offset? = null) {
            val root = (test as SkikoComposeUiTest).scene.rootDragAndDropNode
            fun event(at: Offset) = DragAndDropEvent(DragAndDropTransferAction.Copy, transfer, at)
            test.runOnIdle { check(root.acceptDragAndDropTransfer(event(cursor))); root.onEntered(event(cursor)) }
            val move: (Offset) -> Unit = { at -> test.runOnIdle { root.onMoved(event(at)) } }
            if (via != null) glide(via, ms / 2, move)
            glide(to, if (via != null) ms / 2 else ms, move)
            hold(600)
            test.runOnIdle { val e = event(to); try { check(root.onDrop(e)) } finally { root.onEnded(e) } }
        }

        fun close() {
            pipe.close()
            check(process.waitFor() == 0) { process.inputStream.readAllBytes().decodeToString() }
        }

        private fun arrow(g: Graphics2D) {
            val x = cursor.x.toInt()
            val y = cursor.y.toInt()
            val shape = Polygon(intArrayOf(x, x, x + 5, x + 9, x + 12, x + 8, x + 14), intArrayOf(y, y + 19, y + 14, y + 22, y + 21, y + 13, y + 13), 7)
            g.color = Color.BLACK
            g.fill(shape)
            g.color = Color.WHITE
            g.stroke = BasicStroke(1.5f)
            g.draw(shape)
        }

        private fun captionBar(g: Graphics2D) {
            g.font = Font(Font.SANS_SERIF, Font.BOLD, 22)
            val w = g.fontMetrics.stringWidth(caption) + 48
            val box = RoundRectangle2D.Float((width - w) / 2f, 18f, w.toFloat(), 46f, 22f, 22f)
            g.color = Color(0, 0, 0, 200)
            g.fill(box)
            g.color = Color.WHITE
            g.drawString(caption, (width - w) / 2 + 24, 49)
        }

        private fun badge(g: Graphics2D) {
            g.font = Font(Font.SANS_SERIF, Font.BOLD, 34)
            val w = g.fontMetrics.stringWidth(keys) + 44
            val box = RoundRectangle2D.Float((width - w) / 2f, 76f, w.toFloat(), 60f, 16f, 16f)
            g.color = Color(255, 255, 255, 235)
            g.fill(box)
            g.color = Color(29, 107, 214)
            g.stroke = BasicStroke(3f)
            g.draw(box)
            g.color = Color(20, 24, 32)
            g.drawString(keys, (width - w) / 2 + 22, 118)
        }

        private fun card(g: Graphics2D, picture: BufferedImage) {
            val x = width - 236
            val y = 150
            g.color = Color(0, 0, 0, 190)
            g.fill(RoundRectangle2D.Float(x.toFloat(), y.toFloat(), 220f, 176f, 16f, 16f))
            g.color = Color.WHITE
            g.font = Font(Font.SANS_SERIF, Font.BOLD, 15)
            g.drawString(clipboardLabel, x + 12, y + 24)
            val scale = minOf(196f / picture.width, 130f / picture.height)
            val w = (picture.width * scale).toInt()
            val h = (picture.height * scale).toInt()
            g.drawImage(picture, x + 12 + (196 - w) / 2, y + 36 + (130 - h) / 2, w, h, null)
        }
    }

    private fun picture(w: Int, h: Int, top: Color, bottom: Color, sun: Color): BufferedImage = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB).also { image ->
        val g = image.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.paint = GradientPaint(0f, 0f, top, 0f, h.toFloat(), bottom)
        g.fillRect(0, 0, w, h)
        g.color = sun
        g.fillOval(w / 2 - h / 5, h / 3, h * 2 / 5, h * 2 / 5)
        g.color = Color(20, 30, 40)
        g.fillRect(0, h * 3 / 4, w, h / 4)
        g.dispose()
    }

    private fun bouncingGif(file: File): File {
        file.parentFile.mkdirs()
        val writer = ImageIO.getImageWritersByFormatName("gif").next()
        ImageIO.createImageOutputStream(file).use { stream ->
            writer.output = stream
            writer.prepareWriteSequence(null)
            for (i in 0 until 16) {
                val image = BufferedImage(360, 360, BufferedImage.TYPE_INT_RGB)
                val g = image.createGraphics()
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                g.color = Color(255, 214, 64)
                g.fillRect(0, 0, 360, 360)
                val bounce = (kotlin.math.abs(kotlin.math.sin(i / 16.0 * Math.PI)) * 200).toInt()
                g.color = Color(232, 64, 87)
                g.fillOval(120, 250 - bounce, 120, 110)
                g.color = Color(30, 30, 30)
                g.fillRect(40, 340, 280, 8)
                g.dispose()
                val meta = writer.getDefaultImageMetadata(ImageTypeSpecifier.createFromRenderedImage(image), null)
                val format = meta.nativeMetadataFormatName
                val root = meta.getAsTree(format) as IIOMetadataNode
                (root.getElementsByTagName("GraphicControlExtension").item(0) as IIOMetadataNode).setAttribute("delayTime", "6")
                meta.setFromTree(format, root)
                writer.writeToSequence(IIOImage(image, null, meta), null)
            }
            writer.endWriteSequence()
        }
        return file
    }

    private fun record(name: String, scene: Scene, body: Film.(DeskAppState, EditorState) -> Unit) {
        System.setProperty("am.data", File("build/pastedrop-video-$name").also { it.deleteRecursively() }.absolutePath)
        runSkikoComposeUiTest(size = Size(width.toFloat(), height.toFloat())) {
            val app = DeskAppState()
            setContent { Box(Modifier.onPreviewKeyEvent { DeskKeys.handle(app, it) }) { DeskApp(app) } }
            runBlocking { app.openNow(app.store.create(scene)) }
            waitUntil(timeoutMillis = 30_000) { app.engine.frame != null }
            mainClock.advanceTimeBy(1000)
            if (DeskDrop.library.isEmpty) onAllNodesWithText("Media", substring = false).filter(hasClickAction()).onFirst().performClick()
            mainClock.advanceTimeBy(500)
            mainClock.autoAdvance = false
            val film = Film(name, this)
            try { film.body(app, app.editor!!) } finally {
                film.close()
                mainClock.autoAdvance = true
                MultiSelect.clear()
                runBlocking { app.closeEditor() }
            }
        }
    }

    private fun project() = Scene.parse(File("../testdata/scenes/styles.xml").readText())

    private fun put(transfer: Transferable) = Toolkit.getDefaultToolkit().systemClipboard.setContents(transfer, null)

    @Test fun videos() {
        assumeTrue(out != null)
        out!!.mkdirs()
        val sunset = picture(640, 360, Color(255, 140, 66), Color(120, 40, 120), Color(255, 230, 120))
        val sea = picture(640, 400, Color(70, 170, 230), Color(20, 60, 120), Color(255, 255, 255))
        val dance = bouncingGif(File("build/pastedrop-video-files/bounce.gif").absoluteFile)
        val media = File("../testdata/media").canonicalFile

        record("1-paste-image", project()) { _, state ->
            put(PasteTransfer(mapOf(DataFlavor.imageFlavor to sunset, HtmlFlavor to "<img src=\"https://example.com/sunset.png\">")))
            idle { state.frame = 20 }
            clipboard = sunset; clipboardLabel = "Clipboard: Copy Image"
            caption = "A picture was copied in a browser"
            hold(1200)
            caption = "Press $paste in the editor"
            val before = state.scene.layers.size
            pasteKeys()
            keys = ""
            until { state.scene.layers.size > before && !state.addingMedia }
            caption = "Added at the playhead on a new layer, and to the Media panel"
            hold(2600)
        }

        record("2-paste-gif", project()) { _, state ->
            put(PasteTransfer(mapOf(DataFlavor.javaFileListFlavor to listOf(dance))))
            idle { state.frame = 0 }
            clipboard = ImageIO.read(dance); clipboardLabel = "Clipboard: bounce.gif"
            caption = "A GIF file was copied in the file manager"
            hold(1200)
            caption = "Press $paste"
            val before = state.scene.layers.size
            pasteKeys()
            keys = ""
            until { state.scene.layers.size > before && !state.addingMedia }
            caption = "The GIF is added and stays animated"
            hold(800)
            idle { state.frame = 0; state.playing = true }
            hold(1400)
            idle { state.playing = false; state.frame = 0; state.playing = true }
            hold(1400)
            idle { state.playing = false }
            hold(400)
        }

        record("3-paste-video-file", project()) { _, state ->
            val video = media.resolve("test-video.mp4")
            put(PasteTransfer(mapOf(DataFlavor.javaFileListFlavor to listOf(video))))
            idle { state.frame = 0 }
            clipboard = null
            caption = "A video file was copied in the file manager"
            hold(1200)
            caption = "Press $paste"
            val before = state.scene.layers.size
            pasteKeys()
            keys = ""
            until { state.scene.layers.size > before && !state.addingMedia }
            caption = "The video is added as a clip"
            hold(800)
            idle { state.playing = true }
            hold(3000)
            idle { state.playing = false }
            hold(400)
        }

        record("4-drop-from-browser-to-media", project()) { _, state ->
            val pngs = DeskLibrary.files(setOf("png")).size
            val layers = state.scene.layers.size
            val library = DeskDrop.library
            caption = "Drag a picture from a browser onto the Media panel"
            cursor = Offset(width - 60f, 240f)
            hold(800)
            ghost = thumbnail(sea)
            val transfer = PasteTransfer(mapOf(HtmlFlavor to "<img src=\"https://example.com/sea.png\">", DataFlavor.imageFlavor to sea))
            dragTo(library.center, transfer, 1600)
            ghost = null
            until { DeskLibrary.files(setOf("png")).size > pngs }
            caption = "It is added to the Media panel only, with no new layer"
            hold(2600)
            check(state.scene.layers.size == layers)
        }

        record("5-drop-onto-timeline", project()) { _, state ->
            val y = (560..790 step 4).first { DeskDrop.frameAt(Offset(700f, it.toFloat())) != null } + 30f
            val target = (300..1200 step 4).map { Offset(it.toFloat(), y) }.first { (DeskDrop.frameAt(it) ?: 0) >= 45 }
            val before = state.scene.layers.size
            caption = "Drag a picture from a browser onto the timeline"
            cursor = Offset(width - 60f, 260f)
            hold(800)
            ghost = thumbnail(sunset)
            val transfer = PasteTransfer(mapOf(HtmlFlavor to "<img src=\"https://example.com/sunset.png\">", DataFlavor.imageFlavor to sunset))
            dragTo(target, transfer, 1800, via = Offset(target.x + 260f, target.y))
            ghost = null
            until { state.scene.layers.size > before && !state.addingMedia }
            caption = "A new layer starts where it was dropped"
            hold(2800)
        }

        val rows = Scene.parse(
            """<?xml version='1.0' encoding='UTF-8' ?><scene title="Rows" width="1080" height="1920" totalTime="5999" fps="30" bgcolor="#ff101820">""" +
                (1..30).joinToString("") { i -> """<shape id="${9000 + i}" label="Clip $i" startTime="${(i % 5) * 300}" endTime="${5999 - (i % 4) * 400}" fillType="color" mediaFillMode="fill" s=".rect"><fillColor value="#ff${listOf("1d6bd6", "d6731d", "2fa36b", "a33f9e")[i % 4]}" /><property name="size" type="vec2"><kf t="0" v="${80 + i * 12},${80 + i * 12}" /></property></shape>""" } +
                "</scene>",
        )
        record("6-shift-drag-box-select", rows) { _, _ ->
            val top = (520..790 step 2).first { DeskDrop.frameAt(Offset(700f, it.toFloat())) != null }
            val bottom = (790 downTo top step 2).first { DeskDrop.frameAt(Offset(700f, it.toFloat())) != null }
            val start = Offset(640f, top + 46f)
            caption = "Every row is full: hold Shift and drag over the clips"
            cursor = Offset(900f, top - 120f)
            hold(900)
            glide(start, 600)
            keys = "Shift + drag"
            hold(400)
            idle { }
            onRootInput { key { keyDown(Key.ShiftLeft) }; mouse { moveTo(start); press() } }
            val corner = Offset(1000f, bottom - 6f)
            glide(corner, 1200) { at -> onRootInput { mouse { moveTo(at) } } }
            caption = "Near the edge the timeline scrolls, so rows out of view are reached"
            hold(2400)
            idle { }
            onRootInput { mouse { release() }; key { keyUp(Key.ShiftLeft) } }
            keys = ""
            caption = "${MultiSelect.ids.size} clips selected"
            hold(2400)
        }
    }

    private fun thumbnail(picture: BufferedImage): BufferedImage {
        val w = 140
        val h = (picture.height * w / picture.width.toFloat()).toInt()
        return BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB).also { it.createGraphics().apply { drawImage(picture, 0, 0, w, h, null); dispose() } }
    }
}
