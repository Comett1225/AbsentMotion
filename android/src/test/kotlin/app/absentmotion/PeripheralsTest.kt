package app.absentmotion

import app.absentmotion.platform.Peripherals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PeripheralsTest {
    @Test fun aPhoneLocksPortraitByDefault() {
        assertFalse(Peripherals.landscapeFree(multiWindow = false, tablet = false, allowLandscape = false))
    }

    @Test fun allowLandscapeUnlocksPhones() {
        assertTrue(Peripherals.landscapeFree(multiWindow = false, tablet = false, allowLandscape = true))
    }

    @Test fun tabletsAndMultiWindowStayFree() {
        assertTrue(Peripherals.landscapeFree(multiWindow = false, tablet = true, allowLandscape = false))
        assertTrue(Peripherals.landscapeFree(multiWindow = true, tablet = false, allowLandscape = false))
    }
}
