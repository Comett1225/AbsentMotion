package app.absentmotion.bugs1212

import androidx.compose.ui.graphics.Color
import app.absentmotion.fonts.FontName
import app.absentmotion.fonts.GoogleFamily
import app.absentmotion.fonts.googleFontFor
import app.absentmotion.ui.home.themeJson
import app.absentmotion.ui.theme.ThemeFile
import org.junit.Assert.assertEquals
import org.junit.Test

class L7Test {
    private val families = listOf(
        GoogleFamily("Shadows Into Light", 0, setOf(400), emptySet()),
        GoogleFamily("Archivo", 0, setOf(400, 700), emptySet()),
        GoogleFamily("Archivo Black", 0, setOf(400), emptySet()),
    )

    @Test fun styleWordsInsideAFamilyNameAreKept() {
        assertEquals(FontName("googlefonts", "Shadows Into Light", 400), googleFontFor("ShadowsIntoLight.ttf", families))
        assertEquals(FontName("googlefonts", "Archivo Black", 400), googleFontFor("ArchivoBlack-Regular.ttf", families))
        assertEquals(FontName("googlefonts", "Archivo", 700), googleFontFor("Archivo-Bold.ttf", families))
    }

    @Test fun themeMakerJsonKeepsDeviceColours() {
        val tablet = Color(0xFF112233)
        val theme = ThemeFile.parse(themeJson("Own", mapOf("Accent" to Color.Red), mapOf("tablet" to mapOf("Accent" to tablet))))
        assertEquals(Color.Red, theme.palette.Accent)
        assertEquals(tablet, theme.paletteFor("tablet").Accent)
        assertEquals(Color.Red, theme.paletteFor("phone").Accent)
    }
}
