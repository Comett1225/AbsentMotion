package app.absentmotion.export

internal const val AacFrameSamples = 1024

internal fun aacDelayFrames(reported: Int?): Int = reported?.takeIf { it >= 0 } ?: 2048
internal fun aacInputFrames(contentUs: Long, delayFrames: Int, rate: Int = ExportAudio.SAMPLE_RATE): Long =
    contentUs * rate / 1_000_000 + delayFrames.coerceAtLeast(0)

internal fun muxerTakesNegativeTimes(sdk: Int): Boolean = sdk >= 30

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
