package android.view

class Choreographer private constructor() {
    fun interface FrameCallback { fun doFrame(frameTimeNanos: Long) }
    private val pending = LinkedHashSet<FrameCallback>()
    private val delayed = HashMap<FrameCallback, MutableList<javax.swing.Timer>>()
    @Volatile private var ranNs = 0L
    fun postFrameCallback(callback: FrameCallback) {
        val first = synchronized(pending) { pending.isEmpty().also { pending += callback } }
        if (!first) return
        val waitMs = (ranNs + FRAME_NS - System.nanoTime()) / 1_000_000
        if (waitMs <= 0) javax.swing.SwingUtilities.invokeLater { run() }
        else javax.swing.Timer(waitMs.toInt()) { run() }.apply { isRepeats = false; start() }
    }
    fun postFrameCallbackDelayed(callback: FrameCallback, delay: Long) {
        lateinit var timer: javax.swing.Timer
        timer = javax.swing.Timer(delay.toInt().coerceAtLeast(1)) {
            val active = synchronized(pending) {
                val list = delayed[callback]
                val removed = list?.remove(timer) == true
                if (list != null && list.isEmpty()) delayed.remove(callback)
                removed
            }
            if (active) postFrameCallback(callback)
        }.apply { isRepeats = false }
        synchronized(pending) { delayed.getOrPut(callback) { mutableListOf() }.add(timer) }
        timer.start()
    }
    fun removeFrameCallback(callback: FrameCallback) {
        val timers = synchronized(pending) {
            pending -= callback
            delayed.remove(callback)
        }
        timers?.forEach { it.stop() }
    }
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
