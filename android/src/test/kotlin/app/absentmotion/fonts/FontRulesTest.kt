package app.absentmotion.fonts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class FontRulesTest {
    @Test fun familyNamesWithUrlCharactersSurviveTheProjectAndOldNamesStillLoad() {
        for (family in listOf("M+ 1p", "A&B #1 50%", "Open Sans", "100% Font.ttf", "Шрифт")) {
            val google = FontName("googlefonts", family, 700, true)
            assertEquals(google, FontName.parse(google.xml))
            assertEquals(FontName("imported", family), FontName.parse(FontName("imported", family).xml))
        }
        assertEquals("googlefonts?name=Open Sans&weight=400", FontName("googlefonts", "Open Sans").xml)
        assertEquals(FontName("googlefonts", "M+ 1p"), FontName.parse("googlefonts?name=M+ 1p&weight=400"))
        assertEquals(FontName("imported", "A&B #1.ttf"), FontName.parse("imported?name=A&B #1.ttf"))
        assertEquals(FontName("googlefonts", "Lora", 900, true), FontName.parse("googlefonts?name=Lora&weight=900&italic=1"))
        assertEquals(FontName.Default, FontName.parse(""))
    }

    @Test fun importedVariableFontsPreviewAtTheAxisTheEngineDraws() {
        assertFalse(weightAxis(FontName("imported", "Foo-VariableFont_wght.ttf"), File("Foo-VariableFont_wght.ttf")))
        assertTrue(weightAxis(FontName("googlefonts", "Roboto", 700), File("Roboto-Variable.ttf")))
        assertFalse(weightAxis(FontName("googlefonts", "Anton"), File("Anton-Regular.ttf")))
    }
}
