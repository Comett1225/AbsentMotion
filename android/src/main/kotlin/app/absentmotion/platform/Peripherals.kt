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

    private fun has(sources: Int, source: Int) = sources and source == source

    fun types(sources: Int, keyboardType: Int): Boolean = !has(sources, InputDevice.SOURCE_STYLUS) && keyboardType == InputDevice.KEYBOARD_TYPE_ALPHABETIC

    fun points(sources: Int): Boolean = !has(sources, InputDevice.SOURCE_STYLUS) && (has(sources, InputDevice.SOURCE_MOUSE) || has(sources, InputDevice.SOURCE_TOUCHPAD))

    fun refresh(context: Context) {
        val manager = context.getSystemService(InputManager::class.java) ?: return
        var typing = false
        var pointing = false
        for (id in manager.inputDeviceIds) {
            val device = manager.getInputDevice(id) ?: continue
            if (device.isVirtual || Build.VERSION.SDK_INT >= 29 && !device.isExternal) continue
            if (types(device.sources, device.keyboardType)) typing = true
            if (points(device.sources)) pointing = true
        }
        if (DeskLayout.keyboard != typing) DeskLayout.keyboard = typing
        if (DeskLayout.mouse != pointing) DeskLayout.mouse = pointing
    }
}
