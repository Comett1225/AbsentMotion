package app.absentmotion

import app.absentmotion.platform.Peripherals
import org.junit.Assert.assertTrue
import org.junit.Test

class PeripheralsTest {
    @Test fun aPhoneWithoutPeripheralsCanUseLandscape() {
        assertTrue(Peripherals.landscapeFree(multiWindow = false, tablet = false, keyboard = false, mouse = false))
    }

    @Test fun everyPeripheralCombinationKeepsLandscape() {
        for (tablet in listOf(false, true)) {
            for (keyboard in listOf(false, true)) {
                for (mouse in listOf(false, true)) {
                    assertTrue(Peripherals.landscapeFree(false, tablet, keyboard, mouse))
                }
            }
        }
    }
}
