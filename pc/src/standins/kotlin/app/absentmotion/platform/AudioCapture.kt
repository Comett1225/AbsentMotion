package app.absentmotion.platform

import android.content.Context
import app.absentmotion.audio.AudioTake
import java.io.File
import java.io.InputStream
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.locks.ReentrantLock
import javax.sound.sampled.AudioFileFormat
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioInputStream
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.TargetDataLine
import kotlin.concurrent.thread
import kotlin.concurrent.withLock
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
    private val gate = ReentrantLock()
    private val changed = gate.newCondition()
    @Volatile override var peak = 0f
        private set
    @Volatile private var recording = true
    @Volatile private var paused = false
    private val writer = FutureTask {
        val pcm = object : InputStream() {
            override fun read(): Int = error("PCM must be read in complete frames")

            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                if (length == 0) return 0
                while (true) {
                    gate.withLock {
                        while (paused && recording) changed.awaitUninterruptibly()
                        if (!recording) return -1
                    }
                    val count = line.read(buffer, offset, length)
                    if (count > 0) {
                        var loudest = 0
                        for (i in offset until offset + count step 2) {
                            val sample = (buffer[i].toInt() and 255) or (buffer[i + 1].toInt() shl 8)
                            loudest = maxOf(loudest, abs(sample))
                        }
                        val samplePeak = loudest / 32768f
                        gate.withLock {
                            if (!recording) return -1
                            if (paused) continue
                            peak = samplePeak
                        }
                        return count
                    }
                    gate.withLock {
                        if (!recording || !paused) return -1
                    }
                }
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

    override fun pause() {
        gate.withLock {
            if (!recording || paused) return
            paused = true
            peak = 0f
            line.stop()
            line.flush()
        }
    }

    override fun resume() {
        gate.withLock {
            if (!recording || !paused) return
            line.start()
            paused = false
            changed.signalAll()
        }
    }

    override fun stop() {
        gate.withLock {
            if (recording) {
                recording = false
                paused = false
                peak = 0f
                line.stop()
                line.close()
                changed.signalAll()
            }
        }
        try { writer.get() } catch (e: ExecutionException) { throw e.cause ?: e }
    }

    override fun close() {
        try { runCatching { stop() } } finally { file.delete() }
    }
}
