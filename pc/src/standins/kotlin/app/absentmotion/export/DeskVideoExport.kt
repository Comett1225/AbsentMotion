package app.absentmotion.export

import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.util.Log
import app.absentmotion.R
import app.absentmotion.engine.EngineThread
import app.absentmotion.i18n.UiText
import app.absentmotion.i18n.txt
import app.absentmotion.media.MediaEngine
import app.absentmotion.media.MediaSink
import app.absentmotion.model.Scene
import app.absentmotion.pc.engine.DesktopNative
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileDescriptor
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

typealias AudioMix = (startUs: Long, endUs: Long) -> ShortArray

interface FloatMix {
    fun floats(startUs: Long, endUs: Long): FloatArray
}

object ExportDebug {
    @Volatile var forceBuffers = false
    @Volatile var fakeFreeBytes = -1L
    @Volatile var refuseHardware = false
    @Volatile var failPlayers = 0
    val lostReads = AtomicInteger()
    val lostDraws = AtomicInteger()
}

object ExportAudio {
    const val SAMPLE_RATE = 44100
    const val CHANNELS = 2

    @Volatile var mixFor: ((Scene, Int) -> AudioMix?)? = null
}

internal const val PrimingKey = "absentmotion-priming-frames"

private const val FrameBuffers = 4
private const val WriterGraceMs = 5_000L

internal fun frameBufferCount(width: Int, height: Int): Int = ((192L shl 20) / (width.toLong() * height * 4)).toInt().coerceIn(2, FrameBuffers)

internal suspend fun <T> holdingVideo(hold: () -> Job?, release: () -> Job?, block: suspend () -> T): T {
    val held = hold()
    try {
        held?.join()
        return block()
    } finally {
        withContext(NonCancellable) { release()?.join() }
    }
}

internal object ExportPriority {
    private var running = 0

    @Synchronized fun enter() { if (running++ == 0 && !app.absentmotion.desk.DeskOs.windows) DesktopNative.exportPriority(true) }

    @Synchronized fun leave() { if (--running == 0 && !app.absentmotion.desk.DeskOs.windows) DesktopNative.exportPriority(false) }

    fun <T> lowered(block: () -> T): T {
        if (app.absentmotion.desk.DeskOs.windows) return block()
        var made: Result<T>? = null
        thread(name = "am-export-open") { DesktopNative.lowerThread(); made = runCatching(block) }.join()
        return made!!.getOrThrow()
    }
}

internal object EncoderTrouble {
    private const val BadNs = 10L * 60 * 1_000_000_000L
    val bad: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    private val badUntil = java.util.concurrent.ConcurrentHashMap<String, Long>()
    @Volatile var last: String? = null

    fun isBad(name: String): Boolean {
        if (name !in bad) { badUntil.remove(name); return false }
        val until = badUntil[name] ?: return true
        if (System.nanoTime() < until) return true
        bad.remove(name)
        badUntil.remove(name)
        return false
    }

    fun blameLast() { last?.let { bad += it; badUntil[it] = System.nanoTime() + BadNs } }

    fun good(name: String) { bad.remove(name); badUntil.remove(name) }
}

internal object DeskEncoders {
    private const val HardwareSide = 4096
    private const val SoftwareSide = 8192
    private const val ProbeSide = 256
    private const val MinProbeSide = 64
    private const val ProbeRetryNanos = 60_000_000_000L

    val available: Set<String> by lazy { MediaEngine.current.encoders() }

    fun hardware(name: String): Boolean = when {
        name.startsWith("lib") || name.endsWith("_ffamp") -> false
        name == "aac_mf" -> false
        name.endsWith("_mf") -> true
        else -> name !in setOf("aac", "opus", "flac")
    }

    fun video(codec: Codec): List<String> = when (codec) {
        Codec.H264 -> listOf("h264_videotoolbox", "h264_nvenc", "h264_qsv", "h264_amf", "h264_vaapi", "h264_mf", "h264_ffamp")
        Codec.Hevc -> listOf("hevc_videotoolbox", "hevc_nvenc", "hevc_qsv", "hevc_amf", "hevc_vaapi", "hevc_mf")
        Codec.Av1 -> listOf("av1_nvenc", "av1_qsv", "av1_amf", "av1_vaapi", "libsvtav1", "libaom-av1")
        Codec.Vp9 -> listOf("vp9_qsv", "libvpx-vp9")
        Codec.Apv -> listOf("liboapv")
    }.filter { it in available }

