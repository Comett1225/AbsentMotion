package app.absentmotion.audio

import app.absentmotion.platform.Context
import app.absentmotion.globalState
import androidx.compose.runtime.mutableStateMapOf
import app.absentmotion.platform.Log
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.util.concurrent.Executors
import kotlin.math.abs

class AudioPeaks(val data: ByteArray) {
    fun peak(fromMs: Double, toMs: Double): Float {
        if (data.isEmpty()) return 0f
        val a = (fromMs / BIN_MS).toInt().coerceIn(0, data.size - 1)
        val b = (toMs / BIN_MS).toInt().coerceIn(a, data.size - 1)
        var best = 0
        for (i in a..b) best = maxOf(best, data[i].toInt() and 0xFF)
        return best / 255f
    }

    companion object {
        const val BIN_MS = 10
    }
}

object Waveforms {
    private val ready = globalState { mutableStateMapOf<String, AudioPeaks>() }
    private val asked = HashMap<String, Long>()
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "am-waveform").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } }

    fun peaks(uri: String): AudioPeaks? = ready[uri]

    fun request(context: Context, uri: String) {
        val now = System.currentTimeMillis()
        synchronized(asked) {
            if (asked.size > 1024) asked.clear()
            val before = asked[uri]
            if (before != null && (before == 0L || now - before < RETRY_MS)) return
            asked[uri] = Long.MAX_VALUE
        }
        val app = context.applicationContext
        worker.execute {
            val peaks = load(app, uri)
            if (ready.size > 512) { ready.clear(); synchronized(asked) { asked.clear() } }
            ready[uri] = peaks
            synchronized(asked) { asked[uri] = if (peaks.data.isNotEmpty()) 0L else System.currentTimeMillis() }
        }
    }

    private const val RETRY_MS = 30_000L
    private const val MAX_BINS = 24 * 3600 * 1000 / AudioPeaks.BIN_MS

    private fun cacheFile(context: Context, uri: String) = File(File(context.cacheDir, "waveforms"), "${uri.hashCode().toUInt().toString(16)}-${uri.length}.bin")

    private fun load(context: Context, uri: String): AudioPeaks {
        val file = cacheFile(context, uri)
        val version = "pts|" + runCatching { app.absentmotion.media.fileVersion(context.contentResolver, android.net.Uri.parse(uri)) }.getOrNull().orEmpty()
        runCatching {
            DataInputStream(file.inputStream().buffered()).use { input ->
                if (input.readUTF() == uri && input.readUTF() == version) {
                    val count = input.readInt()
                    if (count in 0..MAX_BINS && count.toLong() <= file.length()) {
                        return AudioPeaks(ByteArray(count).also { input.readFully(it) })
                    }
                }
            }
        }
        val peaks = runCatching { decode(context, uri) }.onFailure { Log.w("AMAudio", "No waveform for $uri", it) }.getOrDefault(AudioPeaks(ByteArray(0)))
        if (peaks.data.isNotEmpty()) {
            val temp = File(file.parentFile, "${file.name}.tmp")
            runCatching {
                file.parentFile?.mkdirs()
                DataOutputStream(temp.outputStream().buffered()).use { out ->
                    out.writeUTF(uri)
                    out.writeUTF(version)
                    out.writeInt(peaks.data.size)
                    out.write(peaks.data)
                }
                Files.move(temp.toPath(), file.toPath(), REPLACE_EXISTING, ATOMIC_MOVE)
                pruneCache(file)
            }.onFailure { temp.delete() }
        }
        return peaks
    }

    private fun pruneCache(current: File, keep: Int = 128) {
        val files = current.parentFile?.listFiles() ?: return
        if (files.size <= keep + 16) return
        files.sortedBy { it.lastModified() }.dropLast(keep).forEach { if (it != current) runCatching { it.delete() } }
    }

    private fun decode(context: Context, uri: String): AudioPeaks = PcmDecoder(context, uri).use(::peaksOf)

    internal fun peaksOf(decoder: PcmSource): AudioPeaks {
        var bytes = ByteArray(if (decoder.durationUs > 0) (decoder.durationUs / 1000 / AudioPeaks.BIN_MS).toInt() + 16 else 4096)
        var maxBin = 0
        while (true) {
            val chunk = decoder.next() ?: break
            val perBin = chunk.rate * AudioPeaks.BIN_MS / 1000.0
            val first = chunk.ptsUs * chunk.rate / 1_000_000.0
            for (i in 0 until chunk.frames) {
                val bin = ((first + i) / perBin).toInt().coerceAtLeast(0)
                if (bin >= MAX_BINS) break
                if (bin >= bytes.size) bytes = bytes.copyOf(maxOf(bytes.size * 2, bin + 1))
                val v = maxOf(abs(chunk.pcm[2 * i].toInt()), abs(chunk.pcm[2 * i + 1].toInt())) / 128
                if (v > (bytes[bin].toInt() and 0xFF)) bytes[bin] = minOf(v, 255).toByte()
                if (bin > maxBin) maxBin = bin
            }
        }
        return AudioPeaks(bytes.copyOf(maxBin + 1))
    }
}
