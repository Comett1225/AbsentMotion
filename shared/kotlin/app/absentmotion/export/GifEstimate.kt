package app.absentmotion.export

import android.hardware.HardwareBuffer
import app.absentmotion.engine.EngineThread
import app.absentmotion.model.Scene
import app.absentmotion.platform.PlatformFeatures
import java.io.OutputStream
import kotlin.math.roundToLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal class ByteCounter : OutputStream() {
    var bytes = 0L
    override fun write(value: Int) { bytes++ }
    override fun write(data: ByteArray, offset: Int, length: Int) { bytes += length }
}

internal fun sizeSamples(frames: Int): List<Int> = listOf(0, frames / 4, frames / 2, frames * 3 / 4, frames - 1).map { it.coerceAtLeast(0) }.distinct()

internal data class SequenceSample(val frameMs: Double, val bytes: Long?)

internal data class GifSample(val bytes: Long, val encodeMs: List<Double>, val renderMs: List<Double> = emptyList(), val lanes: Int = 1)

internal fun gifSampleEstimate(width: Int, height: Int, frames: Int, samples: List<ByteArray>): GifSample {
    require(samples.isNotEmpty())
    var overhead = 0L
    val encodeMs = ArrayList<Double>()
    val sizes = samples.map { pixels ->
        val out = ByteCounter()
        val started = System.nanoTime()
        val writer = GifWriter(out, width, height)
        overhead = out.bytes + 1
        writer.frame(pixels, 100)
        encodeMs += (System.nanoTime() - started) / 1e6
        out.bytes - overhead + 1
    }
    return GifSample(overhead + sizes.sum() * frames / sizes.size, encodeMs)
}

internal fun gifTimeMs(frames: Int, sample: GifSample, renderMs: Long?): Long {
    fun median(values: List<Double>) = values.sorted().let { if (it.isEmpty()) 0.0 else it[it.size / 2] }
    val sampled = (DefaultSetupMs + frames * median(sample.renderMs)).roundToLong()
    return maxOf(renderMs ?: 0L, sampled) + (frames * median(sample.encodeMs) / sample.lanes.coerceAtLeast(1)).roundToLong()
}

internal fun drawSamples(frames: Int): List<Int> {
    val last = (frames - 1).coerceAtLeast(0)
    return listOf(0, 1, frames / 3, frames / 3 + 1, frames * 2 / 3, frames * 2 / 3 + 1).map { it.coerceIn(0, last) }
}

internal fun drawingMs(times: List<Double>, interpolation: FrameInterpolation): Double = when {
    PlatformFeatures.desktop || interpolation == FrameInterpolation.Off -> times.filterIndexed { i, _ -> i % 2 == 1 }.sorted()[1]
    else -> times.drop(2).average()
}

internal suspend fun measureVideoDraw(engine: EngineThread, scene: Scene, settings: ExportSettings): Double {
    val (width, height) = exportSize(scene, settings.shortSide, even = true)
    engine.checkSample(width, height)
    val frames = frameCount(scene, settings.fps)
    val buffer = HardwareBuffer.create(width, height, HardwareBuffer.RGBA_8888, 1, HardwareBuffer.USAGE_GPU_COLOR_OUTPUT or HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE)
    try {
        return engine.exportSession(scene, settings.smoothing, settings.fps) {
            try {
                val times = drawSamples(frames).map { index ->
                    val started = System.nanoTime()
                    check(renderInto(buffer, frameTimeMs(scene, settings.fps, index))) { "Cannot sample the drawing time" }
                    (System.nanoTime() - started) / 1e6
                }
                drawingMs(times, settings.interpolation)
            } finally {
                releaseBuffers()
            }
        }
    } finally {
        buffer.close()
    }
}

private suspend fun EngineThread.checkSample(width: Int, height: Int) {
    val side = maxPictureSize()
    check(width <= side && height <= side && stillFits(width, height)) { "Too large to sample ${width}x$height" }
}

internal suspend fun measureSequence(engine: EngineThread, scene: Scene, settings: ExportSettings): SequenceSample {
    val (width, height) = exportSize(scene, settings.shortSide, even = false)
    engine.checkSample(width, height)
    val frames = frameCount(scene, settings.fps)
    return engine.exportSession(scene, settings.smoothing, settings.fps) {
        suspend fun encoded(index: Int): Long {
            val pixels = still(frameTimeMs(scene, settings.fps, index), width, height) ?: error("Cannot sample the drawing time")
            return withContext(Dispatchers.Default) { ByteCounter().also { app.absentmotion.platform.encodeRgba(pixels, width, height, settings, null, it) }.bytes }
        }
        val times = drawSamples(frames).map { index ->
            val started = System.nanoTime()
            encoded(index)
            (System.nanoTime() - started) / 1e6
        }
        val sizes = sizeSamples(frames).map { encoded(it) }
        SequenceSample(drawingMs(times, settings.interpolation), (sizes.average() * frames).toLong())
    }
}

internal suspend fun measureGif(engine: EngineThread, scene: Scene, settings: ExportSettings): GifSample {
    val (width, height) = exportSize(scene, settings.shortSide, false)
    engine.checkSample(width, height)
    val frames = frameCount(scene, settings.fps)
    val kept = gifFrameCount(frames, settings.fps)
    return engine.exportSession(scene, settings.smoothing, settings.fps) {
        val renderMs = ArrayList<Double>()
        val samples = sizeSamples(frames).map { index ->
            val started = System.nanoTime()
            (still(frameTimeMs(scene, settings.fps, index), width, height)?.let { ImageEncode.flatten(it, settings.background, it) } ?: error("Cannot sample GIF size")).also {
                renderMs += (System.nanoTime() - started) / 1e6
            }
        }
        withContext(Dispatchers.Default) { gifSampleEstimate(width, height, kept, samples) }.copy(renderMs = renderMs, lanes = workLanes(width.toLong() * height * 6))
    }
}
