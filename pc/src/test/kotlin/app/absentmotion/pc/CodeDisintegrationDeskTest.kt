package app.absentmotion.pc

import app.absentmotion.model.Scene
import app.absentmotion.pc.engine.DesktopEngine
import java.awt.image.DataBufferInt
import java.io.File
import kotlin.math.abs
import org.junit.Assert.assertTrue
import org.junit.Test

class CodeDisintegrationDeskTest {
    private val root = File(System.getProperty("am.repo") ?: "..").canonicalFile
    private val sample = "testdata/media/test-image.jpg"
    private val w = 320
    private val h = 240

    private fun scene(effect: String) = Scene.parse(
        """<scene title="cd" width="$w" height="$h" fps="30" totalTime="2000" bgcolor="#00000000">
<media uri="$sample" type="image/jpeg" width="1600" height="1200"/>
<shape id="1" startTime="0" endTime="2000" fillType="media" fillImage="$sample" mediaFillMode="fill" s=".rect">
<transform><location value="${w / 2},${h / 2},0"/></transform>
<property name="size" type="vec2" value="${w / 2},${h / 2}"/>$effect</shape></scene>"""
    )

    private fun renderPixels(engine: DesktopEngine, effect: String, time: Int = 500): IntArray {
        engine.setScene(scene(effect), root)
        val image = engine.render(time, w, h)
        return (image.raster.dataBuffer as DataBufferInt).data.copyOf()
    }

    private fun effectXml(progress: Float, background: Int = 0) = """<effect id="absent.codedisintegration" hidden="false">
<property name="progress" type="float" value="$progress"/>
<property name="direction" type="float" value="0"/>
<property name="bandWidth" type="float" value="0.25"/>
<property name="cellSize" type="float" value="14"/>
<property name="fallSpeed" type="float" value="1.5"/>
<property name="trailLength" type="float" value="12"/>
<property name="changeRate" type="float" value="6"/>
<property name="codeColor" type="color" value="#ff3cff6b"/>
<property name="keepColor" type="float" value="0.4"/>
<property name="headGlow" type="float" value="0.8"/>
<property name="background" type="float" value="$background"/>
<property name="seed" type="float" value="1"/>
</effect>"""

    @Test fun codeDisintegrationSweepsFromIntactImageToFallingGlyphs() {
        DesktopEngine(root.resolve("shared/assets"), root).use { engine ->
            assertTrue(engine.loadErrors["codedisintegration"].orEmpty(), "codedisintegration" !in engine.loadErrors)
            val plain = renderPixels(engine, "")
            val start = renderPixels(engine, effectXml(0f))
            val midT1 = renderPixels(engine, effectXml(0.5f), 500)
            val midT2 = renderPixels(engine, effectXml(0.5f), 1300)
            val done = renderPixels(engine, effectXml(1f))

            var startDiff = 0L
            for (i in plain.indices) {
                startDiff += abs(((start[i] ushr 16) and 255) - ((plain[i] ushr 16) and 255))
                startDiff += abs(((start[i] ushr 8) and 255) - ((plain[i] ushr 8) and 255))
                startDiff += abs((start[i] and 255) - (plain[i] and 255))
            }
            assertTrue("progress 0 should keep the image intact: ${startDiff.toDouble() / (plain.size * 3)}", startDiff.toDouble() / (plain.size * 3) < 2.0)

            var bottomDiff = 0L
            var bottomCount = 0
            for (y in 190 until 235) for (x in 10 until w - 10) {
                val i = y * w + x
                bottomDiff += abs(((midT1[i] ushr 16) and 255) - ((plain[i] ushr 16) and 255))
                bottomDiff += abs(((midT1[i] ushr 8) and 255) - ((plain[i] ushr 8) and 255))
                bottomDiff += abs((midT1[i] and 255) - (plain[i] and 255))
                bottomCount++
            }
            assertTrue("bottom region should remain intact at progress 0.5: ${bottomDiff.toDouble() / (bottomCount * 3)}", bottomDiff.toDouble() / (bottomCount * 3) < 3.0)

            var topGreen = 0
            var topClear = 0
            for (y in 8 until 72) for (x in 8 until w - 8) {
                val p = midT1[y * w + x]
                val a = (p ushr 24) and 255
                val r = (p ushr 16) and 255
                val g = (p ushr 8) and 255
                val b = p and 255
                if (a < 16) topClear++
                if (g > r + 30 && g > b + 20 && g > 70) topGreen++
            }
            assertTrue("top disintegrated zone should have transparent gaps: $topClear", topClear > 1000)
            assertTrue("top disintegrated zone should render green code glyphs: $topGreen", topGreen > 150)

            var animDiff = 0
            for (y in 8 until 120) for (x in 8 until w - 8) {
                if (midT1[y * w + x] != midT2[y * w + x]) animDiff++
            }
            assertTrue("rain glyphs should animate over time: $animDiff", animDiff > 500)

            val doneClear = done.count { ((it ushr 24) and 255) < 16 }
            assertTrue("progress 1 should disintegrate across the frame: $doneClear", doneClear > w * h / 3)
        }
    }
}
