package app.absentmotion.export

import app.absentmotion.platform.PlatformFeatures
import app.absentmotion.platform.alias
import app.absentmotion.platform.hardware
import app.absentmotion.platform.intOr
import android.hardware.HardwareBuffer
import android.media.ImageWriter
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import android.util.Log
import android.view.Surface
import app.absentmotion.R
import app.absentmotion.Tier
import app.absentmotion.engine.EngineThread
import app.absentmotion.i18n.UiText
import app.absentmotion.i18n.txt
import app.absentmotion.model.Scene
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileDescriptor
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.ShortBuffer
import java.util.concurrent.atomic.AtomicBoolean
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
}

object ExportAudio {
    const val SAMPLE_RATE = 44100
    const val CHANNELS = 2

    @Volatile var mixFor: ((Scene, Int) -> AudioMix?)? = null
}

private const val BASE_US = 1_000_000L

internal const val PrimingKey = "absentmotion-priming-frames"
private const val OpusLookaheadFrames = 312
private const val AudioInputWaitUs = 100_000L

internal suspend fun exportVideo(
    engine: EngineThread, scene: Scene, s: ExportSettings, out: FileDescriptor, audio: AudioMix?,
    hotAtStart: Boolean = false, pauseMs: () -> Long = { 0L }, note: (UiText) -> Unit = {}, looks: (FrameLooks) -> Unit = {}, sample: IntArray? = null, checkStorage: () -> Unit = ::ensureStorage, progress: (Float) -> Unit,
) {
    val (width, height) = exportSize(scene, s.shortSide, even = true)
    val frames = frameCount(scene, s.fps)
    EncoderTrouble.last = null
    holdingVideo(engine::holdVideo, engine::releaseVideo) {
        encode(engine, scene, s, out, audio, width, height, frames, hotAtStart, pauseMs, note, looks, sample, checkStorage, progress)
    }
}

private const val LookSide = 32
private const val WorkerJoinMs = 10_000L

private fun joinBounded(workers: List<Thread>) {
    val deadline = System.nanoTime() + WorkerJoinMs * 1_000_000L
    for (worker in workers) {
        if (!worker.isAlive) continue
        val left = (deadline - System.nanoTime()) / 1_000_000L
        if (left <= 0) break
        worker.join(left)
    }
    workers.filter { it.isAlive }.forEach { Log.w("AMExport", "${it.name} did not stop") }
}

internal suspend fun <T> holdingVideo(hold: () -> Job?, release: () -> Job?, block: suspend () -> T): T {
    val held = hold()
    try {
        held?.join()
        return block()
    } finally {
        withContext(NonCancellable) { release()?.join() }
    }
}

private const val EncoderBadNs = 10L * 60 * 1_000_000_000L
private val HighRefused = java.util.concurrent.ConcurrentHashMap<String, Long>()

private fun highRefused(key: String): Boolean {
    val until = HighRefused[key] ?: return false
    if (System.nanoTime() < until) return true
    HighRefused.remove(key, until)
    return false
}

internal object EncoderTrouble {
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

    fun blameLast() { last?.let { bad += it; badUntil[it] = System.nanoTime() + EncoderBadNs } }

    fun good(name: String) { bad.remove(name); badUntil.remove(name) }
}

internal fun openVideoEncoder(s: ExportSettings, width: Int, height: Int, hot: Boolean, note: (UiText) -> Unit = {}, bitrate: Int? = null): MediaCodec =
    openVideoEncoder(s, width, height, hot, note, bitrate, pad540p = false).codec

private data class OpenedEncoder(val codec: MediaCodec, val width: Int, val height: Int)

private data class Candidate(val info: MediaCodecInfo, val caps: MediaCodecInfo.CodecCapabilities, val width: Int, val height: Int)

private object CodecCatalog {
    val infos: Array<MediaCodecInfo> by lazy { MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos }
    private val capabilities = java.util.concurrent.ConcurrentHashMap<String, MediaCodecInfo.CodecCapabilities>()

    fun capabilities(info: MediaCodecInfo, mime: String): MediaCodecInfo.CodecCapabilities? =
        capabilities["${info.name}|$mime"] ?: runCatching { info.getCapabilitiesForType(mime) }.getOrNull()?.also {
            capabilities["${info.name}|$mime"] = it
        }
}

