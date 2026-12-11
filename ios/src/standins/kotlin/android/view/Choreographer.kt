package android.view

class Choreographer private constructor() {
    fun interface FrameCallback { fun doFrame(frameTimeNanos: Long) }
    private val pending = LinkedHashSet<FrameCallback>()
    @Volatile private var ranNs = 0L
    fun postFrameCallback(callback: FrameCallback) {
        val first = synchronized(pending) { pending.isEmpty().also { pending += callback } }
        if (!first) return
        val waitMs = (ranNs + FRAME_NS - System.nanoTime()) / 1_000_000
        if (waitMs <= 0) app.absentmotion.ios.Main.post { run() }
        else app.absentmotion.ios.Main.later(waitMs) { run() }
    }
    fun postFrameCallbackDelayed(callback: FrameCallback, delay: Long) { app.absentmotion.ios.Main.later(delay.coerceAtLeast(1)) { postFrameCallback(callback) } }
    fun removeFrameCallback(callback: FrameCallback) { synchronized(pending) { pending -= callback } }
    private fun run() {
        val now = System.nanoTime()
        ranNs = now
        val due = synchronized(pending) { pending.toList().also { pending.clear() } }
        due.forEach { it.doFrame(now) }
    }
    companion object {
        private const val FRAME_NS = 16_000_000L
        private val main = Choreographer()
        @JvmStatic fun getInstance() = main
    }
}
