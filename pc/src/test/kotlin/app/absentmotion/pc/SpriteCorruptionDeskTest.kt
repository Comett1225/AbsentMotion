package app.absentmotion.pc

import app.absentmotion.model.Scene
import app.absentmotion.pc.engine.DesktopEngine
import java.awt.Color
import java.awt.image.BufferedImage
import java.awt.image.DataBufferInt
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.abs
import org.junit.Assert.assertTrue
import org.junit.Test

class SpriteCorruptionDeskTest {
    private val root = File(System.getProperty("am.repo") ?: "..").canonicalFile
    private val out = File("build/sprite-corruption").canonicalFile
    private val w = 240
    private val h = 240

    private fun picture(): String {
        out.mkdirs()
        val image = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val inside = x in 48 until 192 && y in 36 until 204
                val v = if (!inside) 16 else if ((x / 12) % 2 == 0) 235 else 90
                image.setRGB(x, y, Color(v, v, v).rgb)
            }
        }
        val file = File(out, "stripes.png")
        ImageIO.write(image, "png", file)
        return file.toURI().toString().replaceFirst("file:/", "file:///")
    }

    private fun scene(uri: String, effect: String) = Scene.parse(
        """<scene title="sc" width="$w" height="$h" fps="30" totalTime="2000" bgcolor="#ff000000">
<media uri="$uri" filename="stripes.png" title="stripes.png" type="image/png" width="$w" height="$h"/>
<shape id="1" startTime="0" endTime="2000" fillType="media" fillImage="$uri" mediaFillMode="fill" s=".rect">
<transform><location value="${w / 2},${h / 2},0"/></transform>
<property name="size" type="vec2" value="${w / 2},${h / 2}"/>$effect</shape></scene>"""
    )

    private fun renderPixels(engine: DesktopEngine, uri: String, effect: String, time: Int): IntArray {
        engine.setScene(scene(uri, effect), root)
        val image = engine.render(time, w, h)
        return (image.raster.dataBuffer as DataBufferInt).data.copyOf()
    }

    @Test fun spriteCorruptionTearsSlicesSplitsChannelsAndQuantizesTime() {
        val uri = picture()
        DesktopEngine(root.resolve("shared/assets"), root).use { engine ->
            assertTrue(engine.loadErrors["spritecorruption"].orEmpty(), "spritecorruption" !in engine.loadErrors)
            val plain = renderPixels(engine, uri, "", 100)
            val fx = """<effect id="absent.spritecorruption" hidden="false">
<property name="slices" type="float" value="12"/>
<property name="offsetMin" type="float" value="-14"/>
<property name="offsetMax" type="float" value="30"/>
<property name="density" type="float" value="0.75"/>
<property name="channelSplit" type="float" value="8"/>
<property name="blockSize" type="float" value="16"/>
<property name="blocks" type="float" value="0.35"/>
<property name="staticAmount" type="float" value="0.25"/>
<property name="rate" type="float" value="4"/>
<property name="burst" type="float" value="0"/>
<property name="pixelSnap" type="bool" value="true"/>
<property name="seed" type="float" value="2"/>
</effect>"""
            val stepA1 = renderPixels(engine, uri, fx, 50)
            val stepA2 = renderPixels(engine, uri, fx, 150)
            val stepB = renderPixels(engine, uri, fx, 350)

            val changed = plain.indices.count { i ->
                abs(((stepA1[i] ushr 16) and 255) - ((plain[i] ushr 16) and 255)) > 16 ||
                    abs(((stepA1[i] ushr 8) and 255) - ((plain[i] ushr 8) and 255)) > 16 ||
                    abs((stepA1[i] and 255) - (plain[i] and 255)) > 16
            }
            assertTrue("sprite corruption should visibly displace/corrupt pixels: $changed", changed > w * h / 10)

            val splitColored = stepA1.count { p ->
                val r = (p ushr 16) and 255
                val g = (p ushr 8) and 255
                val b = p and 255
                maxOf(r, g, b) - minOf(r, g, b) > 25
            }
            assertTrue("channel split should create RGB fringes on greyscale stripes: $splitColored", splitColored > w * h / 30)

            assertTrue("frames in the same quantized step must match", stepA1.contentEquals(stepA2))

            val stepDiff = stepA1.indices.count { i -> stepA1[i] != stepB[i] }
            assertTrue("frames in different quantized steps must jump: $stepDiff", stepDiff > w * h / 20)
        }
    }
}