private fun MediaCodecInfo.encodeSize(mime: String, width: Int, height: Int, pad540p: Boolean): Candidate? {
    val caps = CodecCatalog.capabilities(this, mime) ?: return null
    val video = caps.videoCapabilities ?: return null
    if (video.isSizeSupported(width, height)) return Candidate(this, caps, width, height)
    if (!pad540p || mime != Codec.H264.mime || minOf(width, height) != 540) return null
    val (w, h) = alignedAvc540p(width, height, video.widthAlignment, video.heightAlignment)
    return Candidate(this, caps, w, h).takeIf { video.isSizeSupported(w, h) }
}

internal fun <T> encoderOrder(candidates: List<T>, bad: (T) -> Boolean, hardware: (T) -> Boolean, exact: (T) -> Boolean): List<T> =
    candidates.sortedWith(compareBy<T> { bad(it) }.thenByDescending { hardware(it) }.thenByDescending { exact(it) })

private fun openVideoEncoder(
    s: ExportSettings, width: Int, height: Int, hot: Boolean, note: (UiText) -> Unit, bitrate: Int? = null, pad540p: Boolean,
): OpenedEncoder {
    val mime = s.codec.mime
    val all = CodecCatalog.infos.filter { it.isEncoder && !it.alias && mime in it.supportedTypes }
    val candidates = all.mapNotNull { info -> info.encodeSize(mime, width, height, pad540p) }
        .ifEmpty { all.mapNotNull { info -> CodecCatalog.capabilities(info, mime)?.let { Candidate(info, it, width, height) } } }
    val infos = encoderOrder(candidates,
        { EncoderTrouble.isBad(it.info.name) }, { it.info.hardware }, { it.width == width && it.height == height })
    if (infos.isEmpty()) throw ExportError(txt(R.string.export_error_cannot_encode, s.codec.label, "${width}x$height"))
    var last: Throwable? = null
    for (candidate in infos) {
        val (info, caps, w, h) = candidate
        if (ExportDebug.refuseHardware && info.hardware) continue
        val video = caps.videoCapabilities ?: continue
        val rated = runCatching { video.getSupportedFrameRatesFor(w, h).upper }.getOrDefault(0.0)
        val key = "${info.name} ${w}x$h ${s.fps}"
        val level = if (mime == MediaFormat.MIMETYPE_VIDEO_AVC && !highRefused(key)) avcHighLevel(caps, w, h, s.fps) else null
        val codec = try { MediaCodec.createByCodecName(info.name) } catch (e: Exception) {
            last = e
            Log.w("AMExport", "cannot create ${info.name}", e)
            continue
        }
        var highFailed = false
        val rate = encoderBitrate(bitrate ?: videoBitrate(width, height, s), video.bitrateRange.let { it.lower..it.upper })
        val mode = bitrateMode(bitrate == null && s.bitrate > 0) { caps.encoderCapabilities?.isBitrateModeSupported(it) == true }
        for (bestEffort in if (hot || rated < 2.0 * s.fps) listOf(true, false) else listOf(false, true)) for (profile in if (level != null) listOf(true, false) else listOf(false)) for (picked in listOf(mode, null).distinct()) {
            try {
                codec.configure(encoderFormat(info, s, w, h, profile, level.takeIf { profile }, bestEffort, hot, rate, picked), null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                Log.i("AMExport", "encoding with ${info.name}${if (profile) " (High)" else ""}${if (bestEffort) " at best effort" else ""} at $rate bps, mode ${picked ?: "default"}; rated for ${rated.toInt()} fps at ${w}x$h")
                if (highFailed && !profile) HighRefused[key] = System.nanoTime() + EncoderBadNs
                if (!info.hardware && infos.any { it.info.hardware }) note(txt(R.string.export_note_software))
                EncoderTrouble.last = info.name
                EncoderTrouble.good(info.name)
                return OpenedEncoder(codec, w, h)
            } catch (e: Exception) {
                last = e
                if (profile) highFailed = true
                Log.w("AMExport", "${info.name} refused ${w}x$h at ${s.fps} fps${if (profile) " (High)" else ""}${if (bestEffort) " at best effort" else ""}", e)
                runCatching { codec.reset() }
            }
        }
        codec.release()
    }
    throw ExportError(txt(R.string.export_error_encoder_busy), last)
}

internal fun encoderBitrate(wanted: Int, range: IntRange): Int = if (range.last <= 0) wanted else wanted.coerceIn(range.first.coerceAtLeast(1), range.last)

internal fun bitrateMode(exact: Boolean, supported: (Int) -> Boolean): Int? = when {
    exact && supported(MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR) -> MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR
    supported(MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR) -> MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR
    supported(MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR) -> MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR
    else -> null
}

private fun avcHighLevel(caps: MediaCodecInfo.CodecCapabilities, width: Int, height: Int, fps: Int): Int? {
    val mbs = ((width + 15) / 16) * ((height + 15) / 16)
    val rate = mbs.toLong() * fps
    return caps.profileLevels.asSequence()
        .filter { it.profile == MediaCodecInfo.CodecProfileLevel.AVCProfileHigh && avcLevelCovers(it.level, mbs, rate) }
        .maxByOrNull { it.level }?.level
}

private fun avcLevelCovers(level: Int, mbs: Int, rate: Long): Boolean = when (level) {
    MediaCodecInfo.CodecProfileLevel.AVCLevel1, MediaCodecInfo.CodecProfileLevel.AVCLevel1b -> mbs <= 99 && rate <= 1_485L
    MediaCodecInfo.CodecProfileLevel.AVCLevel11 -> mbs <= 396 && rate <= 3_000L
    MediaCodecInfo.CodecProfileLevel.AVCLevel12 -> mbs <= 396 && rate <= 6_000L
    MediaCodecInfo.CodecProfileLevel.AVCLevel13, MediaCodecInfo.CodecProfileLevel.AVCLevel2 -> mbs <= 396 && rate <= 11_880L
    MediaCodecInfo.CodecProfileLevel.AVCLevel21 -> mbs <= 792 && rate <= 19_800L
    MediaCodecInfo.CodecProfileLevel.AVCLevel22 -> mbs <= 1_620 && rate <= 20_250L
    MediaCodecInfo.CodecProfileLevel.AVCLevel3 -> mbs <= 1_620 && rate <= 40_500L
    MediaCodecInfo.CodecProfileLevel.AVCLevel31 -> mbs <= 3_600 && rate <= 108_000L
    MediaCodecInfo.CodecProfileLevel.AVCLevel32 -> mbs <= 5_120 && rate <= 216_000L
    MediaCodecInfo.CodecProfileLevel.AVCLevel4, MediaCodecInfo.CodecProfileLevel.AVCLevel41 -> mbs <= 8_192 && rate <= 245_760L
    MediaCodecInfo.CodecProfileLevel.AVCLevel42 -> mbs <= 8_704 && rate <= 522_240L
    MediaCodecInfo.CodecProfileLevel.AVCLevel5 -> mbs <= 22_080 && rate <= 589_824L
    MediaCodecInfo.CodecProfileLevel.AVCLevel51 -> mbs <= 36_864 && rate <= 983_040L
    MediaCodecInfo.CodecProfileLevel.AVCLevel52 -> mbs <= 36_864 && rate <= 2_073_600L
    MediaCodecInfo.CodecProfileLevel.AVCLevel6 -> mbs <= 139_264 && rate <= 4_177_920L
    MediaCodecInfo.CodecProfileLevel.AVCLevel61 -> mbs <= 139_264 && rate <= 8_355_840L
    MediaCodecInfo.CodecProfileLevel.AVCLevel62 -> mbs <= 139_264 && rate <= 16_711_680L
    else -> false
}

private fun encoderFormat(info: MediaCodecInfo, s: ExportSettings, width: Int, height: Int,
                          profile: Boolean, level: Int?, bestEffort: Boolean, hot: Boolean, bitrate: Int, mode: Int?) = MediaFormat.createVideoFormat(s.codec.mime, width, height).apply {
    setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
    setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
    if (mode != null) setInteger(MediaFormat.KEY_BITRATE_MODE, mode)
    setInteger(MediaFormat.KEY_FRAME_RATE, s.fps)
    setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
    setInteger(MediaFormat.KEY_COLOR_STANDARD, if (fixedBt601(info)) MediaFormat.COLOR_STANDARD_BT601_NTSC else MediaFormat.COLOR_STANDARD_BT709)
    setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED)
    setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
    if (profile) {
        setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileHigh)
        if (level != null) setInteger(MediaFormat.KEY_LEVEL, level)
    }
    if (bestEffort) setInteger(MediaFormat.KEY_PRIORITY, 1)
    if (hot) setInteger(MediaFormat.KEY_OPERATING_RATE, s.fps)
}

