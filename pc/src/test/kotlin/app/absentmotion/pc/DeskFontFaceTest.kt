package app.absentmotion.pc

import android.content.Desk
import android.graphics.fonts.SystemFonts
import app.absentmotion.fonts.FontLibrary
import app.absentmotion.fonts.FontName
import app.absentmotion.fonts.prepareText
import app.absentmotion.model.Scene
import app.absentmotion.pc.engine.DesktopNative
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

class DeskFontFaceTest {
    private fun scene(font: String, path: String? = null) = """<scene width="300" height="120" fps="30" totalTime="1000" bgcolor="#ff000000"><text id="1" startTime="0" endTime="1000" fillType="color" size="30" """ +
        """font="${font.replace("&", "&amp;")}" wrapWidth="280" align="center"${path?.let { " _fontPath=\"$it\" _fontFamily=\"x\" _fontIndex=\"0\"" } ?: ""}>""" +
        """<transform><location value="150,60,0"/></transform><fillColor value="#ffffffff"/><content>Abc Xyz</content></text></scene>"""

    @Test fun aFaceInsideAFontCollectionIsTheOneDrawn() {
        val library = FontLibrary(Desk.context)
        val name = SystemFonts.getAvailableFonts().filter { it.file!!.extension.equals("ttc", ignoreCase = true) && it.ttcIndex > 0 }.firstNotNullOfOrNull { face ->
            SystemFonts.familyOf(face.file!!)?.let { FontName("googlefonts", it, face.style.weight, face.style.slant == 1).xml }?.takeIf { library.fontIndex(it) > 0 }
        }
        assumeTrue("no font collection with a second face on this computer", name != null)
        val prepared = Scene.parse(library.prepareText(scene(name!!))).node.children.first { it.name == "text" }
        assertEquals("${library.fontIndex(name)}", prepared["_fontIndex"])
    }

    @Test fun aFontAtAPathWithOtherLettersIsReloadedWhenItChanges() {
        val file = File("build/font-face/Пример é/шрифт.ttf").absoluteFile.also { it.parentFile.deleteRecursively(); it.parentFile.mkdirs() }
        fun drawn(source: String): ByteArray {
            File("../shared/assets/fonts/$source").copyTo(file, overwrite = true)
            val handle = DesktopNative.create()
            try {
                assertEquals(null, DesktopNative.setScene(handle, scene("imported?name=x.ttf", file.path)))
                return DesktopNative.still(handle, 0.0, 300, 120, true)!!
            } finally {
                DesktopNative.destroy(handle)
            }
        }
        val first = drawn("Anton/Anton-Regular.ttf").contentHashCode()
        assertNotEquals(first, drawn("AbrilFatface/AbrilFatface-Regular.ttf").contentHashCode())
    }
}
