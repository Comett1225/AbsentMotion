package app.absentmotion.ai

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.annotation.StringRes
import app.absentmotion.R
import app.absentmotion.i18n.AppText
import app.absentmotion.library.openableUri
import app.absentmotion.media.decodePicture
import app.absentmotion.model.Layer
import app.absentmotion.model.MediaDeclaration
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

internal const val REMOVE_LIGHT_SIDE = 512
internal const val MAX_REMOVE_GROW = 10
internal const val REMOVE_PIXELS = 24_000_000L
internal const val PHONE_REMOVE_PIXELS = 8_000_000L
private const val DEFAULT_GROW = 3
private const val SUBJECT_SIDE = 1024
private const val FRAME_SUBJECT_SIDE = 640
private const val MIN_MARGIN = 48
private const val FAR = Short.MAX_VALUE.toInt()
private const val STILL_LUMA = 6.0
private const val STILL_SAMPLES = 400

enum class RemoveQuality(@StringRes val title: Int, @StringRes val hint: Int) {
    Light(R.string.remove_light, R.string.remove_light_hint),
    Strong(R.string.remove_strong, R.string.remove_strong_hint);

    internal val model: AiModel get() = if (this == Light) AiModel.RemoveLight else AiModel.RemoveStrong
}

internal class Stroke(val points: List<Tap>, val size: Float)

internal data class RemoveSelection(val taps: List<Tap> = emptyList(), val strokes: List<Stroke> = emptyList(), val grow: Int = DEFAULT_GROW) {
    val empty: Boolean get() = taps.isEmpty() && strokes.isEmpty()
}

internal class InpaintWindow(val x: Int, val y: Int, val width: Int, val height: Int, val netWidth: Int, val netHeight: Int)

internal fun strongSide(ramBytes: Long, desktop: Boolean): Int = when {
    desktop -> 1024
    ramBytes >= 7_500_000_000L -> 768
    else -> 512
}

internal fun growPixels(grow: Int, width: Int, height: Int): Int = ((2 + 1.5f * grow.coerceIn(0, MAX_REMOVE_GROW)) * pictureUnit(width, height)).roundToInt()

internal fun featherPixels(width: Int, height: Int): Int = (2 * pictureUnit(width, height)).roundToInt().coerceAtLeast(2)

internal fun paintStrokes(mask: ByteArray, width: Int, height: Int, strokes: List<Stroke>) {
    val unit = min(width, height).toFloat()
    for (stroke in strokes) {
        val r = (stroke.size * unit / 2).coerceAtLeast(1f)
        val points = stroke.points.map { (u, v) -> u * width to v * height }
        val segments = if (points.size == 1) listOf(points[0] to points[0]) else points.zipWithNext()
        for ((a, b) in segments) {
            val x0 = max(0, (min(a.first, b.first) - r).toInt())
            val x1 = min(width - 1, ceil(max(a.first, b.first) + r).toInt())
            val y0 = max(0, (min(a.second, b.second) - r).toInt())
            val y1 = min(height - 1, ceil(max(a.second, b.second) + r).toInt())
            val dx = b.first - a.first
            val dy = b.second - a.second
            val length = dx * dx + dy * dy
            for (y in y0..y1) for (x in x0..x1) {
                val px = x + 0.5f - a.first
                val py = y + 0.5f - a.second
                val t = if (length == 0f) 0f else ((px * dx + py * dy) / length).coerceIn(0f, 1f)
                val ex = px - t * dx
                val ey = py - t * dy
                if (ex * ex + ey * ey <= r * r) mask[y * width + x] = -1
            }
        }
    }
}

internal fun holeBounds(mask: ByteArray, width: Int, height: Int, solid: Int = 255): IntArray? {
    var x0 = width
    var y0 = height
    var x1 = -1
    var y1 = -1
    for (y in 0 until height) {
        val row = y * width
        for (x in 0 until width) if ((mask[row + x].toInt() and 0xFF) >= solid) {
            if (x < x0) x0 = x
            if (x > x1) x1 = x
            if (y < y0) y0 = y
            y1 = y
        }
    }
    return if (x1 < 0) null else intArrayOf(x0, y0, x1 + 1, y1 + 1)
}