private fun hardwareEncodes(mime: String, width: Int, height: Int): Boolean = CodecCatalog.infos.any {
    it.isEncoder && !it.alias && it.hardware && mime in it.supportedTypes && it.encodeSize(mime, width, height, pad540p = true) != null
}

internal fun turnsForEncoder(s: ExportSettings, width: Int, height: Int): Boolean = Tier.compatible && width < height &&
    turnsToLandscape(width, height, s.container, hardwareEncodes(s.codec.mime, width, height), hardwareEncodes(s.codec.mime, height, width), true)

private suspend fun encode(
    engine: EngineThread, scene: Scene, s: ExportSettings, out: FileDescriptor, audio: AudioMix?, width: Int, height: Int, frames: Int,
    hotAtStart: Boolean, pauseMs: () -> Long, note: (UiText) -> Unit, looks: (FrameLooks) -> Unit, sample: IntArray?, checkStorage: () -> Unit, progress: (Float) -> Unit,
) {
    val turn = turnsForEncoder(s, width, height)
    val displayWidth = if (turn) height else width
    val displayHeight = if (turn) width else height
    val (encoder, codedWidth, codedHeight) = openVideoEncoder(s, displayWidth, displayHeight, hotAtStart, note, pad540p = true)
    val crop = (displayWidth to displayHeight).takeIf { displayWidth != codedWidth || displayHeight != codedHeight }
    if (turn) Log.i("AMExport", "encoding ${width}x$height as ${height}x$width turned a quarter, shown upright by the file's rotation")
    val stop = AtomicBoolean()
    val failure = AtomicReference<Throwable>()
    fun fail(t: Throwable) { failure.compareAndSet(null, t); stop.set(true) }
    val pcm = audio != null && s.audio.codec == AudioCodec.Pcm
    val picture = if (ffampWritesMov(s, audio != null, PlatformFeatures.ffamp)) File.createTempFile("export", ".mp4") else null
    picture?.takeIf { sample == null }?.let { scratch ->
        val needed = movScratchBytes(scene, s, width, height, pcm)
        val space = exportSpaceAt(scratch.absoluteFile.parentFile!!)
        if (space.availableBytes?.let { it < needed + MinFreeBytes } == true) {
            scratch.delete()
            encoder.release()
            throw StorageFullException(space, fileBytes = needed)
        }
    }
    val drawnShare = if (picture != null) MovDrawnShare else 0.98f
    val pictureFile = picture?.let { RandomAccessFile(it, "rw") }
    val mux = try { Mux(openSink(if (picture != null) Container.Mp4 else s.container, pictureFile?.fd ?: out, s.fps, fixedBt601(encoder.codecInfo), if (turn) 90 else 0), if (audio != null && !pcm) 2 else 1, MuxBudgetBytes, stop::get, ::fail) }
        catch (t: Throwable) { encoder.release(); pictureFile?.close(); picture?.delete(); throw t }
    val videoDone = AtomicBoolean()
    val workers = ArrayList<Thread>()
    var surface: Surface? = null
    var audioEncoder: MediaCodec? = null
    val spent = LongArray(3)
    fun worker(name: String, body: () -> Unit) { workers += thread(name = "am-export-$name") { try { body() } catch (t: Throwable) { fail(t) } } }
    try {
        val input = encoder.createInputSurface().also { surface = it }
        encoder.start()
        worker("video") { drain(encoder, mux, videoDone, BASE_US, videoCrop = crop) }
        if (audio != null && !pcm) {
            val sound = s.audio
            val coder = createAudioEncoder(sound).also { audioEncoder = it }
            val aac = sound.codec == AudioCodec.Aac
            val delay = EncoderDelay(if (aac) aacDelayFrames(null) else OpusLookaheadFrames, settled = !aac)
            val totalUs = (scene.totalTime + 1) * 1000L
            worker("audio-out") { drain(coder, mux, stop, 0, delay.takeIf { aac }, totalUs, rate = sound.effectiveRate, zeroStart = !aac) }
            worker("audio-in") { feedAudio(coder, audio, totalUs, stop, delay, sound.effectiveRate, sound.channels) }
        }
        engine.exportSession(scene, s.smoothing, s.fps) {
            var firstLook: FloatArray? = null
            suspend fun look(k: Int) {
                val rgba = runCatching { still(frameTimeMs(scene, s.fps, k), LookSide, LookSide) }.getOrNull() ?: return
                val seen = rgbaLook(rgba, LookSide, LookSide)
                if (k == 0) firstLook = seen
                if (k == frames / 2) firstLook?.let { looks(FrameLooks(k * 1_000_000L / s.fps, it, seen)) }
            }
            suspend fun eachFrame(flush: () -> Unit = {}, draw: suspend (k: Int, presentNs: Long) -> Unit) {
                val started = System.nanoTime()
                val count = sample?.size ?: frames
                var reported = -1f
                for (i in 0 until count) {
                    val k = sample?.get(i) ?: i
                    currentCoroutineContext().ensureActive()
                    failure.get()?.let { throw it }
                    val drawing = System.nanoTime()
                    draw(k, (BASE_US + i * 1_000_000L / s.fps) * 1000)
                    spent[0] += System.nanoTime() - drawing
                    if (sample == null && (k == 0 || k == frames / 2)) look(k)
                    val done = (i + 1f) / count * drawnShare
                    if (i == count - 1 || done - reported >= 0.005f) {
                        reported = done
                        progress(done)
                    }
                    if (i % 30 == 0) checkStorage()
                    pauseMs().takeIf { it > 0 }?.let { delay(it) }
                }
                if (reported < drawnShare) progress(drawnShare)
                flush()
                encoder.signalEndOfInputStream()
                spent[2] = System.nanoTime() - started
                fun perFrame(ns: Long) = "%.1f".format(java.util.Locale.ROOT, ns / 1e6 / count.coerceAtLeast(1))
                Log.i("AMExport", "$count frames in ${spent[2] / 1_000_000} ms; per frame: ${perFrame(spent[2])} ms, drawing ${perFrame(spent[0] - spent[1])} ms, waiting for copies ${perFrame(spent[1])} ms")
            }
            val copies = turn || crop != null || ExportDebug.forceBuffers || (Build.VERSION.SDK_INT < 33 && !openGl()) || !stampsPresentTime()
            var fellBack = false
            val target = if (copies) 0L else try { attach(input) } catch (e: IllegalStateException) {
                if (e is kotlinx.coroutines.CancellationException || e is ExportError) throw e
                Log.w("AMExport", "cannot draw straight into the encoder, copying through buffers", e)
                fellBack = true
                0L
            }
            val buffers = copies || fellBack
            fun <T> settingUp(make: () -> T): T = try { make() } catch (e: Exception) {
                if (!fellBack || e is kotlinx.coroutines.CancellationException) throw e
                throw ExportError(txt(R.string.export_error_codec_busy), e)
            }
            Log.i("AMExport", "rendering ${sample?.size ?: frames} frames at ${width}x$height through ${if (buffers) "encoder buffers" else "the swapchain"}")
            if (buffers && !turn && crop == null && Build.VERSION.SDK_INT >= 33) {
                val writer = settingUp { ImageWriter.Builder(input).setMaxImages(2).setHardwareBufferFormat(HardwareBuffer.RGBA_8888)
                    .setUsage(HardwareBuffer.USAGE_GPU_COLOR_OUTPUT or HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE).build() }
                try {
                    eachFrame { k, presentNs ->
                        val image = writer.dequeueInputImage()
                        try {
                            val drawn = image.hardwareBuffer!!.use { renderInto(it, frameTimeMs(scene, s.fps, k)) }
                            exportCheck(drawn) { txt(R.string.export_error_draw_frame, k.toString()) }
                            image.timestamp = presentNs
                            writer.queueInputImage(image)
                        } catch (t: Throwable) {
                            image.close()
                            throw t
                        }
                    }
                } finally {
                    releaseBuffers()
                    writer.close()
                }
            } else if (buffers) {
                val feed = settingUp { EncoderFeed(input, width, height, turn, codedWidth - displayWidth, codedHeight - displayHeight) }
                try {
                    eachFrame({ exportCheck(feed.flush().also { spent[1] = feed.waitedNs }) { txt(R.string.export_error_draw_frame, (frames - 1).toString()) } }) { k, presentNs ->
                        exportCheck(feed.ready().also { spent[1] = feed.waitedNs }) { txt(R.string.export_error_draw_frame, (k - 2).toString()) }
                        exportCheck(renderInto(feed.next, frameTimeMs(scene, s.fps, k))) { txt(R.string.export_error_draw_frame, k.toString()) }
                        feed.send(presentNs)
                    }
                } finally {
                    feed.close()
                    releaseBuffers()
                }
            } else {
                try {
                    eachFrame { k, presentNs -> exportCheck(render(target, frameTimeMs(scene, s.fps, k), presentNs)) { txt(R.string.export_error_draw_frame, k.toString()) } }
                } finally {
                    detach(target)
                }
            }
        }
        runInterruptible(Dispatchers.IO) { joinBounded(workers) }
        failure.get()?.let { throw it }
        mux.finish()
        if (picture != null) writeMov(picture, audio.takeIf { pcm }, s, (scene.totalTime + 1) * 1000L, out, checkStorage) { progress(MovDrawnShare + it * (1f - MovDrawnShare)) }
        else if (s.container == Container.Mov) markQuickTime(out)
    } finally {
        withContext(NonCancellable + Dispatchers.IO) {
            stop.set(true)
            videoDone.set(true)
            runCatching { encoder.stop() }
            audioEncoder?.let { runCatching { it.stop() } }
            runCatching { mux.release() }
            joinBounded(workers)
            val stuck = workers.filter { it.isAlive }
            if (stuck.isEmpty()) {
                encoder.release(); surface?.release()
                audioEncoder?.let { runCatching { it.release() } }
            } else {
                Log.w("AMExport", "keeping the encoders open because ${stuck.joinToString { it.name }} still uses them")
            }
            mux.release()
            pictureFile?.close()
            picture?.delete()
            (audio as? java.io.Closeable)?.close()
        }
    }
    progress(1f)
}

