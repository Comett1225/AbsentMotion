package app.absentmotion.engine

import android.content.Context
import android.net.Uri
import app.absentmotion.ai.AiSmooth
import app.absentmotion.export.FrameInterpolation
import app.absentmotion.export.Smoothing
import app.absentmotion.media.VideoSources
import app.absentmotion.media.smoothFrame
import app.absentmotion.media.ptsAt
import app.absentmotion.model.Scene
import app.absentmotion.model.VideoTiming
import app.absentmotion.model.videoTimeUs
import app.absentmotion.model.exportFrameMs
import app.absentmotion.model.moshPlan
import app.absentmotion.model.layerTracks
import app.absentmotion.media.MediaEngine
import app.absentmotion.pc.engine.VideoSource
import java.io.Closeable

internal class DeskInterpolation(private val context: Context, private val smoothing: Smoothing, private val fps: Int, private var net: AiSmooth?) : Closeable {
    private val readers = HashMap<String, VideoSource>()
    private val stamps = HashMap<String, LongArray>()
    private val variableRates = HashMap<String, Boolean>()

    suspend fun apply(scene: Scene, timeMs: Int, engine: NativeEngine) {
        if (fps <= 0) return
        for (track in scene.layerTracks()) {
            val layer = track.layer
            val childScene = track.scene
            val position = track.timeAt(exportFrameMs(timeMs, fps), true) ?: continue
            val fill = layer.mediaFill?.takeIf { it.video } ?: continue
            if (layer.moshPlan(position.ms, childScene) != null) continue
            val file = Uri.parse(fill.uri).toFile()?.takeIf { it.isFile } ?: continue
            val times = stamps.getOrPut(fill.uri) { VideoSources.timestamps(context, fill.uri) }
            if (times.size < 2) continue
            val timing = VideoTiming(layer)
            val mapped = position.ms
            val shown = track.timeAt(timeMs.toDouble(), true)?.ms?.toInt()
            val frame = layer.smoothFrame(mapped, childScene, times, fps, position.rate, smoothing) {
                shown?.let { times.ptsAt(layer.videoTimeUs(it, childScene, timing)) }
            } ?: continue
            val reader = readers.getOrPut(fill.uri) { MediaEngine.current.videoSource(file, 8192, 16_000_000) }
            val variable = variableRates.getOrPut(fill.uri) { times.variableRate() }
            fun read(stamp: Long) = if (variable) reader.frameExact(stamp) else reader.frame((stamp + 999) / 1000)
            val a = frame.pair.a
            val b = frame.pair.b
            if (a == b) {
                val one = checkNotNull(read(a))
                check(engine.setLayerFrame(fill.uri, layer.id, one.width, one.height, one.rgba))
                continue
            }
            if (b > fill.outTime.toLong() * 1000L - 500 || b < a) continue
            val interpolate = frame.interpolating
            val t = frame.pair.t
            val first = checkNotNull(read(a))
            val width = first.width
            val height = first.height
            val before = first.rgba.copyOf()
            val second = checkNotNull(read(b))
            if (second.width != width || second.height != height) continue
            val after = second.rgba.copyOf()
            val blur = frame.blur
            if (interpolate && smoothing.method == FrameInterpolation.Ai && net != null && t > 0.001f && t < 0.999f) {
                fun argb(bytes: ByteArray) = IntArray(width * height) { i ->
                    ((bytes[4*i+3].toInt() and 255) shl 24) or ((bytes[4*i].toInt() and 255) shl 16) or
                        ((bytes[4*i+1].toInt() and 255) shl 8) or (bytes[4*i+2].toInt() and 255)
                }
                val result = try { net?.between(argb(before), argb(after), width, height, t) }
                    catch (e: kotlinx.coroutines.CancellationException) { throw e }
                    catch (_: Exception) { net?.close(); net = null; null }
                    catch (_: OutOfMemoryError) { net?.close(); net = null; null }
                if (result != null) {
                    val rgba = ByteArray(width * height * 4)
                    for (i in result.indices) {
                        rgba[4*i] = (result[i] shr 16).toByte(); rgba[4*i+1] = (result[i] shr 8).toByte()
                        rgba[4*i+2] = result[i].toByte(); rgba[4*i+3] = (result[i] ushr 24).toByte()
                    }
                    check(engine.interpolate(fill.uri, layer.id, width, height, before, after, null, null, rgba, t, 3, blur, smoothing.flowParams(floatArrayOf(4f, 5f, 6f, 1f, 0.15f, 4f))))
                    continue
                }
            }
            fun extra(stamp: Long): ByteArray? = read(stamp)?.takeIf { it.width == width && it.height == height }?.rgba?.copyOf()
            val previous = if (frame.soft) extra(frame.before) else null
            val following = if (frame.soft) extra(frame.after) else null
            val mode = if (!interpolate) 0 else when (smoothing.method) { FrameInterpolation.Blend -> 1; else -> 2 }
            val params = smoothing.flowParams(floatArrayOf(4f, 5f, 6f, 1f, 0.15f, 4f))
            check(engine.interpolate(fill.uri, layer.id, width, height, before, after, previous, following, null, t, mode, blur, params))
        }
    }

    override fun close() { readers.values.forEach { it.close() }; net?.close() }

    companion object {
        suspend fun open(context: Context, smoothing: Smoothing, fps: Int): DeskInterpolation {
            val net = if (smoothing.method == FrameInterpolation.Ai) try { AiSmooth.open(context, smoothing.level) }
                catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (_: Exception) { null }
                catch (_: OutOfMemoryError) { null } else null
            return DeskInterpolation(context, smoothing, fps, net)
        }
    }
}
