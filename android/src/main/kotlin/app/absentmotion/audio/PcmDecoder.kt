package app.absentmotion.audio

import app.absentmotion.platform.intOr
import app.absentmotion.R
import app.absentmotion.i18n.AppText
import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import app.absentmotion.ffamp.FfampPcm
import app.absentmotion.media.Demuxer
import app.absentmotion.media.MediaBackend
import app.absentmotion.media.openDemuxer
import app.absentmotion.media.systemOrFfamp
import android.util.Log
import java.io.Closeable
import java.nio.ByteOrder
import app.absentmotion.library.openableUri

internal class PcmChunk {
    var pcm = ShortArray(0)
    var frames = 0
    var rate = 0
    var ptsUs = 0L
}

internal interface PcmSource : Closeable {
    val durationUs: Long
    fun seek(us: Long)
    fun next(): PcmChunk?
}

internal class PcmDecoder(private val context: Context, private val uri: String) : PcmSource {
    private var soft = if (MediaBackend.ffamp(context, Uri.parse(openableUri(uri)), "audio/") != null) FfampPcm.openIfNeeded(context, uri) else null
    private var resumeUs = 0L
    private lateinit var extractor: Demuxer
    private var codec: MediaCodec? = null
    private val info = MediaCodec.BufferInfo()
    private val chunk = PcmChunk()
    private var inputEnded = false
    private var outputEnded = false
    private var channels = 2
    private var float = false
    private var mix: FloatArray? = null
    private var shortScratch = ShortArray(0)
    private var floatScratch = FloatArray(0)

    override val durationUs: Long

    init {
        val ready = soft
        if (ready != null) durationUs = ready.durationUs
        else try {
            extractor = openDemuxer(context, Uri.parse(openableUri(uri)), "audio/")
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: error(AppText.get(R.string.ai_no_audio_track, uri))
            val format = extractor.getTrackFormat(track)
            durationUs = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else -1
            extractor.selectTrack(track)
            systemOrFfamp({
                val decoder = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
                codec = decoder
                format.setInteger(MediaFormat.KEY_MAX_OUTPUT_CHANNEL_COUNT, 2)
                decoder.configure(format, null, null, 0)
                decoder.start()
            }, ::rescued) { }
        } catch (e: Exception) {
            close()
            throw e
        }
    }

    private fun rescued(failed: Exception): PcmSource? {
        if (MediaBackend.rescue == null) return null
        val found = runCatching { FfampPcm.openIfNeeded(context, uri, rescue = true) }.getOrNull() ?: return null
        Log.w("AMAudio", "the system decoder failed on $uri, FFamp decodes it: $failed")
        runCatching { codec?.release() }
        codec = null
        found.seek(resumeUs)
        soft = found
        return found
    }