internal fun ffampWritesMov(s: ExportSettings, hasAudio: Boolean, ffamp: Boolean): Boolean =
    hasAudio && s.audio.codec == AudioCodec.Pcm || s.container == Container.Mov && ffamp

internal const val MovDrawnShare = 0.9f
private const val CopyChunkBytes = 8L shl 20

internal fun movScratchBytes(scene: Scene, s: ExportSettings, width: Int, height: Int, pcm: Boolean): Long =
    2 * ((videoBitrate(width, height, s) / 8.0 * (scene.totalTime + 1) / 1000.0).toLong() + audioTrackBytes(scene, s, pcm))

internal fun movStep(done: Double, sound: Boolean): Float = if (sound) 0.3f + 0.5f * done.toFloat() else 0.8f * done.toFloat()

private suspend fun writeMov(picture: File, pcm: AudioMix?, s: ExportSettings, totalUs: Long, out: FileDescriptor, checkStorage: () -> Unit, progress: (Float) -> Unit) {
    val sound = File.createTempFile("export", ".wav")
    val joined = File(sound.path.removeSuffix(".wav") + ".mov")
    val job = currentCoroutineContext().job
    try {
        if (pcm != null) RandomAccessFile(sound, "rw").use { exportAudio(s.copy(audioFormat = AudioFormat.Wav16), totalUs, pcm, it.fd, checkStorage) { done -> progress(0.3f * done) } }
        withContext(Dispatchers.IO) {
            val step = java.util.function.DoublePredicate { done -> progress(movStep(done, pcm != null)); job.isActive }
            val problem = if (pcm != null) app.absentmotion.ffamp.FfampNative.merge(picture.path, sound.path, joined.path, step)
                else app.absentmotion.ffamp.FfampNative.rewrap(picture.path, joined.path, step)
            job.ensureActive()
            problem?.let { throw ExportError(txt(R.string.library_text_value, it)) }
            RandomAccessFile(picture, "rw").use { it.setLength(0) }
            sound.delete()
            FileInputStream(joined).channel.use { input ->
                val target = FileOutputStream(out).channel
                val size = input.size()
                var done = 0L
                while (done < size) {
                    job.ensureActive()
                    checkStorage()
                    done += input.transferTo(done, minOf(CopyChunkBytes, size - done), target).also { if (it <= 0) throw java.io.IOException("copy stalled") }
                    progress(0.8f + 0.2f * done / size)
                }
            }
        }
    } finally {
        sound.delete()
        joined.delete()
    }
}

