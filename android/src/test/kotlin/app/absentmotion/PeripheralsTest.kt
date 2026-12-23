package app.absentmotion

import android.view.InputDevice
import app.absentmotion.platform.Peripherals
import app.absentmotion.ui.adaptive.DeskLayout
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

    @Test fun aPenIsNotAMouseOrKeyboard() {
        assertFalse(Peripherals.points(InputDevice.SOURCE_STYLUS or InputDevice.SOURCE_MOUSE))
        assertFalse(Peripherals.points(InputDevice.SOURCE_BLUETOOTH_STYLUS))
        assertFalse(Peripherals.types(InputDevice.SOURCE_BLUETOOTH_STYLUS, InputDevice.KEYBOARD_TYPE_ALPHABETIC))
        assertTrue(Peripherals.points(InputDevice.SOURCE_MOUSE))
        assertTrue(Peripherals.points(InputDevice.SOURCE_TOUCHPAD))
        assertTrue(Peripherals.types(InputDevice.SOURCE_KEYBOARD, InputDevice.KEYBOARD_TYPE_ALPHABETIC))
    }

    @Test fun computerLayoutCanBeTurnedOff() {
        DeskLayout.detected = true
        DeskLayout.allowed = false
        assertFalse(DeskLayout.on)
        DeskLayout.allowed = true
        assertTrue(DeskLayout.on)
        DeskLayout.detected = false
    }
}
