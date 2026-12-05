package app.absentmotion.library

import android.content.Context
import android.os.Handler
import android.os.Looper
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

object StallWatch {
    private const val STUCK_MS = 2_500L
    private var started = false

    fun start(context: Context) {
        if (started) return
        started = true
        val out = File(context.applicationContext.filesDir, "crashlogs/stall.txt")
        val main = Handler(Looper.getMainLooper())
        Thread({
            while (true) {
                val answered = AtomicBoolean(false)
                main.post { answered.set(true) }
                Thread.sleep(STUCK_MS)
                if (answered.get()) continue
                val stack = Looper.getMainLooper().thread.stackTrace.take(48).joinToString("\n") { "  at $it" }
                runCatching {
                    out.parentFile?.mkdirs()
                    out.writeText("${System.currentTimeMillis()}\nThe screen was stuck for over ${STUCK_MS / 1000.0} s here:\n$stack\n")
                }
                while (!answered.get()) Thread.sleep(250)
            }
        }, "am-stall-watch").apply { isDaemon = true; priority = Thread.MIN_PRIORITY; start() }
    }
}