internal fun fixedBt601(info: MediaCodecInfo): Boolean = Build.VERSION.SDK_INT <= 30 && !info.hardware

internal fun drain(codec: MediaCodec, mux: Mux, stop: AtomicBoolean, ptsShift: Long,
                  audioDelay: EncoderDelay? = null, totalUs: Long = Long.MAX_VALUE, trace: Boolean = false, rate: Int = ExportAudio.SAMPLE_RATE,
                  zeroStart: Boolean = false, videoCrop: Pair<Int, Int>? = null) {
    var shift = ptsShift
    var first = !zeroStart
    val audioTime = audioDelay?.let { AacTimestamps(rate = rate, negative = mux.negativeTimes) }
    val info = MediaCodec.BufferInfo()
    var track = -1
    while (!stop.get()) {
        val index = codec.dequeueOutputBuffer(info, 10_000)
        when {
            index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                val format = codec.outputFormat
                if (videoCrop != null) {
                    val (w, h) = videoCrop
                    val csd = requireNotNull(format.getByteBuffer("csd-0")).duplicate()
                    val bytes = ByteArray(csd.remaining()).also { csd.get(it) }
                    format.setByteBuffer("csd-0", ByteBuffer.wrap(requireNotNull(cropAvcParameterSets(bytes, w, h))))
                    format.setInteger(MediaFormat.KEY_WIDTH, w)
                    format.setInteger(MediaFormat.KEY_HEIGHT, h)
                }
                if (audioDelay != null) {
                    val frames = aacDelayFrames(format.intOr(MediaFormat.KEY_ENCODER_DELAY, -1))
                    audioDelay.found(frames)
                    audioTime?.delayFrames = frames
                    if (trace) android.util.Log.i("AMAac", "delay=$frames format=$format")
                    shift = frames * 1_000_000L / rate
                    format.setInteger(MediaFormat.KEY_ENCODER_DELAY, 0)
                    format.setInteger(PrimingKey, frames)
                }
                track = mux.addTrack(format)
            }
            index >= 0 -> {
                if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                    if (!first) { first = true; shift = info.presentationTimeUs }
                    if (trace) android.util.Log.i("AMAac", "packet pts=${info.presentationTimeUs} shift=$shift size=${info.size}")
                    val timestamp = if (audioTime != null) audioTime.map(info.presentationTimeUs)
                        else (info.presentationTimeUs - shift).takeIf { it >= 0 }
                    if (timestamp != null && timestamp < totalUs) {
                        info.presentationTimeUs = timestamp
                        val output = codec.getOutputBuffer(index)!!
                        val cropped = if (videoCrop != null && info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0 &&
                            hasAvcParameterSets(output, info.offset, info.size)) {
                            val bytes = ByteArray(info.size)
                            output.duplicate().apply { position(info.offset); limit(info.offset + info.size) }.get(bytes)
                            cropAvcParameterSets(bytes, videoCrop.first, videoCrop.second)
                        } else null
                        if (cropped != null) {
                            info.offset = 0
                            info.size = cropped.size
                        }
                        mux.write(track, cropped?.let(ByteBuffer::wrap) ?: output, info)
                    }
                }
                codec.releaseOutputBuffer(index, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                    if (track >= 0) mux.end(track)
                    return
                }
            }
        }
    }
}

