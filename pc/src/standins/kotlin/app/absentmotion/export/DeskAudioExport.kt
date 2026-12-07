package app.absentmotion.export

import app.absentmotion.R
import app.absentmotion.i18n.txt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import java.io.FileDescriptor
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal fun wavFits(frames: Long, channels: Int, bits: Int): Boolean = frames * channels * (bits / 8) <= 0xFFFFFFFFL - 36

internal suspend fun exportAudio(s: ExportSettings, totalUs: Long, mix: AudioMix, out: FileDescriptor, checkStorage: () -> Unit = {}, progress: (Float) -> Unit) = withContext(Dispatchers.IO) {
    val rate = audioRate(s)
    val channels = s.audio.channels
    val totalFrames = totalUs * rate / 1_000_000
    val deep = s.audioFormat == AudioFormat.Wav24
    if (s.audioFormat == AudioFormat.Wav16 || deep) exportCheck(wavFits(totalFrames, channels, if (deep) 24 else 16)) { txt(R.string.export_error_wav_too_long) }
    val floats = deep && mix is FloatMix
    val result = exportTemp(s.audioFormat.ext)
    checkStorage()
    val log = exportTemp("log")
    val sink = app.absentmotion.media.MediaEngine.current.audioExport(s, rate, floats, result, log)
    val watcher = launch { try { awaitCancellation() } finally { sink.close() } }
    try {
        val stdin = sink.output.buffered(1 shl 16)
        val chunk = (rate / 2).coerceAtLeast(1)
        val bytes = ByteBuffer.allocate(chunk * 2 * if (floats) 4 else 2).order(ByteOrder.LITTLE_ENDIAN)
        val floatsOut = if (floats) bytes.asFloatBuffer() else null
        val shortsOut = if (floats) null else bytes.asShortBuffer()
        var storageAt = System.nanoTime()
        var frame = 0L
        try {
            while (frame < totalFrames) {
                currentCoroutineContext().ensureActive()
                val next = minOf(totalFrames, frame + chunk)
                val from = frame * 1_000_000 / rate
                val to = next * 1_000_000 / rate
                val wanted = ((next - frame) * 2).toInt()
                val outBytes = if (floats) {
                    val made = (mix as FloatMix).floats(from, to)
                    val used = minOf(made.size, wanted)
                    floatsOut!!.clear()
                    floatsOut.put(made, 0, used)
                    if (used < wanted) java.util.Arrays.fill(bytes.array(), used * 4, wanted * 4, 0.toByte())
                    wanted * 4
                } else {
                    val made = mix(from, to)
                    val used = minOf(made.size, wanted)
                    shortsOut!!.clear()
                    shortsOut.put(made, 0, used)
                    if (used < wanted) java.util.Arrays.fill(bytes.array(), used * 2, wanted * 2, 0.toByte())
                    wanted * 2
                }
                stdin.write(bytes.array(), 0, outBytes)
                frame = next
                val now = System.nanoTime()
                if (now - storageAt >= 5_000_000_000L) {
                    tempExportSpace(result).requireStorage()
                    storageAt = now
                }
                progress(frame.toFloat() / totalFrames * 0.99f)
            }
            stdin.flush()
        } catch (e: java.io.IOException) {
            val problem = ExportError(txt(R.string.library_text_value, sink.problem()), e)
            throw storageFailure(problem) { tempExportSpace(result) } ?: problem
        }
        if (!runInterruptible { sink.finish() }) {
            val problem = ExportError(txt(R.string.library_text_value, sink.problem()))
            throw storageFailure(problem) { tempExportSpace(result) } ?: problem
        }
        if (!adoptExport(out, result)) copyInto(result, out)
    } finally {
        watcher.cancel()
        withContext(NonCancellable) { sink.close(); result.delete(); log.delete() }
    }
    progress(1f)
}
