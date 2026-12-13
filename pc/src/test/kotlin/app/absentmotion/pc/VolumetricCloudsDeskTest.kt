package app.absentmotion.pc

import app.absentmotion.model.Scene
import app.absentmotion.pc.engine.DesktopEngine
import java.awt.image.DataBufferInt
import java.io.File
import kotlin.math.abs
import org.junit.Assert.assertTrue
import org.junit.Test

class VolumetricCloudsDeskTest {
    private val root = File(System.getProperty("am.repo") ?: "..").canonicalFile
    private val w = 320
    private val h = 180

    private fun scene(props: String) = Scene.parse(
        """<scene title="vc" width="$w" height="$h" fps="30" totalTime="4000" bgcolor="#ff000000">
<shape id="1" startTime="0" endTime="4000" fillType="color" s=".rect">
<fillColor value="#ff228833"/>
<transform><location value="${w / 2},${h / 2},0"/></transform>
<property name="size" type="vec2" value="${w / 2},${h / 2}"/>
<effect id="absent.volumetricclouds" hidden="false">$props</effect>
</shape></scene>"""
    )

    private fun renderPixels(engine: DesktopEngine, props: String, time: Int = 0): IntArray {
        engine.setScene(scene(props), root)
        val image = engine.render(time, w, h)
        return (image.raster.dataBuffer as DataBufferInt).data.copyOf()
    }

    private fun luma(p: Int): Int {
        val r = (p ushr 16) and 255
        val g = (p ushr 8) and 255
        val b = p and 255
        return (54 * r + 183 * g + 19 * b) / 256
    }

    private fun meanDiff(a: IntArray, b: IntArray): Double {
        var sum = 0L
        for (i in a.indices) {
            sum += abs(((a[i] ushr 16) and 255) - ((b[i] ushr 16) and 255))
            sum += abs(((a[i] ushr 8) and 255) - ((b[i] ushr 8) and 255))
            sum += abs((a[i] and 255) - (b[i] and 255))
        }
        return sum.toDouble() / (a.size * 3)
    }

    @Test fun volumetricCloudsRenderSkyWindAndResolutionModes() {
        DesktopEngine(root.resolve("shared/assets"), root).use { engine ->
            assertTrue(engine.loadErrors["volumetricclouds"].orEmpty(), "volumetricclouds" !in engine.loadErrors)
            val half = renderPixels(engine, """<property name="quality" type="float" value="1"/><property name="resolution" type="float" value="1"/>""", 0)
            val full = renderPixels(engine, """<property name="quality" type="float" value="1"/><property name="resolution" type="float" value="0"/>""", 0)
            val moved = renderPixels(engine, """<property name="quality" type="float" value="1"/><property name="resolution" type="float" value="1"/>""", 2000)
            val seeded = renderPixels(engine, """<property name="quality" type="float" value="1"/><property name="resolution" type="float" value="1"/><property name="seed" type="float" value="7"/>""", 0)
            val overlay = renderPixels(engine, """<property name="quality" type="float" value="1"/><property name="resolution" type="float" value="1"/><property name="sky" type="bool" value="false"/>""", 0)

            val bright = half.count { luma(it) > 175 }
            val blueSky = half.count { p -> ((p and 255) - ((p ushr 16) and 255)) > 20 }
            assertTrue("expected bright clouds: $bright", bright > w * h / 20)
            assertTrue("expected blue sky pixels: $blueSky", blueSky > w * h / 10)

            val halfVsFull = meanDiff(half, full)
            assertTrue("half resolution should closely match full resolution: $halfVsFull", halfVsFull < 12.0)

            val windDiff = meanDiff(half, moved)
            assertTrue("wind should animate clouds over time: $windDiff", windDiff > 2.0)

            val seedDiff = meanDiff(half, seeded)
            assertTrue("different seed should produce different clouds: $seedDiff", seedDiff > 2.0)

            val greenLayer = overlay.count { p ->
                val r = (p ushr 16) and 255
                val g = (p ushr 8) and 255
                val b = p and 255
                g > r + 40 && g > b + 35
            }
            val cloudOver = overlay.count { p ->
                val r = (p ushr 16) and 255
                val g = (p ushr 8) and 255
                val b = p and 255
                r > 95 && g > 140 && b > 95
            }
            assertTrue("sky off keeps underlying green layer visible: $greenLayer", greenLayer > w * h / 8)
            assertTrue("sky off still draws clouds over the layer: $cloudOver", cloudOver > w * h / 20)
        }
    }
}