internal fun feedAudio(codec: MediaCodec, mix: AudioMix, totalUs: Long, stop: AtomicBoolean, delay: EncoderDelay,
                       rate: Int = ExportAudio.SAMPLE_RATE, channels: Int = ExportAudio.CHANNELS, onFed: (Long) -> Unit = {}) {
    val totalFrames = totalUs * rate / 1_000_000
    val blockFrames = (rate / 2).coerceAtLeast(1)
    val block = ShortArray(blockFrames * channels)
    val inputBytes = arrayOfNulls<ByteBuffer>(16)
    val cachedShorts = arrayOfNulls<ShortBuffer>(16)
    var fed = 0L
    fun inputBuffer(index: Int): ByteBuffer {
        if (index < inputBytes.size) inputBytes[index]?.let { return it }
        val fresh = codec.getInputBuffer(index)!!.apply { order(ByteOrder.LITTLE_ENDIAN) }
        if (index < inputBytes.size) inputBytes[index] = fresh
        return fresh
    }
    fun inputShorts(index: Int, buffer: ByteBuffer): ShortBuffer {
        if (index < cachedShorts.size) cachedShorts[index]?.let { return it }
        val fresh = buffer.asShortBuffer()
        if (index < cachedShorts.size) cachedShorts[index] = fresh
        return fresh
    }
    fun queue(flags: Int, pcm: ShortArray, from: Int, samples: Int): Int {
        while (!stop.get()) {
            val index = codec.dequeueInputBuffer(AudioInputWaitUs)
            if (index < 0) continue
            val buffer = inputBuffer(index).apply { clear() }
            val shorts = inputShorts(index, buffer).apply { clear() }
            val n = minOf(samples, shorts.remaining()) / channels * channels
            if (n > 0) shorts.put(pcm, from, n)
            codec.queueInputBuffer(index, 0, n * 2, fed * 1_000_000 / rate, flags)
            fed += n / channels
            onFed(fed)
            return n
        }
        return 0
    }
    fun feedAll() {
        while (fed < aacInputFrames(totalUs, delay.get(), rate) && !stop.get()) {
            val want = minOf(rate / 2L, aacInputFrames(totalUs, delay.get(), rate) - fed).toInt()
            val real = minOf(want.toLong(), (totalFrames - fed).coerceAtLeast(0)).toInt()
            val samples = want * channels
            if (real == 0) block.fill(0.toShort(), 0, samples)
            else fillAudioBlock(mix(fed * 1_000_000 / rate, (fed + real) * 1_000_000 / rate), channels, want, block)
            var offset = 0
            while (offset < samples && !stop.get()) offset += queue(0, block, offset, samples - offset)
        }
    }
    feedAll()
    if (delay.await(stop)) feedAll()
    queue(MediaCodec.BUFFER_FLAG_END_OF_STREAM, block, 0, 0)
}