internal fun growAndFeather(mask: ByteArray, width: Int, height: Int, grow: Int, feather: Int): ByteArray {
    val out = ByteArray(width * height)
    val bounds = holeBounds(mask, width, height, 1) ?: return out
    val reach = grow + feather
    val rx0 = max(0, bounds[0] - reach)
    val ry0 = max(0, bounds[1] - reach)
    val rx1 = min(width, bounds[2] + reach)
    val ry1 = min(height, bounds[3] + reach)
    val w = rx1 - rx0
    val h = ry1 - ry0
    val d = ShortArray(w * h) { i -> if (mask[(ry0 + i / w) * width + rx0 + i % w].toInt() != 0) 0 else FAR.toShort() }
    fun at(i: Int) = d[i].toInt()
    for (y in 0 until h) for (x in 0 until w) {
        val i = y * w + x
        var v = at(i)
        if (v == 0) continue
        if (x > 0) v = min(v, at(i - 1) + 3)
        if (y > 0) {
            v = min(v, at(i - w) + 3)
            if (x > 0) v = min(v, at(i - w - 1) + 4)
            if (x < w - 1) v = min(v, at(i - w + 1) + 4)
        }
        d[i] = min(v, FAR).toShort()
    }
    for (y in h - 1 downTo 0) for (x in w - 1 downTo 0) {
        val i = y * w + x
        var v = at(i)
        if (v == 0) continue
        if (x < w - 1) v = min(v, at(i + 1) + 3)
        if (y < h - 1) {
            v = min(v, at(i + w) + 3)
            if (x < w - 1) v = min(v, at(i + w + 1) + 4)
            if (x > 0) v = min(v, at(i + w - 1) + 4)
        }
        d[i] = min(v, FAR).toShort()
    }
    for (y in 0 until h) for (x in 0 until w) {
        val distance = at(y * w + x) / 3f
        val a = if (distance <= grow) 255 else (255 * (1 - (distance - grow) / (feather + 1))).roundToInt()
        if (a > 0) out[(ry0 + y) * width + rx0 + x] = a.coerceAtMost(255).toByte()
    }
    return out
}

internal fun inpaintWindow(bounds: IntArray, width: Int, height: Int, light: Boolean, limit: Int): InpaintWindow {
    val bw = bounds[2] - bounds[0]
    val bh = bounds[3] - bounds[1]
    val margin = max(MIN_MARGIN, max(bw, bh) / 2)
    var cw = bw + 2 * margin
    var ch = bh + 2 * margin
    if (light) {
        val side = max(max(cw, ch), REMOVE_LIGHT_SIDE)
        cw = side
        ch = side
    }
    cw = min(cw, width)
    ch = min(ch, height)
    val x = ((bounds[0] + bounds[2]) / 2 - cw / 2).coerceIn(0, width - cw)
    val y = ((bounds[1] + bounds[3]) / 2 - ch / 2).coerceIn(0, height - ch)
    if (light) return InpaintWindow(x, y, cw, ch, REMOVE_LIGHT_SIDE, REMOVE_LIGHT_SIDE)
    val scale = min(1.0, limit.toDouble() / max(cw, ch))
    fun net(side: Int) = max(8, ((side * scale).roundToInt() + 7) / 8 * 8)
    return InpaintWindow(x, y, cw, ch, net(cw), net(ch))
}

internal fun resample(src: IntArray, sw: Int, sh: Int, dw: Int, dh: Int, left: Int = 0, top: Int = 0, stride: Int = sw): IntArray {
    fun at(x: Int, y: Int) = src[(top + y) * stride + left + x]
    if (sw == dw && sh == dh) return IntArray(dw * dh) { at(it % dw, it / dw) }
    val out = IntArray(dw * dh)
    if (dw <= sw && dh <= sh) {
        for (y in 0 until dh) {
            val y0 = (y.toLong() * sh / dh).toInt()
            val y1 = max(y0 + 1, ((y + 1).toLong() * sh / dh).toInt())
            for (x in 0 until dw) {
                val x0 = (x.toLong() * sw / dw).toInt()
                val x1 = max(x0 + 1, ((x + 1).toLong() * sw / dw).toInt())
                var a = 0L
                var r = 0L
                var g = 0L
                var b = 0L
                for (sy in y0 until y1) for (sx in x0 until x1) {
                    val p = at(sx, sy)
                    a += p ushr 24; r += (p shr 16) and 0xFF; g += (p shr 8) and 0xFF; b += p and 0xFF
                }
                val n = (x1 - x0).toLong() * (y1 - y0)
                out[y * dw + x] = (((a + n / 2) / n).toInt() shl 24) or (((r + n / 2) / n).toInt() shl 16) or (((g + n / 2) / n).toInt() shl 8) or ((b + n / 2) / n).toInt()
            }
        }
        return out
    }
    for (y in 0 until dh) {
        val fy = ((y + 0.5f) * sh / dh - 0.5f).coerceIn(0f, sh - 1f)
        val y0 = fy.toInt()
        val y1 = min(y0 + 1, sh - 1)
        val ty = fy - y0
        for (x in 0 until dw) {
            val fx = ((x + 0.5f) * sw / dw - 0.5f).coerceIn(0f, sw - 1f)
            val x0 = fx.toInt()
            val x1 = min(x0 + 1, sw - 1)
            val tx = fx - x0
            var v = 0
            for (shift in intArrayOf(24, 16, 8, 0)) {
                fun c(p: Int) = ((p ushr shift) and 0xFF).toFloat()
                val upper = c(at(x0, y0)) * (1 - tx) + c(at(x1, y0)) * tx
                val lower = c(at(x0, y1)) * (1 - tx) + c(at(x1, y1)) * tx
                v = v or ((upper * (1 - ty) + lower * ty).roundToInt().coerceIn(0, 255) shl shift)
            }
            out[y * dw + x] = v
        }
    }
    return out
}