    fun audio(codec: AudioCodec, kbps: Int = 0): List<String> = when (codec) {
        AudioCodec.Aac -> listOfNotNull("aac_at", "aac_mf".takeIf { kbps in 1..192 }, "aac")
        AudioCodec.Opus -> listOf("libopus", "opus")
        AudioCodec.Pcm -> return listOf("pcm_s16le")
    }.filter { it in available }

    private val channelBits = mapOf("libopus" to 256_000, "opus" to 255_000, "aac_at" to 256_000, "aac_mf" to 192_000, "aac" to 264_600)

    fun side(name: String): Int = if (hardware(name)) HardwareSide else SoftwareSide

    private data class Probe(val works: Boolean, val at: Long)

    private val probes = java.util.concurrent.ConcurrentHashMap<String, Probe>()

    internal fun probeSize(width: Int, height: Int): Pair<Int, Int> {
        val w = (minOf(width, ProbeSide).coerceAtLeast(MinProbeSide) + 1) and 1.inv()
        val h = (minOf(height, ProbeSide).coerceAtLeast(MinProbeSide) + 1) and 1.inv()
        return w to h
    }

    @Synchronized
    fun works(name: String, s: ExportSettings, width: Int, height: Int): Boolean {
        if (name !in available) return false
        if (name == "av1_amf" && (width % 64 != 0 || height % 16 != 0)) return false
        val key = "$name ${width}x$height ${s.fps} ${s.codec} ${videoBitrate(width, height, s)}"
        val now = System.nanoTime()
        probes[key]?.let { old -> if (old.works || now - old.at < ProbeRetryNanos) return old.works }
        val (pw, ph) = probeSize(width, height)
        val works = runCatching { MediaEngine.current.encoderWorks(name, s, pw, ph) }.getOrDefault(false)
        probes[key] = Probe(works, now)
        return works
    }

    private val seeded = AtomicBoolean()

    fun seedReport(context: Context) {
        val prefs = context.getSharedPreferences("export_device", Context.MODE_PRIVATE)
        if (prefs.getString("report", null) != null && !seeded.compareAndSet(false, true)) return
        runCatching {
            val caps = DeviceCapabilities.of(context)
            val old = runCatching { prefs.getString("report", null)?.let { DeviceReport.fromJson(JSONObject(it)) } }.getOrNull()
            val video = Codec.entries.flatMap { codec ->
                video(codec).map { name ->
                    val side = side(name)
                    EncoderCaps(name, codec.mime, hardware(name), 2..side, 2..side, 2, 2, listOf(SizePoint(side, side, 240.0)), 10_000..800_000_000)
                }
            }
            val sound = AudioCodec.entries.flatMap { codec ->
                val bitrates = if (codec == AudioCodec.Aac) listOf(128, 192) else listOf(0)
                bitrates.flatMap { kbps -> audio(codec, kbps).map { EncoderCaps(it, codec.mime, false, maxChannels = 2, channelBits = channelBits[it] ?: 0) } }
            }.distinctBy { it.name } +
                listOf("flac").filter { it in available }.map { EncoderCaps(it, "audio/flac", false, maxChannels = 2) }
            val report = DeviceReport(caps.key, video + sound, old?.takeIf { it.key == caps.key }?.probe, android.os.Build.VERSION.SDK_INT)
            prefs.edit().putString("report", report.toJson().toString()).apply()
        }.onFailure { Log.w("AMExport", "cannot list the encoders", it) }
    }
}

internal fun copyInto(file: File, out: FileDescriptor) {
    val size = file.length()
    try {
        FileInputStream(file).channel.use { input ->
            val target = FileOutputStream(out).channel
            var done = 0L
            while (done < size) {
                val moved = input.transferTo(done, size - done, target)
                if (moved <= 0L) throw java.io.IOException("copy stalled")
                done += moved
            }
            target.force(false)
        }
    } catch (e: java.io.IOException) {
        if (isStorageFailure(e)) throw StorageFullException(cause = e, fileBytes = size)
        throw e
    }
}

internal suspend fun <T> beating(progress: (Float) -> Unit, at: Float, everyMs: Long = 1000, work: suspend () -> T): T = coroutineScope {
    val beat = launch { while (true) { delay(everyMs); progress(at) } }
    try { work() } finally { beat.cancel() }
}

internal fun tempExportSpace(temp: File): ExportSpace = temp.absoluteFile.parentFile.let {
    exportSpaceAt(it, app.absentmotion.platform.homeShort(it.path))
}

internal fun exportTemp(ext: String): File =
    File(android.content.Desk.context.cacheDir, "export").also { it.mkdirs() }.resolve("${System.nanoTime()}.$ext")

