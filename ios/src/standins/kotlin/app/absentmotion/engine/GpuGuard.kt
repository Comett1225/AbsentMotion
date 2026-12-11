package app.absentmotion.engine

import app.absentmotion.pc.engine.DesktopNative

object GpuGuard {
    fun create(processor: Boolean): Long { DesktopNative.useSoftware(processor); return DesktopNative.create() }
    fun useProcessor(on: Boolean) = DesktopNative.useSoftware(on)
}
