package app.absentmotion.audio

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

class LiveMix {
    @Volatile var masterLeft = 0f
        private set
    @Volatile var masterRight = 0f
        private set
    @Volatile var highest = 0f
        private set
    private val truePeak = TruePeak()

    val master: Float get() = maxOf(masterLeft, masterRight)

    fun master(left: Float, right: Float) {
        masterLeft = left
        masterRight = right
    }

    fun measure(buf: FloatArray, frames: Int) {
        var left = 0f
        var right = 0f
        for (k in 0 until frames) {
            left = maxOf(left, abs(buf[2 * k]))
            right = maxOf(right, abs(buf[2 * k + 1]))
        }
        master(left, right)
        val top = truePeak.of(buf, frames)
        if (top > highest) highest = top
    }

    fun restart() { highest = 0f }
}

internal class TruePeak {
    private val taps = Array(3) { phase ->
        val c = DoubleArray(TAPS) { i ->
            val d = i - 5 - (phase + 1) / 4.0
            val r = d / 6.0
            (if (d == 0.0) 1.0 else sin(PI * d) / (PI * d)) * (0.42 + 0.5 * cos(PI * r) + 0.08 * cos(2 * PI * r))
        }
        val sum = c.sum()
        FloatArray(TAPS) { (c[it] / sum).toFloat() }
    }
    private val history = Array(2) { FloatArray(TAPS - 1) }

    fun of(buf: FloatArray, frames: Int): Float {
        var top = 0f
        for (channel in 0..1) {
            var h = history[channel]
            if (h.size < TAPS - 1 + frames) h = h.copyOf(TAPS - 1 + frames).also { history[channel] = it }
            for (k in 0 until frames) h[TAPS - 1 + k] = buf[2 * k + channel]
            for (n in TAPS - 1 until TAPS - 1 + frames) {
                top = maxOf(top, abs(h[n - 6]))
                for (c in taps) {
                    var s = 0f
                    for (i in 0 until TAPS) s += c[i] * h[n - TAPS + 1 + i]
                    top = maxOf(top, abs(s))
                }
            }
            System.arraycopy(h, frames, h, 0, TAPS - 1)
        }
        return top
    }

    private companion object { const val TAPS = 12 }
}

internal class PlaySpeed(private val startMs: Double, speed: Double) {
    private class Mark(val realMs: Double, val projectMs: Double, val speed: Double)
    private val marks = java.util.concurrent.CopyOnWriteArrayList(listOf(Mark(0.0, startMs, speed)))
    @Volatile var wanted = speed
    var speed = speed
        private set
    var next = startMs
        private set

    fun block(writtenFrames: Long, rate: Int, frames: Int): Double {
        val s = wanted
        if (s != speed) { speed = s; marks += Mark(writtenFrames * 1000.0 / rate, next, s) }
        return next.also { next += frames * 1000.0 * s / rate }
    }

    fun projectMs(clockMs: Double): Double {
        val real = clockMs - startMs
        val mark = marks.lastOrNull { it.realMs <= real } ?: marks.first()
        return mark.projectMs + (real - mark.realMs) * mark.speed
    }
}