internal fun fillAudioBlock(mixed: ShortArray, channels: Int, frames: Int, dest: ShortArray) {
    val samples = frames * channels
    if (channels == 1) {
        val used = minOf(frames, mixed.size / 2)
        for (i in 0 until used) dest[i] = ((mixed[2 * i] + mixed[2 * i + 1]) / 2).toShort()
        dest.fill(0.toShort(), used, samples)
    } else {
        val used = minOf(samples, mixed.size)
        mixed.copyInto(dest, 0, 0, used)
        dest.fill(0.toShort(), used, samples)
    }
}

internal fun toChannels(stereo: ShortArray, channels: Int): ShortArray =
    if (channels != 1) stereo else ShortArray(stereo.size / 2) { ((stereo[2 * it] + stereo[2 * it + 1]) / 2).toShort() }

internal fun createAudioEncoder(a: AudioSettings): MediaCodec =
    startEncoder(MediaFormat.createAudioFormat(a.codec.mime, a.effectiveRate, a.channels).apply {
        if (a.codec == AudioCodec.Aac) setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
        setInteger(MediaFormat.KEY_BIT_RATE, a.bitrateKbps * 1000)
    }, a.codec.label)

internal fun startEncoder(format: MediaFormat, label: String): MediaCodec {
    val mime = format.getString(MediaFormat.KEY_MIME)!!
    var infos = CodecCatalog.infos
        .filter { it.isEncoder && !it.alias && it.supportedTypes.any { type -> type.equals(mime, ignoreCase = true) } }
        .sortedByDescending { it.hardware }
    if (mime.startsWith("audio/")) {
        val audio = MediaFormat.createAudioFormat(mime, format.getInteger(MediaFormat.KEY_SAMPLE_RATE), format.getInteger(MediaFormat.KEY_CHANNEL_COUNT))
        if (format.containsKey(MediaFormat.KEY_BIT_RATE)) audio.setInteger(MediaFormat.KEY_BIT_RATE, format.getInteger(MediaFormat.KEY_BIT_RATE))
        runCatching { MediaCodecList(MediaCodecList.REGULAR_CODECS).findEncoderForFormat(audio) }.getOrNull()?.let { found ->
            infos = infos.sortedByDescending { it.name == found }
        }
    }
    val names = infos.map { it.name }
    if (names.isEmpty()) throw ExportError(txt(R.string.export_support_no_encoder, label))
    for (name in names) {
        val codec = try { MediaCodec.createByCodecName(name) } catch (e: Exception) { Log.w("AMExport", "cannot create $name", e); continue }
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            return codec
        } catch (e: Exception) {
            Log.w("AMExport", "$name refused $format", e)
            codec.release()
        }
    }
    throw ExportError(txt(R.string.export_error_audio_encoder, label))
}

