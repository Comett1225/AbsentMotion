package app.absentmotion.audio

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.ShortBuffer
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.DataLine
import javax.sound.sampled.SourceDataLine

internal class DeskOutput {
    @Volatile private var line: SourceDataLine? = null
    @Volatile private var accepting = false
    private var shorts = ShortArray(0)
    private var bytes = ByteArray(0)
    private var pcm: ShortBuffer? = null
    var written = 0L
        private set

    @Synchronized fun open() {
        val opened = line ?: run {
            val r = nativeRate
            val format = AudioFormat(r.toFloat(), 16, 2, true, false)
            AudioSystem.getSourceDataLine(format).also {
                it.open(format, r * BUFFER_MS / 1000 * 4)
                line = it
            }
        }
        opened.flush()
        written = opened.longFramePosition
        accepting = true
    }

    fun write(block: FloatArray, frames: Int): Boolean {
        val l = line?.takeIf { accepting } ?: return false
        val count = 2 * frames
        val size = frames * 4
        if (shorts.size < count) shorts = ShortArray(count)
        if (bytes.size < size || pcm == null) {
            bytes = ByteArray(maxOf(size, 4))
            pcm = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        }
        val samples = shorts
        val sink = capture
        sink?.invoke(block, frames)
        val quiet = sink != null
        if (quiet) java.util.Arrays.fill(samples, 0, count, 0.toShort())
        else for (i in 0 until count) samples[i] = (block[i] * 32767f).toInt().coerceIn(-32768, 32767).toShort()
        val view = pcm!!
        view.clear()
        view.put(samples, 0, count)
        var off = 0
        while (off < size && accepting) {
            val n = l.write(bytes, off, size - off)
            if (!accepting) return false
            check(n > 0) { "Audio output closed" }
            off += n
        }
        return synchronized(this) {
            if (!accepting || line !== l) return false
            written += frames
            if (!l.isRunning) l.start()
            true
        }
    }

    fun position(): Long = line?.longFramePosition ?: 0L

    @Synchronized fun stop() {
        accepting = false
        line?.let { runCatching { it.stop(); it.flush() } }
    }

    @Synchronized fun close() {
        stop()
        line?.let { runCatching { it.close() } }
        line = null
    }

    companion object {
        const val BUFFER_MS = 39

        @Volatile var capture: ((FloatArray, Int) -> Unit)? = null

        @JvmStatic external fun deviceLatencyNs(): Long

        fun latencyNs(): Long = runCatching { deviceLatencyNs() }.getOrDefault(-1L)

        val nativeRate: Int by lazy {
            runCatching {
                AudioSystem.getMixerInfo().asSequence().map { AudioSystem.getMixer(it) }.flatMap { it.sourceLineInfo.asSequence() }
                    .filterIsInstance<DataLine.Info>().flatMap { it.formats.asSequence() }
                    .map { it.sampleRate }.firstOrNull { it > 0 && it != AudioSystem.NOT_SPECIFIED.toFloat() }?.toInt()
            }.getOrNull() ?: 48_000
        }

        fun warm() { Thread({ nativeRate }, "am-audio-warm").apply { isDaemon = true; start() } }
    }
}

internal class DeskClock(private val startMs: Double, private val rate: Int) {
    private val leads = DoubleArray(WINDOW)
    private var seen = 0
    private var skipped = 0
    private var lastFrames = -1L
    @Volatile private var lead = Double.NaN
    @Volatile private var step = 0L
    @Volatile private var stoppedAt = 0L
    @Volatile private var reached = startMs
    @Volatile var base = 0L
    @Volatile var latencyNs = -1L
    @Volatile var wallStart = 0L
    @Volatile var failed = false
    @Volatile var submittedFrames = Long.MAX_VALUE

    fun observe(frames: Long, nanos: Long) {
        if (lastFrames >= 0 && frames > lastFrames && (step == 0L || frames - lastFrames < step)) step = frames - lastFrames
        lastFrames = frames
        if (++skipped <= SKIP) return
        leads[seen++ % WINDOW] = frames * 1e9 / rate - nanos
        var best = Double.NEGATIVE_INFINITY
        for (i in 0 until minOf(seen, WINDOW)) if (leads[i] > best) best = leads[i]
        lead = best
    }

    fun stop(now: Long) { if (stoppedAt == 0L) stoppedAt = now }

    fun delayNs(): Double {
        val chunk = step * 1e9 / rate
        return chunk + if (latencyNs >= 0) latencyNs.toDouble() else chunk
    }

    fun positionMs(now: Long = System.nanoTime()): Double? {
        val at = stoppedAt.takeIf { it != 0L } ?: now
        val l = lead
        val began = wallStart
        val ms = when {
            failed -> if (began > 0) startMs + (at - began) / 1e6 else return null
            !l.isNaN() && step > 0 -> startMs + ((at + l - delayNs()) * rate / 1e9 - base).coerceAtLeast(0.0) * 1000.0 / rate
            began > 0 -> startMs
            else -> return null
        }
        val available = if (failed) ms else minOf(ms, startMs + submittedFrames * 1000.0 / rate)
        return maxOf(available, reached).also { reached = it }
    }

    private companion object {
        const val WINDOW = 128
        const val SKIP = 3
    }
}