internal fun shrinkMask(src: ByteArray, sw: Int, sh: Int, dw: Int, dh: Int, solid: Int = 255): ByteArray {
    val out = ByteArray(dw * dh)
    for (y in 0 until dh) {
        val y0 = (y.toLong() * sh / dh).toInt()
        val y1 = max(y0 + 1, ((y + 1).toLong() * sh / dh).toInt())
        for (x in 0 until dw) {
            val x0 = (x.toLong() * sw / dw).toInt()
            val x1 = max(x0 + 1, ((x + 1).toLong() * sw / dw).toInt())
            var hit = false
            for (sy in y0 until min(y1, sh)) {
                for (sx in x0 until min(x1, sw)) if ((src[sy * sw + sx].toInt() and 0xFF) >= solid) { hit = true; break }
                if (hit) break
            }
            if (hit) out[y * dw + x] = -1
        }
    }
    return out
}

internal fun enlargeMask(src: ByteArray, sw: Int, sh: Int, dw: Int, dh: Int): ByteArray {
    if (sw == dw && sh == dh) return src
    val out = ByteArray(dw * dh)
    for (y in 0 until dh) {
        val row = min(sh - 1, (y.toLong() * sh / dh).toInt()) * sw
        for (x in 0 until dw) out[y * dw + x] = src[row + min(sw - 1, (x.toLong() * sw / dw).toInt())]
    }
    return out
}

internal fun blendFill(target: IntArray, width: Int, window: InpaintWindow, fill: IntArray, alpha: ByteArray, base: IntArray = target) {
    for (y in 0 until window.height) for (x in 0 until window.width) {
        val at = (window.y + y) * width + window.x + x
        val a = alpha[at].toInt() and 0xFF
        if (a != 0) target[at] = mixArgb(base[at], fill[y * window.width + x], a / 255f)
    }
}

internal suspend fun inpaintArea(net: AiNet, light: Boolean, limit: Int, argb: IntArray, width: Int, height: Int, hole: ByteArray): Pair<InpaintWindow, IntArray>? {
    val bounds = holeBounds(hole, width, height) ?: return null
    val window = inpaintWindow(bounds, width, height, light, limit)
    val cropHole = ByteArray(window.width * window.height)
    for (y in 0 until window.height) System.arraycopy(hole, (window.y + y) * width + window.x, cropHole, y * window.width, window.width)
    val input = resample(argb, window.width, window.height, window.netWidth, window.netHeight, window.x, window.y, width)
    for (i in input.indices) input[i] = input[i] or 0xFF000000.toInt()
    val netHole = if (window.width == window.netWidth && window.height == window.netHeight) cropHole
        else shrinkMask(cropHole, window.width, window.height, window.netWidth, window.netHeight)
    val filled = net.inpaint(input, netHole, window.netWidth, window.netHeight)
    return window to resample(filled, window.netWidth, window.netHeight, window.width, window.height)
}

internal suspend fun subjectMask(context: Context, argb: IntArray, width: Int, height: Int, orientation: Int, taps: List<Tap>, side: Int = SUBJECT_SIDE): ByteArray {
    if (taps.isEmpty()) return ByteArray(width * height)
    val k = min(1.0, side.toDouble() / max(width, height))
    val sw = max(1, (width * k).roundToInt())
    val sh = max(1, (height * k).roundToInt())
    val small = resample(argb, width, height, sw, sh)
    val labels = app.absentmotion.platform.systemSubjects(small, sw, sh, orientation)
    val picked = if (labels != null) pickedLabels(labels, sw, sh, taps) else {
        val alpha = BackgroundRemoval.withFrameMatte(context) { matte -> uprightMatte(matte, small, sw, sh, orientation) }
        check(alpha.size == sw * sh) { AppText.get(R.string.ai_mask_unexpected_size) }
        clearUnpicked(alpha, sw, sh, taps)
        ByteArray(alpha.size) { if ((alpha[it].toInt() and 0xFF) >= 64) -1 else 0 }
    }
    return enlargeMask(picked, sw, sh, width, height)
}

