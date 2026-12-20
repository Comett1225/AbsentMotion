package app.absentmotion.platform

import android.content.Context
import android.hardware.input.InputManager
import android.os.Build
import android.view.InputDevice
import app.absentmotion.ui.adaptive.DeskLayout

object Peripherals {
    val keyboard: Boolean get() = DeskLayout.keyboard
    val mouse: Boolean get() = DeskLayout.mouse

    fun landscapeFree(multiWindow: Boolean, tablet: Boolean, allowLandscape: Boolean): Boolean = multiWindow || tablet || allowLandscape

    fun refresh(context: Context) {
        val manager = context.getSystemService(InputManager::class.java) ?: return
        var typing = false
        var pointing = false
        for (id in manager.inputDeviceIds) {
            val device = manager.getInputDevice(id) ?: continue
            if (device.isVirtual || Build.VERSION.SDK_INT >= 29 && !device.isExternal) continue
            if (device.keyboardType == InputDevice.KEYBOARD_TYPE_ALPHABETIC) typing = true
            if (device.supportsSource(InputDevice.SOURCE_MOUSE) || device.supportsSource(InputDevice.SOURCE_TOUCHPAD)) pointing = true
        }
        if (DeskLayout.keyboard != typing) DeskLayout.keyboard = typing
        if (DeskLayout.mouse != pointing) DeskLayout.mouse = pointing
    }
}
