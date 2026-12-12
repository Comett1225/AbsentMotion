package app.absentmotion.engine

import app.absentmotion.pc.engine.DesktopNative

object GpuGuard {
    @Volatile private var processorOnly = false

    fun create(processor: Boolean): Long {
        DesktopNative.useSoftware(processor || processorOnly)
        try { return DesktopNative.create() } finally { if (processor) DesktopNative.useSoftware(processorOnly) }
    }

    fun useProcessor(on: Boolean) {
        processorOnly = on
        DesktopNative.useSoftware(on)
    }
}
