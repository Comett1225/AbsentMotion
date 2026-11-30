package app.absentmotion.platform

import android.content.Context
import app.absentmotion.audio.AudioTake
import java.io.File
import java.io.InputStream
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import javax.sound.sampled.AudioFileFormat
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioInputStream
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.TargetDataLine
import kotlin.concurrent.thread
import kotlin.math.abs

internal fun startAudioTake(context: Context): AudioTake {
    val format = AudioFormat(48_000f, 16, 1, true, false)
    val line = AudioSystem.getTargetDataLine(format)
    val file = File.createTempFile("voice-", ".wav", context.cacheDir)
    try {
        line.open(format)
        line.start()
        return DesktopAudioTake(file, line)
    } catch (e: Exception) {
        try { line.close() } finally { file.delete() }
        throw e
    }
}

private class DesktopAudioTake(override val file: File, private val line: TargetDataLine) : AudioTake {
    override val mime = "audio/wav"
    @Volatile override var peak = 0f
        private set
    @Volatile private var recording = true
    private val writer = FutureTask {
        val pcm = object : InputStream() {
            override fun read(): Int = error("PCM must be read in complete frames")

            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                if (length == 0) return 0
                if (!recording) return -1
                val count = line.read(buffer, offset, length)
                if (count == 0) return -1
                var loudest = 0
                for (i in offset until offset + count step 2) {
                    val sample = (buffer[i].toInt() and 255) or (buffer[i + 1].toInt() shl 8)
                    loudest = maxOf(loudest, abs(sample))
                }
                peak = loudest / 32768f
                return count
            }
        }
        try {
            AudioInputStream(pcm, line.format, AudioSystem.NOT_SPECIFIED.toLong()).use {
                AudioSystem.write(it, AudioFileFormat.Type.WAVE, file)
            }
        } finally {
            line.close()
        }
    }

    init { thread(isDaemon = true, name = "AbsentMotion microphone") { writer.run() } }

    override fun stop() {
        recording = false
        line.close()
        try { writer.get() } catch (e: ExecutionException) { throw e.cause ?: e }
    }

    override fun close() {
        try { runCatching { stop() } } finally { file.delete() }
    }
}
