package app.absentmotion.audio

import app.absentmotion.platform.Context
import app.absentmotion.globalState
import androidx.compose.runtime.mutableStateMapOf
import app.absentmotion.platform.Log
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.abs

class AudioPeaks(val data: ByteArray) {
    private val lod16 = ByteArray((data.size + 15) / 16).also { out ->
        for (i in out.indices) {
            var m = 0
            val end = minOf(data.size, (i + 1) * 16)
            for (j in i * 16 until end) m = maxOf(m, data[j].toInt() and 0xFF)
            out[i] = m.toByte()
        }
    }

    private val lod256 = ByteArray((lod16.size + 15) / 16).also { out ->
        for (i in out.indices) {
            var m = 0
            val end = minOf(lod16.size, (i + 1) * 16)
            for (j in i * 16 until end) m = maxOf(m, lod16[j].toInt() and 0xFF)
            out[i] = m.toByte()
        }
    }

    fun peak(fromMs: Double, toMs: Double): Float {
        if (data.isEmpty()) return 0f
        val a = (fromMs / BIN_MS).toInt().coerceIn(0, data.size - 1)
        val b = (toMs / BIN_MS).toInt().coerceIn(a, data.size - 1)
        val span = b - a + 1
        var best = 0
        if (span >= 512) {
            val la = a / 256
            val lb = b / 256
            if (lb - la >= 2) {
                for (i in a until (la + 1) * 256) best = maxOf(best, data[i].toInt() and 0xFF)
                for (i in la + 1 until lb) best = maxOf(best, lod256[i].toInt() and 0xFF)
                for (i in lb * 256..b) best = maxOf(best, data[i].toInt() and 0xFF)
                return best / 255f
            }
        }
        if (span >= 32) {
            val la = a / 16
            val lb = b / 16
            if (lb - la >= 2) {
                for (i in a until (la + 1) * 16) best = maxOf(best, data[i].toInt() and 0xFF)
                for (i in la + 1 until lb) best = maxOf(best, lod16[i].toInt() and 0xFF)
                for (i in lb * 16..b) best = maxOf(best, data[i].toInt() and 0xFF)
                return best / 255f
            }
        }
        for (i in a..b) best = maxOf(best, data[i].toInt() and 0xFF)
        return best / 255f
    }

    companion object {
        const val BIN_MS = 10
    }
}

object Waveforms {
    private val ready = globalState { mutableStateMapOf<String, AudioPeaks>() }
    private val asked = HashMap<String, Pair<String, Long>>()
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "am-waveform").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } }

    fun peaks(uri: String): AudioPeaks? = ready[uri]

    fun request(context: Context, uri: String) {
        val now = System.currentTimeMillis()
        synchronized(asked) {
            if (asked.size > 1024) asked.clear()
            val before = asked[uri]
            if (before != null && (before.second == Long.MAX_VALUE || now - before.second < CHECK_MS)) return
            asked[uri] = (before?.first ?: "") to Long.MAX_VALUE
        }
        val appContext = context.applicationContext
        worker.execute {
            val version = runCatching { app.absentmotion.media.fileVersion(appContext.contentResolver, android.net.Uri.parse(uri)) }.getOrNull().orEmpty()
            val known: String? = synchronized(asked) { asked[uri]?.first }
            val current = ready[uri]
            if (current != null && current.data.isNotEmpty() && known == version) {
                synchronized(asked) { asked[uri] = version to System.currentTimeMillis() }
                return@execute
            }
            val peaks = load(appContext, uri, version)
            if (ready.size > 512) { ready.clear(); synchronized(asked) { asked.clear() } }
            ready[uri] = peaks
            synchronized(asked) { asked[uri] = version to if (peaks.data.isNotEmpty()) System.currentTimeMillis() else System.currentTimeMillis() + RETRY_MS }
        }
    }

    private const val CHECK_MS = 2_000L
    private const val RETRY_MS = 30_000L
    private const val MAX_BINS = 24 * 3600 * 1000 / AudioPeaks.BIN_MS

    private fun cacheFile(context: Context, uri: String) = File(File(context.cacheDir, "waveforms"), "${uri.hashCode().toUInt().toString(16)}-${uri.length}.bin")

    private fun load(context: Context, uri: String, rawVersion: String): AudioPeaks {
        val file = cacheFile(context, uri)
        val version = "pts|$rawVersion"
        readCacheFile(file, uri, version)?.let { return it }
        val peaks = runCatching { decode(context, uri) }.onFailure { Log.w("AMAudio", "No waveform for $uri", it) }.getOrDefault(AudioPeaks(ByteArray(0)))
        if (peaks.data.isNotEmpty()) runCatching {
            writeCacheFile(file, uri, version, peaks.data)
            pruneCache(file)
        }
        return peaks
    }

    internal fun readCacheFile(file: File, uri: String, version: String): AudioPeaks? = runCatching {
        if (!file.isFile) return null
        val fileBytes = file.length()
        DataInputStream(file.inputStream().buffered()).use { input ->
            if (input.readUTF() != uri || input.readUTF() != version) return null
            val count = input.readInt()
            if (count !in 1..MAX_BINS || count.toLong() > fileBytes) return null
            AudioPeaks(ByteArray(count).also { input.readFully(it) })
        }
    }.getOrNull()

    internal fun writeCacheFile(file: File, uri: String, version: String, data: ByteArray) {
        app.absentmotion.library.writeFileAtomically(file, sync = false) { stream ->
            val out = DataOutputStream(stream.buffered())
            out.writeUTF(uri)
            out.writeUTF(version)
            out.writeInt(data.size)
            out.write(data)
            out.flush()
        }
    }

    private fun pruneCache(current: File, keep: Int = 128) {
        val files = current.parentFile?.listFiles() ?: return
        if (files.size <= keep + 16) return
        files.sortedBy { it.lastModified() }.dropLast(keep).forEach { if (it != current) runCatching { it.delete() } }
    }

    private fun decode(context: Context, uri: String): AudioPeaks = PcmDecoder(context, uri).use(::peaksOf)

    internal fun peaksOf(decoder: PcmSource): AudioPeaks {
        val initial = if (decoder.durationUs > 0) (decoder.durationUs / 1000L / AudioPeaks.BIN_MS + 16L).coerceIn(16L, MAX_BINS.toLong()).toInt() else 4096
        var bytes = ByteArray(initial)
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
