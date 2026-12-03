package app.absentmotion.export

internal const val AacFrameSamples = 1024

internal fun aacDelayFrames(reported: Int?): Int = reported?.takeIf { it >= 0 } ?: 2048
internal fun aacInputFrames(contentUs: Long, delayFrames: Int, rate: Int = ExportAudio.SAMPLE_RATE): Long =
    contentUs * rate / 1_000_000 + delayFrames.coerceAtLeast(0)

internal fun muxerTakesNegativeTimes(sdk: Int): Boolean = sdk >= 30

internal const val EncoderDelayWaitMs = 2_000L

internal class EncoderDelay(guess: Int, settled: Boolean = false) {
    private val frames = java.util.concurrent.atomic.AtomicInteger(guess)
    private val known = java.util.concurrent.CountDownLatch(if (settled) 0 else 1)

    fun get(): Int = frames.get()

    fun found(value: Int) {
        frames.set(value)
        known.countDown()
    }

    fun await(stop: java.util.concurrent.atomic.AtomicBoolean, limitMs: Long = EncoderDelayWaitMs): Boolean {
        val end = System.nanoTime() + limitMs * 1_000_000
        while (!stop.get()) {
            if (known.await(minOf(end - System.nanoTime(), 50_000_000L).coerceAtLeast(0), java.util.concurrent.TimeUnit.NANOSECONDS)) return true
            if (System.nanoTime() >= end) return false
        }
        return false
    }
}

internal class AacTimestamps(
    var delayFrames: Int = aacDelayFrames(null),
    private val rate: Int = ExportAudio.SAMPLE_RATE,
    private val negative: Boolean = true,
) {
    private var firstFrame: Long? = null
    private var packets = 0L

    fun map(ptsUs: Long): Long? {
        val start = firstFrame ?: (Math.round(ptsUs * rate / 1e6) - if (ptsUs < 0) 0 else delayFrames).also { firstFrame = it }
        val frame = start + AacFrameSamples * packets++
        return Math.round(frame * 1e6 / rate).takeIf { negative || it >= 0 }
    }
}
