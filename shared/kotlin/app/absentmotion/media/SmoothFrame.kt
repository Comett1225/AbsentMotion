package app.absentmotion.media

import app.absentmotion.export.FrameInterpolation
import app.absentmotion.export.MotionBlur
import app.absentmotion.export.SmoothLevel
import app.absentmotion.export.Smoothing
import app.absentmotion.model.FramePair
import app.absentmotion.model.Layer
import app.absentmotion.model.Scene
import app.absentmotion.model.VideoTiming
import app.absentmotion.model.localMs
import app.absentmotion.model.needs
import app.absentmotion.model.pairAround

internal data class SmoothFrame(val pair: FramePair, val before: Long, val after: Long, val blur: Float, val soft: Boolean, val interpolating: Boolean)

internal fun Layer.smoothFrame(timeMs: Double, scene: Scene, stamps: LongArray, fps: Int, rate: Double, smoothing: Smoothing, shown: () -> Long?): SmoothFrame? {
    val fill = mediaFill ?: return null
    val around = pairAround(timeMs, scene, stamps) ?: return null
    val method = smoothing.method
    val interpolating = method != FrameInterpolation.Off && needs(around, timeMs, scene, fps, rate)
    val chosen = when {
        interpolating -> around.pair
        method != FrameInterpolation.Off && !(fps == scene.fps && rate == 1.0) -> FramePair(around.pair.a, around.pair.a, 0f)
        else -> null
    }
    if (chosen == null && smoothing.blur == MotionBlur.Off) return null
    var pair = chosen ?: (shown() ?: return null).let { FramePair(it, it, 0f) }
    if (method == FrameInterpolation.Blend && smoothing.level == SmoothLevel.Low && pair.t > 0f) pair = pair.copy(t = ((pair.t - 0.25f) * 2).coerceIn(0f, 1f))
    val first = fill.inTime * 1000L - 500
    val last = fill.outTime * 1000L - 500
    fun step(pts: Long, by: Int): Long? {
        val at = stamps.binarySearch(pts).let { if (it >= 0) it else -it - 2 }
        return stamps.getOrNull(at + by)?.takeIf { it in first..last }
    }
    val soft = interpolating && method == FrameInterpolation.Blend && smoothing.level == SmoothLevel.High
    if ((soft || smoothing.blur != MotionBlur.Off) && pair.a == pair.b) step(pair.a, 1)?.let { pair = FramePair(pair.a, it, 0f) }
    val blur = if (smoothing.blur == MotionBlur.Off || pair.a == pair.b) 0f else {
        val mediaUs = VideoTiming(this).speed(localMs(timeMs, scene)) * rate * 1e6 / fps
        (smoothing.blur.shutter / 360 * mediaUs / (pair.b - pair.a) * smoothing.blurScale).toFloat()
    }
    return SmoothFrame(pair, if (soft) step(pair.a, -1) ?: pair.a else pair.a, if (soft) step(pair.b, 1) ?: pair.b else pair.b, blur, soft && pair.a != pair.b, interpolating)
}
