package app.absentmotion.media

import android.content.Context
import android.net.Uri
import app.absentmotion.editor.FacePick
import app.absentmotion.editor.followObject
import java.awt.BasicStroke
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sqrt
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Test

class ObjectTrackFootageTest {
    private val out = File("build/object-track-footage").absoluteFile.also { it.mkdirs() }
    private val context = object : Context() {
        override fun getExternalFilesDir(type: String?): File = out
    }

    private class Clip(val file: File, val from: Double, val to: Double, val at: Double, val x: Float, val y: Float, val w: Float, val h: Float)

    private fun clips() = System.getenv("AM_TRACK_FOOTAGE").orEmpty().split(';').filter { it.isNotBlank() }.map { entry ->
        val p = entry.split('|')
        Clip(File(p[0]), p[1].toDouble(), p[2].toDouble(), p[3].toDouble(), p[4].toFloat(), p[5].toFloat(), p[6].toFloat(), p[7].toFloat())
    }

    private fun picture(rgb: RgbFrame): BufferedImage {
        val image = BufferedImage(rgb.width, rgb.height, BufferedImage.TYPE_INT_RGB)
        for (y in 0 until rgb.height) for (x in 0 until rgb.width) {
            val at = (y * rgb.width + x) * 3
            image.setRGB(x, y, ((rgb.pixels[at].toInt() and 255) shl 16) or ((rgb.pixels[at + 1].toInt() and 255) shl 8) or (rgb.pixels[at + 2].toInt() and 255))
        }
        return image
    }

    @Test fun realFootageIsFollowed() {
        val clips = clips()
        Assume.assumeTrue("AM_TRACK_FOOTAGE lists real clips as file|from s|to s|pick s|x|y|w|h (box as parts of the frame)", clips.isNotEmpty())
        val tracker = ObjectTracker(File("../shared/assets/${ObjectTracker.BACKBONE}").readBytes(), File("../shared/assets/${ObjectTracker.HEAD}").readBytes())
        tracker.use {
            for (clip in clips) FrameReader(context, Uri.fromFile(clip.file).toString()).use { reader ->
                val inside = reader.timestamps.filter { it >= (clip.from * 1e6).toLong() && it <= (clip.to * 1e6).toLong() }
                val wanted = inside.filterIndexed { i, _ -> i % maxOf(1, inside.size / 90) == 0 }
                val pts = wanted.minBy { abs(it - (clip.at * 1e6).toLong()) }
                var mediaWidth = 0
                var mediaHeight = 0
                runBlocking { reader.read(listOf(pts)) { _, yuv -> mediaWidth = yuv.width; mediaHeight = yuv.height } }
                val w = clip.w * mediaWidth
                val h = clip.h * mediaHeight
                val pick = FacePick(pts, FaceSpot(clip.x * mediaWidth, clip.y * mediaHeight, sqrt(w * h)))
                val shown = wanted.filterIndexed { i, _ -> i % maxOf(1, wanted.size / 8) == 0 }.take(8).toSet()
                val pictures = HashMap<Long, BufferedImage>()
                val began = System.nanoTime()
                val follow = runBlocking {
                    followObject(pick, w, h, wanted, 10, mediaWidth, mediaHeight, tracker, { batch, deliver ->
                        reader.read(batch) { p, yuv ->
                            val rgb = yuv.rgb(objectFactor(yuv.width, yuv.height))
                            if (p in shown) pictures[p] = picture(rgb)
                            deliver(p, rgb)
                        }
                    })
                }
                val found = follow.samples.toMap()
                val tall = 300
                val sheet = BufferedImage(shown.size * tall * mediaWidth / mediaHeight, tall, BufferedImage.TYPE_INT_RGB)
                val g = sheet.createGraphics()
                val aspect = sqrt(w / h)
                for ((i, p) in shown.sorted().withIndex()) {
                    val picture = pictures[p] ?: continue
                    val cell = tall * mediaWidth / mediaHeight
                    val scale = tall.toFloat() / mediaHeight
                    g.drawImage(picture, i * cell, 0, cell, tall, null)
                    val spot = found[p] ?: continue
                    g.color = if (p == pts) Color.YELLOW else Color.GREEN
                    g.stroke = BasicStroke(3f)
                    val bw = spot.size * aspect * scale
                    val bh = spot.size / aspect * scale
                    g.drawRect((i * cell + spot.x * scale - bw / 2).toInt(), (spot.y * scale - bh / 2).toInt(), bw.toInt(), bh.toInt())
                }
                g.dispose()
                ImageIO.write(sheet, "png", out.resolve(clip.file.nameWithoutExtension + "-track.png"))
                val ordered = wanted.mapNotNull { p -> found[p] }
                val jump = ordered.zipWithNext { a, b -> hypot(b.x - a.x, b.y - a.y) / a.size }.maxOrNull() ?: 0f
                println("${clip.file.name}: kept ${found.size} of ${wanted.size} frames, track ${follow.from}..${follow.to}, biggest step ${"%.2f".format(jump)} of the box, ${(System.nanoTime() - began) / 1_000_000 / wanted.size} ms a frame")
                assertTrue("${clip.file.name}: kept ${found.size} of ${wanted.size}", found.size >= wanted.size * 9 / 10)
                assertTrue("${clip.file.name}: the box jumped ${"%.2f".format(jump)} of its size", jump < 0.6f)
            }
        }
    }
}