    override fun seek(us: Long) {
        resumeUs = us.coerceAtLeast(0)
        soft?.let { it.seek(us); return }
        systemOrFfamp({
            codec!!.flush()
            extractor.seekTo(us.coerceAtLeast(0), MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            inputEnded = false
            outputEnded = false
        }, ::rescued) { }
    }

    override fun next(): PcmChunk? {
        soft?.let { return it.next() }
        val decoder = codec ?: return null
        return systemOrFfamp({ decoded(decoder) }, ::rescued) { it.next() }
    }

    private fun decoded(decoder: MediaCodec): PcmChunk? {
        var progress = System.nanoTime()
        while (!outputEnded) {
            check(System.nanoTime() - progress < STALL_NS) { AppText.get(R.string.export_error_codec_busy) }
            if (!inputEnded) {
                val index = decoder.dequeueInputBuffer(0)
                if (index >= 0) {
                    progress = System.nanoTime()
                    val size = extractor.readSampleData(decoder.getInputBuffer(index)!!, 0)
                    if (size < 0) {
                        decoder.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputEnded = true
                    } else {
                        decoder.queueInputBuffer(index, 0, size, extractor.sampleTime, 0)
                        extractor.advance()
                    }
                }
            }
            val index = decoder.dequeueOutputBuffer(info, 5_000)
            when {
                index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> readFormat(decoder.outputFormat)
                index >= 0 -> {
                    progress = System.nanoTime()
                    outputEnded = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    if (chunk.rate == 0) readFormat(decoder.outputFormat)
                    val has = info.size > 0
                    if (has) fill(decoder.getOutputBuffer(index)!!)
                    decoder.releaseOutputBuffer(index, false)
                    if (has && chunk.frames > 0) {
                        chunk.ptsUs = info.presentationTimeUs
                        resumeUs = chunk.ptsUs + chunk.frames * 1_000_000L / chunk.rate
                        return chunk
                    }
                }
            }
        }
        return null
    }

    private fun readFormat(format: MediaFormat) {
        chunk.rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
        float = format.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
            format.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
        mix = if (channels > 2) downmixGains(channels, format.intOr(MediaFormat.KEY_CHANNEL_MASK, 0)) else null
    }

    private fun fill(buffer: java.nio.ByteBuffer) {
        buffer.position(info.offset).limit(info.offset + info.size)
        buffer.order(ByteOrder.nativeOrder())
        val bytes = if (float) 4 else 2
        val frames = info.size / (bytes * channels)
        if (chunk.pcm.size < frames * 2) chunk.pcm = ShortArray(frames * 2)
        val out = chunk.pcm
        val gains = mix
        val count = frames * channels
        if (gains != null) {
            if (float) {
                if (floatScratch.size < count) floatScratch = FloatArray(count)
                val src = floatScratch
                buffer.asFloatBuffer().get(src, 0, count)
                for (f in 0 until frames) {
                    var l = 0f
                    var r = 0f
                    for (c in 0 until channels) {
                        val v = src[f * channels + c] * 32767f
                        l += gains[2 * c] * v
                        r += gains[2 * c + 1] * v
                    }
                    out[2 * f] = l.toInt().coerceIn(-32768, 32767).toShort()
                    out[2 * f + 1] = r.toInt().coerceIn(-32768, 32767).toShort()
                }
            } else {
                if (shortScratch.size < count) shortScratch = ShortArray(count)
                val src = shortScratch
                buffer.asShortBuffer().get(src, 0, count)
                for (f in 0 until frames) {
                    var l = 0f
                    var r = 0f
                    for (c in 0 until channels) {
                        val v = src[f * channels + c].toFloat()
                        l += gains[2 * c] * v
                        r += gains[2 * c + 1] * v
                    }
                    out[2 * f] = l.toInt().coerceIn(-32768, 32767).toShort()
                    out[2 * f + 1] = r.toInt().coerceIn(-32768, 32767).toShort()
                }
            }
        } else if (float) {
            if (floatScratch.size < count) floatScratch = FloatArray(count)
            val src = floatScratch
            buffer.asFloatBuffer().get(src, 0, count)
            if (channels == 1) {
                for (f in 0 until frames) {
                    val s = (src[f] * 32767f).toInt().coerceIn(-32768, 32767).toShort()
                    out[2 * f] = s
                    out[2 * f + 1] = s
                }
            } else {
                for (f in 0 until frames) {
                    out[2 * f] = (src[f * channels] * 32767f).toInt().coerceIn(-32768, 32767).toShort()
                    out[2 * f + 1] = (src[f * channels + 1] * 32767f).toInt().coerceIn(-32768, 32767).toShort()
                }
            }
        } else {
            val src = buffer.asShortBuffer()
            if (channels == 2) {
                src.get(out, 0, frames * 2)
            } else {
                if (shortScratch.size < count) shortScratch = ShortArray(count)
                val scratch = shortScratch
                src.get(scratch, 0, count)
                if (channels == 1) {
                    for (f in 0 until frames) {
                        val s = scratch[f]
                        out[2 * f] = s
                        out[2 * f + 1] = s
                    }
                } else {
                    for (f in 0 until frames) {
                        val s = scratch[f * channels]
                        out[2 * f] = s
                        out[2 * f + 1] = s
                    }
                }
            }
        }
        chunk.frames = frames
    }

    override fun close() {
        soft?.close()
        soft = null
        runCatching { codec?.stop() }
        runCatching { codec?.release() }
        codec = null
        if (::extractor.isInitialized) extractor.release()
    }
}

private const val SIDE = 0.7071f
private const val STALL_NS = 10_000_000_000L

internal fun downmixGains(channels: Int, mask: Int): FloatArray {
    val layout = mask.takeIf { Integer.bitCount(it) == channels } ?: when (channels) {
        3 -> AudioFormat.CHANNEL_OUT_STEREO or AudioFormat.CHANNEL_OUT_FRONT_CENTER
        4 -> AudioFormat.CHANNEL_OUT_QUAD
        5 -> AudioFormat.CHANNEL_OUT_QUAD or AudioFormat.CHANNEL_OUT_FRONT_CENTER
        6 -> AudioFormat.CHANNEL_OUT_5POINT1
        7 -> AudioFormat.CHANNEL_OUT_STEREO or AudioFormat.CHANNEL_OUT_FRONT_CENTER or AudioFormat.CHANNEL_OUT_LOW_FREQUENCY or AudioFormat.CHANNEL_OUT_BACK_CENTER or
            AudioFormat.CHANNEL_OUT_SIDE_LEFT or AudioFormat.CHANNEL_OUT_SIDE_RIGHT
        else -> AudioFormat.CHANNEL_OUT_7POINT1_SURROUND
    }
    val bits = (0 until 32).map { 1 shl it }.filter { layout and it != 0 }
    val gains = FloatArray(2 * channels)
    for (c in 0 until minOf(channels, bits.size)) {
        val (l, r) = when (bits[c]) {
            AudioFormat.CHANNEL_OUT_FRONT_LEFT, AudioFormat.CHANNEL_OUT_FRONT_LEFT_OF_CENTER -> 1f to 0f
            AudioFormat.CHANNEL_OUT_FRONT_RIGHT, AudioFormat.CHANNEL_OUT_FRONT_RIGHT_OF_CENTER -> 0f to 1f
            AudioFormat.CHANNEL_OUT_FRONT_CENTER -> SIDE to SIDE
            AudioFormat.CHANNEL_OUT_LOW_FREQUENCY -> 0f to 0f
            AudioFormat.CHANNEL_OUT_BACK_LEFT, AudioFormat.CHANNEL_OUT_SIDE_LEFT -> SIDE to 0f
            AudioFormat.CHANNEL_OUT_BACK_RIGHT, AudioFormat.CHANNEL_OUT_SIDE_RIGHT -> 0f to SIDE
            else -> 0.5f to 0.5f
        }
        gains[2 * c] = l
        gains[2 * c + 1] = r
    }
    val peak = maxOf((0 until channels).sumOf { gains[2 * it].toDouble() }, (0 until channels).sumOf { gains[2 * it + 1].toDouble() })
    if (peak > 1) for (i in gains.indices) gains[i] = (gains[i] / peak).toFloat()
    return gains
}