internal fun pickedLabels(labels: ByteArray, width: Int, height: Int, taps: List<Tap>): ByteArray {
    val reach = max(4, (min(width, height) * 0.06f).roundToInt())
    val chosen = BooleanArray(256)
    for ((u, v) in taps) {
        val x = (u * width).toInt().coerceIn(0, width - 1)
        val y = (v * height).toInt().coerceIn(0, height - 1)
        var best = labels[y * width + x].toInt() and 0xFF
        var nearest = reach * reach + 1
        if (best == 0) for (ny in max(0, y - reach)..min(height - 1, y + reach)) for (nx in max(0, x - reach)..min(width - 1, x + reach)) {
            val label = labels[ny * width + nx].toInt() and 0xFF
            val d = (nx - x) * (nx - x) + (ny - y) * (ny - y)
            if (label != 0 && d < nearest) { nearest = d; best = label }
        }
        if (best != 0) chosen[best] = true
    }
    return ByteArray(labels.size) { if (chosen[labels[it].toInt() and 0xFF]) -1 else 0 }
}

internal suspend fun selectionAlpha(context: Context, argb: IntArray, width: Int, height: Int, orientation: Int, selection: RemoveSelection): ByteArray {
    val raw = subjectMask(context, argb, width, height, orientation, selection.taps)
    paintStrokes(raw, width, height, selection.strokes)
    return growAndFeather(raw, width, height, growPixels(selection.grow, width, height), featherPixels(width, height))
}

internal class CleanPlate(private val width: Int, private val height: Int) {
    private val plate = IntArray(width * height)
    private val seen = BooleanArray(width * height)
    private var started = false
    private var fill: IntArray? = null
    private var filled: BooleanArray? = null

    fun still(frame: IntArray, alpha: ByteArray): Boolean {
        if (!started) return false
        val step = max(1, (width * height / (STILL_SAMPLES * 16)))
        var sum = 0.0
        var count = 0
        var i = 0
        while (i < frame.size) {
            if (seen[i] && alpha[i].toInt() == 0) {
                sum += abs(lumaOf(frame[i]) - lumaOf(plate[i]))
                count++
            }
            i += step
        }
        return count >= STILL_SAMPLES && sum / count < STILL_LUMA
    }

    suspend fun background(frame: IntArray, alpha: ByteArray, inpaint: suspend (IntArray, ByteArray) -> IntArray?): IntArray {
        if (!still(frame, alpha)) {
            seen.fill(false)
            fill = null
            filled = null
            started = true
        }
        for (i in frame.indices) if (alpha[i].toInt() == 0) {
            plate[i] = frame[i]
            seen[i] = true
        }
        val unseen = BooleanArray(frame.size) { alpha[it].toInt() != 0 && !seen[it] }
        val known = filled
        if (unseen.any { it } && (known == null || unseen.indices.any { unseen[it] && !known[it] })) {
            val hole = ByteArray(frame.size) { if (unseen[it]) -1 else 0 }
            fill = inpaint(plate, hole)
            filled = unseen
        }
        val patch = fill
        return IntArray(frame.size) { if (seen[it] || patch == null) plate[it] else patch[it] }
    }
}