internal suspend fun writePcm(mix: AudioMix, totalUs: Long, rate: Int, file: File, progress: (Float) -> Unit) = withContext(Dispatchers.IO) {
    val totalFrames = totalUs * rate / 1_000_000
    val space = tempExportSpace(file)
    if (space.availableBytes?.let { it < totalFrames * 4 + MinFreeBytes } == true) throw StorageFullException(space)
    val chunk = (rate / 2).coerceAtLeast(1)
    val bytes = ByteBuffer.allocate(chunk * 4).order(ByteOrder.LITTLE_ENDIAN)
    val shorts = bytes.asShortBuffer()
    file.outputStream().buffered(1 shl 16).use { out ->
        var frame = 0L
        while (frame < totalFrames) {
            currentCoroutineContext().ensureActive()
            val next = minOf(totalFrames, frame + chunk)
            val pcm = mix(frame * 1_000_000 / rate, next * 1_000_000 / rate)
            val wanted = ((next - frame) * 2).toInt()
            val used = minOf(pcm.size, wanted)
            shorts.clear()
            shorts.put(pcm, 0, used)
            if (used < wanted) java.util.Arrays.fill(bytes.array(), used * 2, wanted * 2, 0.toByte())
            out.write(bytes.array(), 0, wanted * 2)
            frame = next
            progress(frame.toFloat() / totalFrames)
        }
    }
}

