package app.absentmotion.pc

import app.absentmotion.model.Scene
import app.absentmotion.pc.engine.DesktopEngine
import java.awt.image.DataBufferInt
import java.io.File
import kotlin.math.abs
import org.junit.Assert.assertTrue
import org.junit.Test

class BitwiseCorruptionDeskTest {
    private val root = File(System.getProperty("am.repo") ?: "..").canonicalFile
    private val sample = "testdata/media/test-image.jpg"
    private val w = 240
    private val h = 180

    private fun scene(effect: String) = Scene.parse(
        """<scene title="bw" width="$w" height="$h" fps="30" totalTime="2000" bgcolor="#ff000000">
<media uri="$sample" type="image/jpeg" width="1600" height="1200"/>
<shape id="1" startTime="0" endTime="2000" fillType="media" fillImage="$sample" mediaFillMode="fill" s=".rect">
<transform><location value="${w / 2},${h / 2},0"/></transform>
<property name="size" type="vec2" value="${w / 2},${h / 2}"/>$effect</shape></scene>"""
    )

    private fun renderPixels(engine: DesktopEngine, effect: String, time: Int = 0): IntArray {
        engine.setScene(scene(effect), root)
        val image = engine.render(time, w, h)
        return (image.raster.dataBuffer as DataBufferInt).data.copyOf()
    }

    private fun effectXml(op: Int, amount: Float = 0.65f, coordXor: Int = 2, chroma: Float = 0.35f, rate: Float = 0f) = """<effect id="absent.bitwisecorruption" hidden="false">
<property name="operation" type="float" value="$op"/>
<property name="blockSize" type="float" value="16"/>
<property name="amount" type="float" value="$amount"/>
<property name="bits" type="float" value="4"/>
<property name="coordXor" type="float" value="$coordXor"/>
<property name="quantize" type="float" value="32"/>
<property name="chromaShift" type="float" value="$chroma"/>
<property name="rate" type="float" value="$rate"/>
<property name="seed" type="float" value="3"/>
</effect>"""

    private fun changedPixels(a: IntArray, b: IntArray): Int = a.indices.count { i ->
        abs(((a[i] ushr 16) and 255) - ((b[i] ushr 16) and 255)) > 8 ||
            abs(((a[i] ushr 8) and 255) - ((b[i] ushr 8) and 255)) > 8 ||
            abs((a[i] and 255) - (b[i] and 255)) > 8
    }

    @Test fun bitwiseOperationsCorruptDistinctlyAndRespectRate() {
        DesktopEngine(root.resolve("shared/assets"), root).use { engine ->
            assertTrue(engine.loadErrors["bitwisecorruption"].orEmpty(), "bitwisecorruption" !in engine.loadErrors)
            val plain = renderPixels(engine, "")
            val zero = renderPixels(engine, effectXml(0, amount = 0f, coordXor = 0, chroma = 0f, rate = 0f))
            val zeroDiff = changedPixels(plain, zero)
            assertTrue("amount 0 should keep the image untouched: $zeroDiff", zeroDiff < w * h / 50)

            val outputs = (0..3).map { op -> renderPixels(engine, effectXml(op, amount = 0.65f, coordXor = 2, chroma = 0.35f, rate = 0f)) }
            for (op in 0..3) {
                val diff = changedPixels(plain, outputs[op])
                assertTrue("operation $op should corrupt a substantial portion of pixels: $diff", diff > w * h / 6)
            }
            for (a in 0..3) for (b in a + 1..3) {
                val diff = changedPixels(outputs[a], outputs[b])
                assertTrue("operations $a and $b should look distinct: $diff", diff > w * h / 15)
            }

            val stillT2 = renderPixels(engine, effectXml(0, rate = 0f), 1000)
            assertTrue("rate 0 must stay still across time", outputs[0].contentEquals(stillT2))

            val animT1 = renderPixels(engine, effectXml(0, rate = 8f), 0)
            val animT2 = renderPixels(engine, effectXml(0, rate = 8f), 500)
            assertTrue("positive rate must animate corruption across time", changedPixels(animT1, animT2) > w * h / 10)
        }
    }
}
