package app.absentmotion.pc

import android.graphics.fonts.SystemFonts
import app.absentmotion.fonts.FontLibrary
import app.absentmotion.fonts.FontName
import app.absentmotion.fonts.cmapFormat4
import app.absentmotion.fonts.fontTable
import app.absentmotion.fonts.prepareText
import app.absentmotion.fonts.unicodeGlyph
import app.absentmotion.fonts.withTable
import app.absentmotion.model.Scene
import app.absentmotion.pc.engine.DesktopNative
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer

class DeskSymbolFontTest {
    private val root = File("build/symbol-font").absoluteFile.also { it.deleteRecursively(); it.mkdirs() }
    private val context = object : android.content.Context() {
        override val filesDir = File(root, "files").also { it.mkdirs() }
        override val cacheDir = File(root, "cache").also { it.mkdirs() }
    }
    private val anton = File("../shared/assets/fonts/Anton/Anton-Regular.ttf").readBytes()

    private fun symbol(): ByteArray {
        val cmap = fontTable(anton, "cmap")!!
        val table = cmapFormat4((0x20..0x7E).associate { 0xF000 + it to unicodeGlyph(cmap, it) })!!
        return withTable(anton, "cmap", ByteBuffer.allocate(12 + table.size).putShort(0).putShort(1).putShort(3).putShort(0).putInt(12).put(table).array())
    }

    private fun scene(font: String) = """<scene width="300" height="120" fps="30" totalTime="1000" bgcolor="#ff000000"><text id="1" startTime="0" endTime="1000" fillType="color" size="30" """ +
        """font="${font.replace("&", "&amp;")}" wrapWidth="280" align="center"><transform><location value="150,60,0"/></transform><fillColor value="#ffffffff"/><content>Abc Xyz</content></text></scene>"""

    private fun drawn(xml: String): Int {
        val handle = DesktopNative.create()
        try {
            assertEquals(null, DesktopNative.setScene(handle, xml))
            return DesktopNative.still(handle, 0.0, 300, 120, true)!!.contentHashCode()
        } finally {
            DesktopNative.destroy(handle)
        }
    }

    @Test fun aFontWithOnlyASymbolMapDrawsItsOwnLettersInTheEngineAndPreviews() {
        val library = FontLibrary(context)
        val imported = File(context.filesDir, "fonts/imported")
        File(imported, "Sym.ttf").writeBytes(symbol())
        File(imported, "Anton.ttf").writeBytes(anton)
        val name = FontName("imported", "Sym.ttf").xml
        val copy = library.renderFile(name)!!
        assertTrue(copy.path, copy.startsWith(context.cacheDir))
        assertEquals(copy, library.typeface(name).file)
        val prepared = library.prepareText(scene(name))
        assertEquals(copy.path, Scene.parse(prepared).node.children.first { it.name == "text" }["_fontPath"])
        val own = drawn(library.prepareText(scene(FontName("imported", "Anton.ttf").xml)))
        assertEquals(own, drawn(prepared))
        assertNotEquals(own, drawn(prepared.replace(copy.path, File(imported, "Sym.ttf").path)))
        copy.delete()
        assertTrue(library.renderFile(name)!!.isFile)
    }

    @Test fun anInstalledSymbolFontIsDrawnFromACopy() {
        val wingdings = SystemFonts.getAvailableFonts().firstOrNull { SystemFonts.familyOf(it.file!!) == "Wingdings" }
        assumeTrue("Wingdings is not installed", wingdings != null)
        val copy = FontLibrary(context).renderFile(FontName("googlefonts", "Wingdings").xml)
        assertNotNull(copy)
        assertTrue(copy!!.path, copy.startsWith(context.cacheDir))
    }
}