internal fun exportAacForTest(file: File, totalUs: Long) {
    val stop = AtomicBoolean()
    val failure = AtomicReference<Throwable>()
    val delay = EncoderDelay(aacDelayFrames(null))
    val codec = createAudioEncoder(AudioSettings())
    val mux = try { Mux(MuxerSink(file.path), 1) { failure.compareAndSet(null, it); stop.set(true) } }
        catch (t: Throwable) { codec.stop(); codec.release(); throw t }
    val output = thread(name = "am-aac-check") {
        try { drain(codec, mux, stop, 0, delay, totalUs, true) }
        catch (t: Throwable) { failure.compareAndSet(null, t); stop.set(true) }
    }
    try {
        feedAudio(codec, { from, to ->
            val frames = ((to - from) * ExportAudio.SAMPLE_RATE / 1_000_000).toInt()
            ShortArray(frames * ExportAudio.CHANNELS) { index ->
                val t = from / 1e6 + index / ExportAudio.CHANNELS.toDouble() / ExportAudio.SAMPLE_RATE
                if (t < 0.01 || t >= totalUs / 1e6 - 0.01) (10000 * kotlin.math.sin(t * 2 * Math.PI * 440)).toInt().toShort() else 0
            }
        }, totalUs, stop, delay)
        output.join()
        failure.get()?.let { throw it }
        mux.finish()
    } finally {
        stop.set(true)
        output.join()
        runCatching { codec.stop() }
        codec.release()
        mux.release()
    }
}