internal object ObjectRemoval {
    suspend fun picture(context: Context, uri: String, media: MediaDeclaration, selection: RemoveSelection, quality: RemoveQuality, limit: Int, progress: AiProgress): AiMedia {
        var picture: Bitmap? = null
        var file: java.io.File? = null
        var success = false
        try {
            progress(0f, AppText.get(R.string.ai_loading_ai_model))
            val decoded = checkNotNull(decodePicture(context.contentResolver, Uri.parse(openableUri(uri)), removeSide(media.width, media.height, app.absentmotion.platform.PlatformFeatures.desktop), keepOutOfMemory = true)) { AppText.get(R.string.ai_cannot_decode_image) }
            picture = decoded
            val width = decoded.width
            val height = decoded.height
            check(width >= 8 && height >= 8) { AppText.get(R.string.ai_cannot_decode_image) }
            val pixels = IntArray(width * height)
            decoded.getPixels(pixels, 0, width, 0, 0, width, height)
            progress(0.1f, AppText.get(R.string.remove_finding))
            val alpha = selectionAlpha(context, pixels, width, height, media.orientation, selection)
            coroutineContext.ensureActive()
            val hole = ByteArray(alpha.size) { if (alpha[it].toInt() == -1) -1 else 0 }
            progress(0.3f, AppText.get(R.string.remove_filling))
            val (window, fill) = AiNet.open(context, quality.model, gpu = false).use { net ->
                inpaintArea(net, quality == RemoveQuality.Light, limit, pixels, width, height, hole)
            } ?: error(AppText.get(R.string.remove_nothing))
            coroutineContext.ensureActive()
            blendFill(pixels, width, window, fill, alpha)
            val result = Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
            decoded.recycle()
            picture = result
            progress(0.9f, AppText.get(R.string.remove_saving))
            file = aiFile(context, "png")
            file.outputStream().use { check(result.compress(Bitmap.CompressFormat.PNG, 100, it)) { AppText.get(R.string.ai_cannot_save_image) } }
            coroutineContext.ensureActive()
            return aiMedia(context, file, "image/png", mapOf("width" to "$width", "height" to "$height", "orientation" to "${media.orientation}")).also { success = true }
        } finally {
            picture?.recycle()
            if (!success) file?.delete()
        }
    }

    suspend fun video(context: Context, layer: Layer, media: MediaDeclaration, selection: RemoveSelection, quality: RemoveQuality, limit: Int, progress: AiProgress): AiMedia {
        progress(0f, AppText.get(R.string.ai_loading_ai_model))
        return AiNet.open(context, quality.model, gpu = false).use { net ->
            rewriteVideo(context, VideoJob(layer, media), progress, frames(context, net, quality == RemoveQuality.Light, limit, selection, media.orientation))
        }
    }

    fun frames(context: Context, net: AiNet, light: Boolean, limit: Int, selection: RemoveSelection, orientation: Int): FrameWork {
        val follower = if (selection.taps.isEmpty()) null else PartFollower(selection.taps)
        var strokes: ByteArray? = null
        var plate: CleanPlate? = null
        return FrameWork { pts, argb, width, height, emit ->
            val painted = strokes?.takeIf { it.size == width * height } ?: ByteArray(width * height).also {
                paintStrokes(it, width, height, selection.strokes)
                strokes = it
            }
            val raw = painted.copyOf()
            if (follower != null) {
                val k = min(1.0, FRAME_SUBJECT_SIDE.toDouble() / max(width, height))
                val sw = max(1, (width * k).roundToInt())
                val sh = max(1, (height * k).roundToInt())
                val small = resample(argb, width, height, sw, sh)
                val labels = app.absentmotion.platform.systemSubjects(small, sw, sh, orientation)
                val alpha = labels?.let { l -> ByteArray(l.size) { if (l[it].toInt() != 0) -1 else 0 } }
                    ?: BackgroundRemoval.withFrameMatte(context) { matte -> uprightMatte(matte, small, sw, sh, orientation) }
                val kept = follower.next(alpha, sw, sh)
                val big = enlargeMask(ByteArray(kept.size) { if ((kept[it].toInt() and 0xFF) >= 64) -1 else 0 }, sw, sh, width, height)
                for (i in raw.indices) if (big[i].toInt() != 0) raw[i] = -1
            }
            val alpha = growAndFeather(raw, width, height, growPixels(selection.grow, width, height), featherPixels(width, height))
            if (holeBounds(alpha, width, height, 1) == null) emit(pts, argb) else {
                val clean = (plate ?: CleanPlate(width, height).also { plate = it }).background(argb, alpha) { base, hole ->
                    inpaintArea(net, light, limit, base, width, height, hole)?.let { (window, fill) ->
                        base.copyOf().also { out -> blendFill(out, width, window, fill, hole) }
                    }
                }
                val out = argb.copyOf()
                blendFill(out, width, InpaintWindow(0, 0, width, height, width, height), clean, alpha, argb)
                emit(pts, out)
            }
        }
    }
}

internal fun removeSide(width: Int, height: Int, desktop: Boolean): Int {
    val most = if (desktop) REMOVE_PIXELS else PHONE_REMOVE_PIXELS
    val side = max(width, height).coerceAtLeast(1)
    val pixels = width.toLong().coerceAtLeast(1) * height.toLong().coerceAtLeast(1)
    return if (pixels <= most) side else (side * sqrt(most.toDouble() / pixels)).toInt()
}
