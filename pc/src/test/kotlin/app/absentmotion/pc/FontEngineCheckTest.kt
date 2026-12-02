package app.absentmotion.pc

import app.absentmotion.fonts.FontImportError
import app.absentmotion.fonts.FontProblem
import app.absentmotion.fonts.checkedFont
import app.absentmotion.pc.engine.DesktopNative
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer

class FontEngineCheckTest {
    init { DesktopNative.hashCode() }

    private val real = File("../shared/assets/fonts/AbrilFatface/AbrilFatface-Regular.ttf").readBytes()

    private fun problem(bytes: ByteArray): FontProblem? = try { checkedFont(bytes); null } catch (e: FontImportError) { e.problem }

    @Test fun fontsAreCheckedByTheLoaderThatDrawsThem() {
        val empty = real.copyOf()
        val b = ByteBuffer.wrap(empty)
        val maxp = (0 until b.getShort(4).toInt()).map { 12 + it * 16 }.first { String(empty, it, 4, Charsets.ISO_8859_1) == "maxp" }
        b.putShort(b.getInt(maxp + 8) + 4, 0)
        assertEquals(FontProblem.Corrupted, problem(empty))
        val tags = listOf("cmap", "glyf", "head", "maxp")
        val zeros = ByteBuffer.allocate(12 + tags.size * 24).put(byteArrayOf(0, 1, 0, 0)).putShort(tags.size.toShort()).putShort(0).putShort(0).putShort(0)
            .apply { tags.forEachIndexed { i, tag -> put(tag.toByteArray(Charsets.ISO_8859_1)).putInt(0).putInt(12 + tags.size * 16 + i * 8).putInt(8) } }.array()
        assertEquals(FontProblem.Corrupted, problem(zeros))
        assertEquals(null, problem(real))
    }
}
