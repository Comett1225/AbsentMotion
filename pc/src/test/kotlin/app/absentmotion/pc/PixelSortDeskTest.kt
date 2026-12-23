package app.absentmotion.pc

import app.absentmotion.model.Scene
import app.absentmotion.pc.engine.DesktopEngine
import java.awt.Color
import java.awt.image.BufferedImage
import java.awt.image.DataBufferInt
import java.io.File
import javax.imageio.ImageIO
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PixelSortDeskTest {
    private val root = File(System.getProperty("am.repo") ?: "..").canonicalFile
    private val out = File("build/pixel-sort").canonicalFile
    private val w = 160
    private val h = 120

    private fun picture(): String {
        out.mkdirs()
        val image = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
        var s = 0x12345678L
        for (y in 0 until h) {
            for (x in 0 until w) {
                val band = (x + y / 4) % 48
                if (band < 6) {
                    image.setRGB(x, y, Color(12, 16, 20).rgb)
                } else if (band in 22..26) {
                    image.setRGB(x, y, Color(242, 244, 248).rgb)
                } else {
                    s = (s * 6364136223846793005L + 1442695040888963407L)
                    val r = 68 + (((s ushr 16) and 255L).toInt() % 132)
                    val g = 68 + (((s ushr 24) and 255L).toInt() % 132)
                    val b = 68 + (((s ushr 32) and 255L).toInt() % 132)
                    image.setRGB(x, y, Color(r, g, b).rgb)
                }
            }
        }
        val file = File(out, "pattern.png")
        ImageIO.write(image, "png", file)
        return file.toURI().toString().replaceFirst("file:/", "file:///")
    }

    private fun scene(uri: String, effect: String) = Scene.parse(
        """<scene title="ps" width="$w" height="$h" fps="30" totalTime="1000" bgcolor="#ff000000">
<media uri="$uri" filename="pattern.png" title="pattern.png" type="image/png" width="$w" height="$h"/>
<shape id="1" startTime="0" endTime="1000" fillType="media" fillImage="$uri" mediaFillMode="fill" s=".rect">
<transform><location value="${w / 2},${h / 2},0"/></transform>
<property name="size" type="vec2" value="${w / 2},${h / 2}"/>$effect</shape></scene>"""
    )

    private fun renderPixels(engine: DesktopEngine, uri: String, effect: String): IntArray {
        engine.setScene(scene(uri, effect), root)
        val image = engine.render(0, w, h)
        return (image.raster.dataBuffer as DataBufferInt).data.copyOf()
    }

    private fun key(p: Int): Int {
        val r = (p ushr 16) and 255
        val g = (p ushr 8) and 255
        val b = p and 255
        return (((54L * r + 183L * g + 19L * b) * 65535L + 32640L) / 65280L).toInt()
    }

    private fun effectXml(order: Int, showMask: Boolean = false) = """<effect id="absent.pixelsort" hidden="false">
<property name="direction" type="float" value="0"/>
<property name="angle" type="float" value="0"/>
<property name="sortBy" type="float" value="0"/>
<property name="order" type="float" value="$order"/>
<property name="lower" type="float" value="0.25"/>
<property name="upper" type="float" value="0.8"/>
<property name="maskMode" type="float" value="0"/>
<property name="maxSpan" type="float" value="256"/>
<property name="jitter" type="float" value="0"/>
<property name="amount" type="float" value="1"/>
<property name="showMask" type="bool" value="$showMask"/>
<property name="seed" type="float" value="0"/>
</effect>"""

    @Test fun everyMaskedSpanIsASortedPermutationAndUnmaskedPixelsStayPut() {
        val uri = picture()
        DesktopEngine(root.resolve("shared/assets"), root).use { engine ->
            assertTrue(engine.loadErrors["pixelsort"].orEmpty(), "pixelsort" !in engine.loadErrors)
            val plain = renderPixels(engine, uri, "")
            val asc = renderPixels(engine, uri, effectXml(0, false))
            val desc = renderPixels(engine, uri, effectXml(1, false))
            val mask = renderPixels(engine, uri, effectXml(0, true))

            val kLo = Math.round(0.25f * 65535f)
            val kHi = Math.round(0.8f * 65535f)

            fun verifyOrder(sorted: IntArray, descending: Boolean): Pair<Int, Int> {
                var spans = 0
                var moved = 0
                for (y in 0 until h) {
                    val row = y * w
                    var x = 0
                    while (x < w) {
                        val k = key(plain[row + x])
                        if (k !in kLo..kHi) {
                            assertEquals("unmasked pixel ($x,$y) must stay unchanged", plain[row + x], sorted[row + x])
                            x++
                            continue
                        }
                        var end = x + 1
                        while (end < w && key(plain[row + end]) in kLo..kHi && end - x < 256) end++
                        val n = end - x
                        if (n > 1) {
                            spans++
                            val srcSpan = IntArray(n) { plain[row + x + it] }
                            val dstSpan = IntArray(n) { sorted[row + x + it] }
                            for (m in 0 until n) if (srcSpan[m] != dstSpan[m]) moved++
                            assertEquals("span ($x..$end, row $y) must be an exact permutation of its own pixels", srcSpan.sorted(), dstSpan.sorted())
                            for (m in 1 until n) {
                                val prev = key(dstSpan[m - 1])
                                val curr = key(dstSpan[m])
                                if (descending) assertTrue("span ($x..$end, row $y) not descending at $m: $prev < $curr", prev >= curr)
                                else assertTrue("span ($x..$end, row $y) not ascending at $m: $prev > $curr", prev <= curr)
                            }
                        } else {
                            assertEquals(plain[row + x], sorted[row + x])
                        }
                        x = end
                    }
                }
                return spans to moved
            }

            val (ascSpans, ascMoved) = verifyOrder(asc, false)
            val (descSpans, descMoved) = verifyOrder(desc, true)
            assertTrue("expected many ascending spans: $ascSpans", ascSpans > 200)
            assertTrue("expected many pixels rearranged ascending: $ascMoved", ascMoved > 4000)
            assertTrue("expected many descending spans: $descSpans", descSpans > 200)
            assertTrue("expected many pixels rearranged descending: $descMoved", descMoved > 4000)

            var maskWhite = 0
            var maskBlack = 0
            for (i in plain.indices) {
                val expected = if (key(plain[i]) in kLo..kHi) 255 else 0
                val r = (mask[i] ushr 16) and 255
                val g = (mask[i] ushr 8) and 255
                val b = mask[i] and 255
                assertEquals("showMask R at $i", expected, r)
                assertEquals("showMask G at $i", expected, g)
                assertEquals("showMask B at $i", expected, b)
                if (expected == 255) maskWhite++ else maskBlack++
            }
            assertTrue("showMask should contain both masked and unmasked pixels: $maskWhite / $maskBlack", maskWhite > 1000 && maskBlack > 1000)
        }
    }
}
