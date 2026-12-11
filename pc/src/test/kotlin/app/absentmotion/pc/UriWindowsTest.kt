package app.absentmotion.pc

import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class UriWindowsTest {
    @Test fun windowsDrivePathsAndSpecialCharsResolveToFiles() {
        val raw = Uri.parse("C:\\Demo\\Fonts\\Font.ttf").toFile()
        assertNotNull(raw)
        assertEquals("C:\\Demo\\Fonts\\Font.ttf", raw!!.path)

        val brackets = Uri.parse("file:///C:/Demo/Fonts/[Fonts 2026]/Font [Bold].ttf").toFile()
        assertNotNull(brackets)
        assertEquals("C:/Demo/Fonts/[Fonts 2026]/Font [Bold].ttf", brackets!!.path.replace('\\', '/').removePrefix("/"))

        val hashed = Uri.parse("file:///C:/Demo/Fonts/Font#1.ttf").toFile()
        assertNotNull(hashed)
        assertEquals("C:/Demo/Fonts/Font#1.ttf", hashed!!.path.replace('\\', '/').removePrefix("/"))
    }
}
