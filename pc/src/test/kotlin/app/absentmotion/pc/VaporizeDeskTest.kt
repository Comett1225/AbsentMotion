package app.absentmotion.pc

import app.absentmotion.model.Scene
import app.absentmotion.pc.engine.DesktopEngine
import java.awt.image.DataBufferInt
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VaporizeDeskTest {
    private val root = File(System.getProperty("am.repo") ?: "..").canonicalFile
    private val w = 240
    private val h = 240

    private fun scene(effect: String) = Scene.parse(
        """<scene title="vap" width="$w" height="$h" fps="30" totalTime="2000" bgcolor="#00000000">
<shape id="1" startTime="0" endTime="2000" fillType="color" s=".rect">
<fillColor value="#ffffffff"/>
<transform><location value="120,130,0"/></transform>
<property name="size" type="vec2" value="40,50"/>$effect</shape></scene>"""
    )

    private fun renderPixels(engine: DesktopEngine, effect: String): IntArray {
        engine.setScene(scene(effect), root)
        val image = engine.render(0, w, h)
        return (image.raster.dataBuffer as DataBufferInt).data.copyOf()
    }

    private fun effectXml(style: Int, progress: Float) = """<effect id="absent.vaporize" hidden="false">
<property name="style" type="float" value="$style"/>
<property name="progress" type="float" value="$progress"/>
<property name="pixelSize" type="float" value="2"/>
<property name="speckSize" type="float" value="2"/>
<property name="linesPerStep" type="float" value="4"/>
<property name="driftAngle" type="float" value="-90"/>
<property name="driftDistance" type="float" value="48"/>
<property name="speckLife" type="float" value="0.45"/>
<property name="density" type="float" value="0.8"/>
<property name="colorMode" type="float" value="0"/>
<property name="dustColor" type="color" value="#ffffffff"/>
<property name="edgeSoftness" type="float" value="0.25"/>
<property name="seed" type="float" value="1"/>
</effect>"""

    private fun alpha(p: Int) = (p ushr 24) and 255

    @Test fun dustAndLinesEraseTopToBottomDriftOutsideBoundsAndVanishAtOne() {
        DesktopEngine(root.resolve("shared/assets"), root).use { engine ->
            assertTrue(engine.loadErrors["vaporize"].orEmpty(), "vaporize" !in engine.loadErrors)
            val plain = renderPixels(engine, "")
            val atZero = renderPixels(engine, effectXml(0, 0f))
            assertTrue("progress 0 must keep the sprite intact", plain.contentEquals(atZero))

            val dustMid = renderPixels(engine, effectXml(0, 0.45f))
            var intactBottom = 0
            for (y in 144 until 176) for (x in 86 until 154) if (alpha(dustMid[y * w + x]) > 240) intactBottom++
            assertTrue("lower sprite should stay intact during dust vaporize: $intactBottom", intactBottom > 1800)

            var erasedTop = 0
            for (y in 82 until 106) for (x in 86 until 154) if (alpha(dustMid[y * w + x]) < 16) erasedTop++
            assertTrue("upper sprite should be mostly erased at progress 0.45: $erasedTop", erasedTop > 600)

            var dustAboveBounds = 0
            for (y in 20 until 76) for (x in 60 until 180) if (alpha(dustMid[y * w + x]) > 24) dustAboveBounds++
            assertTrue("dust specks must drift outside the layer's original top bound: $dustAboveBounds", dustAboveBounds > 25)

            val linesMid = renderPixels(engine, effectXml(1, 0.45f))
            var linesIntactBottom = 0
            for (y in 144 until 176) for (x in 86 until 154) if (alpha(linesMid[y * w + x]) > 240) linesIntactBottom++
            assertTrue("lower sprite should stay intact during lines vaporize: $linesIntactBottom", linesIntactBottom > 1800)

            var streaksOutsideSides = 0
            for (y in 70 until 150) {
                for (x in 20 until 76) if (alpha(linesMid[y * w + x]) > 24) streaksOutsideSides++
                for (x in 164 until 220) if (alpha(linesMid[y * w + x]) > 24) streaksOutsideSides++
            }
            assertTrue("horizontal streaks must drift outside the layer's original side bounds: $streaksOutsideSides", streaksOutsideSides > 25)

            val dustEnd = renderPixels(engine, effectXml(0, 1f))
            val linesEnd = renderPixels(engine, effectXml(1, 1f))
            assertEquals("dust style at progress 1 must have zero alpha everywhere", 0, dustEnd.count { alpha(it) > 0 })
            assertEquals("lines style at progress 1 must have zero alpha everywhere", 0, linesEnd.count { alpha(it) > 0 })
        }
    }
}
