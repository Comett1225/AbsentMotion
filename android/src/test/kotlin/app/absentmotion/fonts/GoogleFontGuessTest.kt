package app.absentmotion.fonts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GoogleFontGuessTest {
    private val families = listOf(
        GoogleFamily("Cinzel", 0, setOf(400, 500, 600, 700, 800, 900), emptySet()),
        GoogleFamily("Open Sans", 0, setOf(300, 400, 600, 700), setOf(400, 600)),
        GoogleFamily("Bebas Neue", 0, setOf(400), emptySet()),
    )

    @Test fun anImportedFontFileNameFindsItsGoogleFamilyAndWeight() {
        assertEquals(FontName("googlefonts", "Cinzel", 700), googleFontFor("cinzel_bold.ttf", families))
        assertEquals(FontName("googlefonts", "Open Sans", 600, true), googleFontFor("OpenSans-SemiBoldItalic.ttf", families))
        assertEquals(FontName("googlefonts", "Open Sans", 400), googleFontFor("OpenSans-VariableFont_wght.ttf", families))
        assertEquals(FontName("googlefonts", "Bebas Neue", 400), googleFontFor("BebasNeue-Regular.otf", families))
    }

    @Test fun unknownNamesAndStyleWordsAloneFindNothing() {
        assertNull(googleFontFor("my_brand_font.ttf", families))
        assertNull(googleFontFor("bold.ttf", families))
        assertNull(googleFontFor("cinzel_bold.ttf", emptyList()))
    }
}
