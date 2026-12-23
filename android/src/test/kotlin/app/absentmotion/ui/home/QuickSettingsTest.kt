package app.absentmotion.ui.home

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class QuickSettingsTest {
    @Test fun nothingSavedShowsTheDefaultsWithTheTheme() {
        assertEquals(QuickDefault, quickSettings(null))
        assertTrue("theme" in quickSettings(null))
    }

    @Test fun savedOrderIsKeptBehindTheAppCard() {
        assertEquals(listOf("app", "font", "about", "theme"), quickSettings(listOf("font", " about", "unknown", "theme", "font")))
        assertEquals(listOf("app"), quickSettings(listOf("")))
    }

    @Test fun theAppCardCannotBeRemovedOrMoved() {
        assertEquals(QuickDefault, quickSettings(QuickDefault - "app"))
        assertEquals(listOf("app", "about", "theme"), quickSettings(listOf("about", "app", "theme")))
        val shown = QuickDefault - "app"
        assertEquals(listOf("app", "crash") + (shown - "crash"), quickSettings(movedToolOrder(shown, shown.indexOf("crash"), 0)))
    }

    @Test fun addAndRemoveStillWork() {
        assertEquals(QuickDefault + "font", quickSettings(QuickDefault + "font"))
        assertEquals(QuickDefault - "help", quickSettings(QuickDefault - "help"))
    }
}