internal suspend fun exportVideo(
    engine: EngineThread, scene: Scene, s: ExportSettings, out: FileDescriptor, audio: AudioMix?,
    hotAtStart: Boolean = false, pauseMs: () -> Long = { 0L }, note: (UiText) -> Unit = {}, looks: (FrameLooks) -> Unit = {}, sample: IntArray? = null, checkStorage: () -> Unit = {}, writeStallMs: Long = StallMs, progress: (Float) -> Unit,
) {
    val (width, height) = exportSize(scene, s.shortSide, even = true)
    val frames = frameCount(scene, s.fps)
    EncoderTrouble.last = null
    val names = DeskEncoders.video(s.codec).filter { !EncoderTrouble.isBad(it) && !(ExportDebug.refuseHardware && DeskEncoders.hardware(it)) }.toMutableList()
    val result = exportTemp(s.container.ext)
    checkStorage()
    val log = exportTemp("log")
    val pcm = audio?.let { exportTemp("pcm") }
    var pcmMade = false
    var sink: MediaSink? = null
    val frameBytes = width * height * 4
    val buffers = frameBufferCount(width, height)
    val queue = ArrayBlockingQueue<ByteBuffer>(buffers)
    val free = ArrayBlockingQueue<ByteBuffer>(buffers)
    val end = ByteBuffer.allocate(0)
    fun drainQueue() {
        while (true) {
            val buffer = queue.poll() ?: return
            if (buffer !== end) free.offer(buffer)
        }
    }
    fun fillFree() {
        while (free.size < buffers) {
            if (!free.offer(ByteBuffer.allocateDirect(frameBytes))) return
        }
    }
    var lastProgress = -1f
    var lastProgressAt = 0L
    fun report(value: Float) {
        val now = System.nanoTime()
        if (value >= lastProgress && value - lastProgress < 0.001f && now - lastProgressAt < 100_000_000L) return
        lastProgress = value
        lastProgressAt = now
        progress(value)
    }
    var storage = tempExportSpace(result)
    var storageAt = System.nanoTime()
    fun checkExportStorage(force: Boolean = false) {
        val now = System.nanoTime()
        if (!force && now - storageAt < 5_000_000_000L) return
        storage = tempExportSpace(result)
        storage.requireStorage()
        storageAt = now
    }
    ExportPriority.enter()
    try {
        val mixed = if (pcm != null) 0.05f else 0f
        var trouble: Throwable? = null
        while (true) {
            val encoder = withContext(Dispatchers.IO) { names.firstOrNull { DeskEncoders.works(it, s, width, height) } }
                ?: throw trouble ?: ExportError(txt(R.string.desk_export_no_encoder, s.codec.label, "${width}x$height"))
            if (!pcmMade && audio != null && pcm != null) {
                writePcm(audio, (scene.totalTime + 1) * 1000L, s.audio.effectiveRate, pcm) { report(it * mixed) }
                pcmMade = true
            }
            names.subList(0, names.indexOf(encoder) + 1).clear()
            if (!DeskEncoders.hardware(encoder) && DeskEncoders.video(s.codec).any(DeskEncoders::hardware)) note(txt(R.string.desk_export_note_software))
            EncoderTrouble.last = encoder
            Log.i("AMExport", "encoding ${width}x$height at ${s.fps} fps with $encoder")
            val running = ExportPriority.lowered { MediaEngine.current.videoExport(encoder, s, width, height, pcm, result, log) }.also { sink = it }
            checkExportStorage(force = true)
            drainQueue()
            fillFree()
            val failure = AtomicReference<Throwable>()
            val written = AtomicInteger()
            val writing = java.util.concurrent.atomic.AtomicLong(0L)
            fun stuck(): Boolean {
                val since = writing.get()
                if (since == 0L || System.nanoTime() - since < writeStallMs * 1_000_000L) return false
                Log.w("AMExport", "$encoder took over ${writeStallMs / 1000} s to accept frame ${written.get()}")
                failure.compareAndSet(null, ExportStalled(abandoned = true))
                return true
            }
            fun <T : Any> waitFor(step: () -> T?): T? {
                while (failure.get() == null && !stuck()) step()?.let { return it }
                return null
            }
            val writer = thread(name = "am-export-write") {
                var held: ByteBuffer? = null
                try {
                    DesktopNative.lowerThread()
                    val stdin = running.output
                    val writeFrame: (ByteBuffer) -> Unit = { pixels ->
                        if (running.acceptsDirect) {
                            if (!running.direct(pixels)) throw java.io.IOException("the encoder did not take the frame")
                        } else {
                            val copy = ByteArray(frameBytes)
                            pixels.duplicate().get(copy)
                            stdin.write(copy)
                        }
                    }
                    while (true) {
                        val pixels = queue.take()
                        if (pixels === end) break
                        held = pixels
                        writing.set(System.nanoTime())
                        writeFrame(pixels)
                        writing.set(0L)
                        if (free.offer(pixels)) held = null
                        written.incrementAndGet()
                    }
                    writing.set(System.nanoTime())
                    stdin.flush()
                    writing.set(0L)
                } catch (t: Throwable) {
                    failure.compareAndSet(null, t)
                    drainQueue()
                } finally {
                    held?.let { free.offer(it) }
                }
            }
            var drawnFirst: FloatArray? = null
            var drawnLooks: FrameLooks? = null
            val ok = try {
                try {
                    engine.exportSession(scene, s.smoothing, s.fps) {
                        suspend fun buffer(): ByteBuffer? {
                            free.poll()?.let { return it }
                            return runInterruptible(Dispatchers.IO) { waitFor { free.poll(50, java.util.concurrent.TimeUnit.MILLISECONDS) } }
                        }
                        suspend fun send(pixels: ByteBuffer) {
                            if (queue.offer(pixels)) return
                            runInterruptible(Dispatchers.IO) { waitFor { pixels.takeIf { queue.offer(it, 50, java.util.concurrent.TimeUnit.MILLISECONDS) } } }
                        }
                        try {
                            val count = sample?.size ?: frames
                            for (i in 0 until count) {
                                val k = sample?.get(i) ?: i
                                currentCoroutineContext().ensureActive()
                                failure.get()?.let { throw ExportError(txt(R.string.library_text_value, running.problem()), it) }
                                val pixels = buffer() ?: continue
                                when (frameIntoDirect(frameTimeMs(scene, s.fps, k), width, height, pixels)) {
                                    1 -> send(pixels)
                                    0 -> free.offer(pixels)
                                    else -> throw ExportError(txt(R.string.export_error_draw_frame, k.toString()))
                                }
                                if (sample == null && (k == 0 || k == frames / 2)) still(frameTimeMs(scene, s.fps, k), LookSide, LookSide)?.let { rgba ->
                                    val seen = rgbaLook(rgba, LookSide, LookSide)
                                    if (k == 0) drawnFirst = seen
                                    if (k == frames / 2) drawnFirst?.let { drawnLooks = FrameLooks(k * 1_000_000L / s.fps, it, seen) }
                                }
                                report(mixed + (i + 1f) / count * (0.98f - mixed))
                                if (i % 30 == 0) checkExportStorage()
                                pauseMs().takeIf { it > 0 }?.let { delay(it) }
                            }
                            buffer()?.let { pixels ->
                                if (lastFrameIntoDirect(pixels) != 1) throw ExportError(txt(R.string.export_error_draw_frame, (frames - 1).toString()))
                                send(pixels)
                            }
                        } finally {
                            lastFrameInto(null)
                        }
                    }
                    runInterruptible(Dispatchers.IO) { waitFor { Unit.takeIf { queue.offer(end, 50, java.util.concurrent.TimeUnit.MILLISECONDS) } } }
                    runInterruptible(Dispatchers.IO) { waitFor { writer.join(50); Unit.takeIf { !writer.isAlive } } }
                } finally {
                    if (writer.isAlive) { running.close(); drainQueue(); queue.offer(end); writer.join(WriterGraceMs) }
                }
                beating(progress, 0.98f) { runInterruptible(Dispatchers.IO) { running.finish() } }
            } catch (t: Throwable) {
                if (t is kotlinx.coroutines.CancellationException || failure.get() == null) throw t
                false
            }
            val problem = failure.get()?.let { ExportError(txt(R.string.library_text_value, running.problem()), it) }
                ?: if (!ok) ExportError(txt(R.string.library_text_value, running.problem())) else null
            if (problem != null) storageFailure(problem) { tempExportSpace(result) }?.let { throw it }
            if (problem != null && failure.get() is ExportStalled && names.any { !DeskEncoders.hardware(it) } && DeskEncoders.hardware(encoder) && !writer.isAlive && result.delete()) {
                Log.w("AMExport", "$encoder stopped taking frames, exporting again with the software encoder", problem)
                running.close()
                EncoderTrouble.blameLast()
                names.retainAll { !DeskEncoders.hardware(it) }
                note(txt(R.string.export_note_retry))
                trouble = problem
                continue
            }
            if (problem != null && result.length() == 0L && names.isNotEmpty()) {
                Log.w("AMExport", "$encoder failed at start, trying the next encoder", problem)
                running.close()
                EncoderTrouble.blameLast()
                note(txt(R.string.export_note_retry))
                trouble = problem
                continue
            }
            if (problem != null) throw problem
            Log.i("AMExport", "${written.get()} frames written by $encoder")
            EncoderTrouble.good(encoder)
            running.close()
            val looked = drawnLooks?.also(looks)?.let { withContext(Dispatchers.IO) { decodedLooks(result, it) } }
            if (looked != null && (looked.first == false || looked.second == false) && names.isNotEmpty()) {
                Log.w("AMExport", "$encoder wrote pictures that do not look like the drawn frames, trying the next encoder")
                result.delete()
                EncoderTrouble.blameLast()
                note(txt(R.string.export_note_retry))
                continue
            }
            break
        }
        beating(progress, 0.99f) { withContext(Dispatchers.IO) { if (!adoptExport(out, result)) copyInto(result, out) } }
    } finally {
        withContext(NonCancellable + Dispatchers.IO) {
            ExportPriority.leave()
            sink?.close()
            result.delete(); log.delete(); pcm?.delete()
            (audio as? java.io.Closeable)?.close()
        }
    }
    progress(1f)
}

