package app.absentmotion.ui.home

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class QuickSettingsTest {
    @Test fun nothingSavedShowsTheDefaultsWithTheTheme() {
        assertEquals(QuickDefault, quickSettings(null))
        assertTrue("theme" in quickSettings(null))
    }

    @Test fun savedOrderIsKeptAndEmptyMeansNothingShown() {
        assertEquals(listOf("font", "about", "theme"), quickSettings(listOf("font", " about", "unknown", "theme", "font")))
        assertEquals(emptyList<String>(), quickSettings(listOf("")))
    }
}
