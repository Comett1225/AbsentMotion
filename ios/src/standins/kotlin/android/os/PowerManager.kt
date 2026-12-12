package android.os

import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSProcessInfo
import platform.Foundation.NSProcessInfoThermalState
import platform.Foundation.NSProcessInfoThermalStateDidChangeNotification
import platform.Foundation.isLowPowerModeEnabled
import platform.Foundation.thermalState

open class PowerManager {
    private val listeners = LinkedHashMap<OnThermalStatusChangedListener, platform.darwin.NSObjectProtocol>()

    val currentThermalStatus: Int get() = mapThermal(NSProcessInfo.processInfo.thermalState)
    fun getThermalHeadroom(seconds: Int): Float = Float.NaN
    val isPowerSaveMode: Boolean get() = NSProcessInfo.processInfo.isLowPowerModeEnabled()
    val isInteractive: Boolean get() = true

    fun addThermalStatusListener(listener: OnThermalStatusChangedListener) {
        synchronized(listeners) {
            if (listener in listeners) return
            NSProcessInfo.processInfo.thermalState
            listeners[listener] = NSNotificationCenter.defaultCenter.addObserverForName(
                NSProcessInfoThermalStateDidChangeNotification,
                null,
                null,
            ) { _ -> listener.onThermalStatusChanged(currentThermalStatus) }
        }
    }

    fun addThermalStatusListener(executor: java.util.concurrent.Executor, listener: OnThermalStatusChangedListener) {
        synchronized(listeners) {
            if (listener in listeners) return
            NSProcessInfo.processInfo.thermalState
            listeners[listener] = NSNotificationCenter.defaultCenter.addObserverForName(
                NSProcessInfoThermalStateDidChangeNotification,
                null,
                null,
            ) { _ ->
                val status = currentThermalStatus
                executor.execute { listener.onThermalStatusChanged(status) }
            }
        }
    }

    fun removeThermalStatusListener(listener: OnThermalStatusChangedListener) {
        val token = synchronized(listeners) { listeners.remove(listener) } ?: return
        NSNotificationCenter.defaultCenter.removeObserver(token)
    }

    fun newWakeLock(flags: Int, tag: String) = WakeLock()
    class WakeLock { fun acquire() {}; fun acquire(timeout: Long) {}; fun release() {}; val isHeld = false; fun setReferenceCounted(on: Boolean) {} }
    fun interface OnThermalStatusChangedListener { fun onThermalStatusChanged(status: Int) }

    companion object {
        const val THERMAL_STATUS_NONE = 0
        const val THERMAL_STATUS_LIGHT = 1
        const val THERMAL_STATUS_MODERATE = 2
        const val THERMAL_STATUS_SEVERE = 3
        const val THERMAL_STATUS_CRITICAL = 4
        const val THERMAL_STATUS_EMERGENCY = 5
        const val THERMAL_STATUS_SHUTDOWN = 6
        const val PARTIAL_WAKE_LOCK = 1

        private fun mapThermal(state: NSProcessInfoThermalState): Int = when (state) {
            NSProcessInfoThermalState.NSProcessInfoThermalStateNominal -> THERMAL_STATUS_NONE
            NSProcessInfoThermalState.NSProcessInfoThermalStateFair -> THERMAL_STATUS_LIGHT
            NSProcessInfoThermalState.NSProcessInfoThermalStateSerious -> THERMAL_STATUS_SEVERE
            NSProcessInfoThermalState.NSProcessInfoThermalStateCritical -> THERMAL_STATUS_CRITICAL
            else -> THERMAL_STATUS_NONE
        }
    }
}