internal fun turnsForEncoder(s: ExportSettings, width: Int, height: Int): Boolean = false

internal fun fixedBt601(info: MediaCodecInfo): Boolean = false

private fun noMediaCodec(): Nothing = throw ExportError(txt(R.string.export_error_encoder_busy), UnsupportedOperationException("MediaCodec is not available on this computer"))

internal fun openVideoEncoder(s: ExportSettings, width: Int, height: Int, hot: Boolean, note: (UiText) -> Unit = {}, bitrate: Int? = null): MediaCodec = noMediaCodec()

internal fun drain(codec: MediaCodec, mux: Mux, stop: AtomicBoolean, ptsShift: Long, audioDelay: EncoderDelay? = null, totalUs: Long = Long.MAX_VALUE,
                   trace: Boolean = false, rate: Int = ExportAudio.SAMPLE_RATE, zeroStart: Boolean = false): Unit = noMediaCodec()

internal fun feedAudio(codec: MediaCodec, mix: AudioMix, totalUs: Long, stop: AtomicBoolean, delay: EncoderDelay,
                       rate: Int = ExportAudio.SAMPLE_RATE, channels: Int = ExportAudio.CHANNELS, onFed: (Long) -> Unit = {}): Unit = noMediaCodec()

internal fun toChannels(stereo: ShortArray, channels: Int): ShortArray =
    if (channels != 1) stereo else ShortArray(stereo.size / 2) { ((stereo[2 * it] + stereo[2 * it + 1]) / 2).toShort() }

internal fun createAudioEncoder(a: AudioSettings): MediaCodec = noMediaCodec()

internal fun startEncoder(format: MediaFormat, label: String): MediaCodec = noMediaCodec()

internal fun exportAacForTest(file: File, totalUs: Long): Unit = noMediaCodec()
