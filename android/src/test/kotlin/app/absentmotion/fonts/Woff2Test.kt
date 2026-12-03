package app.absentmotion.fonts

import app.absentmotion.TestData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer

class Woff2Test {
    private val fonts = File(TestData.root, "fonts")
    private val pairs = listOf(
        "Orbitron-Variable.woff2" to File(TestData.project, "shared/assets/fonts/Orbitron/Orbitron-Variable.ttf"),
        "BebasNeue-Regular.woff2" to File(TestData.project, "shared/assets/fonts/BebasNeue/BebasNeue-Regular.ttf"),
        "AxisTest.woff2" to File(fonts, "AxisTest.ttf"),
    )

    private fun problem(bytes: ByteArray): FontProblem? = try { checkedFont(bytes); null } catch (e: FontImportError) { e.problem }

    private fun tables(font: ByteArray): Map<String, ByteArray> {
        val b = ByteBuffer.wrap(font)
        return (0 until b.getShort(4).toInt()).associate { i ->
            val r = 12 + i * 16
            String(font, r, 4, Charsets.ISO_8859_1) to font.copyOfRange(b.getInt(r + 8), b.getInt(r + 8) + b.getInt(r + 12))
        }
    }

    private fun outline(g: ByteArray): List<Any> {
        val b = ByteBuffer.wrap(g)
        fun u16(at: Int) = b.getShort(at).toInt() and 0xFFFF
        val n = b.getShort(0).toInt()
        val box = (1..4).map { b.getShort(it * 2).toInt() }
        if (n < 0) {
            var at = 10
            var instructions = false
            do {
                val f = u16(at)
                at += 4 + (if (f and 1 != 0) 4 else 2) + when { f and 8 != 0 -> 2; f and 0x40 != 0 -> 4; f and 0x80 != 0 -> 8; else -> 0 }
                instructions = instructions || f and 0x100 != 0
            } while (f and 0x20 != 0)
            val code = if (instructions) g.copyOfRange(at + 2, at + 2 + u16(at)).toList() else emptyList()
            return listOf(n, box, g.copyOfRange(10, at).toList(), code)
        }
        val ends = (0 until n).map { u16(10 + it * 2) }
        var at = 10 + 2 * n
        val code = g.copyOfRange(at + 2, at + 2 + u16(at)).toList()
        at += 2 + code.size
        val total = ends.last() + 1
        val flags = IntArray(total)
        var i = 0
        while (i < total) {
            val f = g[at++].toInt() and 255
            flags[i++] = f
            if (f and 8 != 0) repeat(g[at++].toInt() and 255) { flags[i++] = f }
        }
        fun axis(short: Int, same: Int): IntArray {
            var v = 0
            return IntArray(total) { k ->
                val f = flags[k]
                if (f and short != 0) { val d = g[at++].toInt() and 255; v += if (f and same != 0) d else -d }
                else if (f and same == 0) { v += b.getShort(at).toInt(); at += 2 }
                v
            }
        }
        val xs = axis(2, 0x10)
        val ys = axis(4, 0x20)
        return listOf(n, box, ends, code, (0 until total).map { Triple(xs[it], ys[it], flags[it] and 1) }, flags[0] and 0x40)
    }

    private fun glyphs(font: Map<String, ByteArray>): List<List<Any>> {
        val long = ByteBuffer.wrap(font.getValue("head")).getShort(50).toInt() == 1
        val loca = ByteBuffer.wrap(font.getValue("loca"))
        val glyf = font.getValue("glyf")
        val count = ByteBuffer.wrap(font.getValue("maxp")).getShort(4).toInt() and 0xFFFF
        return (0 until count).map { g ->
            val from = if (long) loca.getInt(g * 4) else (loca.getShort(g * 2).toInt() and 0xFFFF) * 2
            val to = if (long) loca.getInt(g * 4 + 4) else (loca.getShort(g * 2 + 2).toInt() and 0xFFFF) * 2
            if (to == from) emptyList() else outline(glyf.copyOfRange(from, to))
        }
    }

    @Test fun woff2FilesBecomeFontsWithTheSameGlyphsAndMetrics() {
        for ((name, source) in pairs) {
            val (bytes, kind) = checkedFont(File(fonts, name).readBytes())
            assertEquals(name, FontKind.Ttf, kind)
            val original = tables(source.readBytes())
            val rebuilt = tables(bytes)
            assertEquals(name, original.keys - "DSIG", rebuilt.keys)
            for (tag in rebuilt.keys - setOf("glyf", "loca", "head")) assertTrue("$name $tag", original.getValue(tag).contentEquals(rebuilt.getValue(tag)))
            val head = { t: ByteArray -> t.copyOf().also { it.fill(0, 8, 12); it[16] = (it[16].toInt() and 0xF7).toByte() } }
            assertTrue("$name head", head(original.getValue("head")).contentEquals(head(rebuilt.getValue("head"))))
            val before = glyphs(original)
            val after = glyphs(rebuilt)
            assertEquals(name, before.size, after.size)
            before.indices.forEach { assertEquals("$name glyph $it", before[it], after[it]) }
        }
    }

    @Test fun brokenWoff2FilesAreRefusedWithAReason() {
        val good = File(fonts, "Orbitron-Variable.woff2").readBytes()
        assertEquals(FontProblem.Corrupted, problem(good.copyOf(good.size - 7)))
        assertEquals(FontProblem.Corrupted, problem("wOF2".toByteArray() + ByteArray(60)))
        assertEquals(FontProblem.Unsupported, problem(good.copyOf().also { "ttcf".toByteArray().copyInto(it, 4) }))
        val damaged = good.copyOf().also { for (i in it.size - 400 until it.size - 300) it[i] = 0x55 }
        assertEquals(FontProblem.Corrupted, problem(damaged))
        val huge = good.copyOf().also { ByteBuffer.wrap(it).putShort(12, 0) }
        assertEquals(FontProblem.Corrupted, problem(huge))
    }

    @Test fun variableAxesAndFaceNamesAreReadFromTheFile() {
        val axes = fontAxes(File(fonts, "AxisTest.ttf"))
        assertEquals(listOf("wght", "wdth", "slnt", "WAVE"), axes.map { it.tag })
        assertEquals(listOf("Weight", "Width", "Slant", "Wave"), axes.map { it.name })
        assertEquals(listOf(100f, 400f, 900f), axes[0].let { listOf(it.min, it.default, it.max) })
        assertEquals(listOf(-15f, 0f, 0f), axes[2].let { listOf(it.min, it.default, it.max) })
        val orbitron = fontAxes(File(TestData.project, "shared/assets/fonts/Orbitron/Orbitron-Variable.ttf"))
        assertEquals(listOf("wght"), orbitron.map { it.tag })
        assertEquals(emptyList<FontAxis>(), fontAxes(File(TestData.project, "shared/assets/fonts/BebasNeue/BebasNeue-Regular.ttf")))
        val face = fontFace(File(fonts, "AxisTest.ttf"))!!
        assertEquals("AM Axis Test", face.family)
        assertEquals(400, face.weight)
        assertEquals(false, face.italic)
        assertEquals(700, fontFace(File(TestData.project, "shared/assets/fonts/Oswald/Oswald-Bold.ttf"))!!.weight)
    }
}
