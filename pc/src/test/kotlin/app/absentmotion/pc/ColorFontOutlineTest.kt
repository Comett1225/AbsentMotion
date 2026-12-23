package app.absentmotion.pc

import app.absentmotion.fonts.fontTable
import app.absentmotion.fonts.unicodeGlyph
import app.absentmotion.fonts.withTable
import app.absentmotion.pc.engine.DesktopNative
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer

class ColorFontOutlineTest {
    private val real = File("../shared/assets/fonts/AbrilFatface/AbrilFatface-Regular.ttf").readBytes()
    private val dir = File("build/color-font-outline").also { it.deleteRecursively(); it.mkdirs() }

    private fun outline(font: ByteArray, content: String): String? {
        val file = File(dir, "font-${font.contentHashCode()}.ttf").also { if (!it.exists()) it.writeBytes(font) }
        val xml = """<scene width="400" height="200" fps="30" totalTime="1000" bgcolor="#ff000000"><text id="1" startTime="0" endTime="1000" fillType="color" size="40" """ +
            """font="imported?name=${file.name}" wrapWidth="380" align="center" _fontPath="${file.absolutePath}" _fontFamily="x" _fontIndex="0">""" +
            """<transform><location value="200,100,0"/></transform><fillColor value="#ffffffff"/><content>$content</content></text></scene>"""
        val handle = DesktopNative.create()
        try {
            assertEquals(null, DesktopNative.setScene(handle, xml))
            return DesktopNative.layerOutline(handle, 1, 0.0)
        } finally {
            DesktopNative.destroy(handle)
        }
    }

    @Test fun lettersWithOutlinesKeepThemInColorAndSvgFonts() {
        val a = unicodeGlyph(fontTable(real, "cmap")!!, 'A'.code)
        val colr = ByteBuffer.allocate(24).putShort(0).putShort(1).putInt(14).putInt(20).putShort(1).putShort(a.toShort()).putShort(0).putShort(1).putShort(a.toShort()).putShort(0).array()
        val cpal = ByteBuffer.allocate(18).putShort(0).putShort(1).putShort(1).putShort(1).putInt(14).putShort(0).put(byteArrayOf(0, 0, -1, -1)).array()
        val color = withTable(withTable(real, "COLR", colr), "CPAL", cpal)
        val doc = """<svg xmlns="http://www.w3.org/2000/svg"><rect id="glyph$a" width="500" height="500" y="-500"/></svg>""".toByteArray()
        val svg = withTable(real, "SVG ", ByteBuffer.allocate(24 + doc.size).putShort(0).putInt(10).putInt(0).putShort(1).putShort(a.toShort()).putShort(a.toShort()).putInt(14).putInt(doc.size).put(doc).array())
        assertNotNull(outline(color, "AB"))
        assertEquals(null, outline(color, "A"))
        assertNotNull(outline(svg, "A"))
        assertNotNull(outline(real, "A"))
    }
}
