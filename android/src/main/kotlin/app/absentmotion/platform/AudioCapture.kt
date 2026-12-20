package app.absentmotion.platform

import android.annotation.SuppressLint
import android.content.Context
import android.media.MediaRecorder
import android.os.Build
import app.absentmotion.audio.AudioTake
import java.io.File

@SuppressLint("MissingPermission")
@Suppress("DEPRECATION")
internal fun startAudioTake(context: Context): AudioTake {
    val file = File.createTempFile("voice-", ".m4a", context.cacheDir)
    var recorder: MediaRecorder? = null
    try {
        val active = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(context) else MediaRecorder()
        recorder = active
        active.setAudioSource(MediaRecorder.AudioSource.MIC)
        active.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
        active.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
        active.setAudioChannels(1)
        active.setAudioSamplingRate(48_000)
        active.setAudioEncodingBitRate(96_000)
        active.setOutputFile(file.absolutePath)
        active.prepare()
        active.start()
        return AndroidAudioTake(file, active)
    } catch (e: Exception) {
        try { recorder?.release() } finally { file.delete() }
        throw e
    }
}

private class AndroidAudioTake(override val file: File, private var recorder: MediaRecorder?) : AudioTake {
    override val mime = "audio/mp4"
    private var paused = false
    override val peak: Float
        @Synchronized get() = if (paused) 0f else runCatching { (recorder?.maxAmplitude ?: 0) / 32767f }.getOrDefault(0f)

    @Synchronized override fun pause() {
        val active = recorder ?: return
        if (paused) return
        active.pause()
        paused = true
    }

    @Synchronized override fun resume() {
        val active = recorder ?: return
        if (!paused) return
        active.resume()
        paused = false
    }

    @Synchronized override fun stop() {
        val active = recorder ?: return
        recorder = null
        paused = false
        try { active.stop() } finally { active.release() }
    }

    override fun close() {
        try { runCatching { stop() } } finally { file.delete() }
    }
}
