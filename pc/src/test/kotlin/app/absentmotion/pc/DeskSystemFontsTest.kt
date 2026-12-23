package app.absentmotion.pc

import android.content.Desk
import app.absentmotion.fonts.FontLibrary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer

class DeskSystemFontsTest {
    @Test fun installedFontsAreListedByTheirRealFamilyAndFoundInEveryWeight() {
        val library = FontLibrary(Desk.context)
        val fonts = library.deviceFonts()
        println("installed families: ${fonts.size}: " + fonts.take(40).joinToString { it.family })
        if (System.getProperty("os.name").orEmpty().startsWith("Mac")) {
            assertTrue(fonts.any { it.family == "Arial" })
            assertTrue(fonts.none { it.family == "Arial Bold" || it.family.startsWith(".") })
            val regular = library.localFile("googlefonts?name=Arial&weight=400")
            val bold = library.localFile("googlefonts?name=Arial&weight=700")
            println("Arial 400 -> $regular, 700 -> $bold")
            assertTrue(regular != null && bold != null && regular != bold)
        }
    }

    @Test fun aFontJavaRefusesIsStillListedByItsName() {
        val bytes = File("../shared/assets/fonts/AbrilFatface/AbrilFatface-Regular.ttf").readBytes()
        val b = ByteBuffer.wrap(bytes)
        val gasp = (0 until b.getShort(4).toInt()).map { 12 + it * 16 }.first { String(bytes, it, 4, Charsets.ISO_8859_1) == "gasp" }
        b.putInt(gasp + 8, bytes.size + 4097).putInt(gasp + 12, 0)
        val file = File("build/refused-font/Odd.ttf").also { it.parentFile.mkdirs(); it.writeBytes(bytes) }
        assertEquals("Abril Fatface", android.graphics.fonts.SystemFonts.familyOf(file))
    }
}
