package app.absentmotion.ai

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.annotation.StringRes
import app.absentmotion.Feature
import app.absentmotion.R
import app.absentmotion.Tier
import app.absentmotion.i18n.AppText
import app.absentmotion.media.decodePicture
import app.absentmotion.model.MediaDeclaration
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import java.io.File
import kotlin.coroutines.coroutineContext

internal const val CUTOUT_SIDE = 768
internal const val CUTOUT_LARGE_SIDE = 1024
internal const val CUTOUT_SMALL_SIDE = 512
private const val CUTOUT_LARGE_RAM = 11_000_000_000L

enum class CutoutQuality(@StringRes val title: Int, @StringRes val hint: Int) {
    Standard(R.string.cutout_standard, R.string.cutout_standard_hint),
    Best(R.string.cutout_best, R.string.cutout_best_hint),
}

internal class CutoutChoice(private val read: () -> String?, private val write: (String) -> Unit) {
    val saved: CutoutQuality? get() = CutoutQuality.entries.firstOrNull { it.name == read() }

    fun asks(offered: Boolean): Boolean = offered && saved == null

    fun quality(offered: Boolean): CutoutQuality = if (offered) saved ?: CutoutQuality.Standard else CutoutQuality.Standard

    fun choose(quality: CutoutQuality) = write(quality.name)

    companion object {
        private const val KEY = "cutoutQuality"

        fun of(context: Context): CutoutChoice = context.getSharedPreferences("settings", Context.MODE_PRIVATE).let { prefs ->
            CutoutChoice({ prefs.getString(KEY, null) }) { prefs.edit().putString(KEY, it).apply() }
        }
    }
}

internal class CutoutResult<T>(val value: T, @StringRes val note: Int?)

internal suspend fun <T> bestOrStandard(quality: CutoutQuality, install: suspend () -> Unit, best: suspend () -> T, standard: suspend () -> T): CutoutResult<T> {
    if (quality == CutoutQuality.Standard) return CutoutResult(standard(), null)
    try {
        install()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        return CutoutResult(standard(), R.string.cutout_fallback_download)
    }
    try {
        return CutoutResult(best(), null)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
    } catch (_: OutOfMemoryError) {
    } catch (_: LinkageError) {
    }
    return CutoutResult(standard(), R.string.cutout_fallback_failed)
}

internal suspend fun <T> smallOrStandard(install: suspend () -> Unit, small: suspend () -> T, standard: suspend () -> T): T =
    bestOrStandard(CutoutQuality.Best, install, small, standard).value

internal fun cutoutSide(ramBytes: Long, gpu: Boolean): Int = if (gpu && ramBytes >= CUTOUT_LARGE_RAM) CUTOUT_LARGE_SIDE else CUTOUT_SIDE

internal object BestCutout {
    val offered: Boolean get() = BackgroundRemoval.AVAILABLE

    val kept: Boolean get() = offered && Tier.has(Feature.BestCutout)

    @Volatile var sideOverride: Int? = null

    suspend fun install(context: Context, progress: (Float) -> Unit) {
        if (!AiModel.Cutout.installed(context)) {
            AiModel.dropReplaced(context)
            AiModel.Cutout.download(context, progress)
        }
    }

    suspend fun installSmall(context: Context, progress: (Float) -> Unit) {
        if (!AiModel.CutoutSmall.installed(context)) AiModel.CutoutSmall.download(context, progress)
    }

    suspend fun run(context: Context, uri: String, original: MediaDeclaration?, limit: Int, cutout: Cutout = Cutout(), progress: AiProgress): AiMedia =
        cut(context, AiModel.Cutout, uri, original, limit, cutout, progress)

    suspend fun runSmall(context: Context, uri: String, original: MediaDeclaration?, limit: Int, cutout: Cutout = Cutout(), progress: AiProgress): AiMedia =
        cut(context, AiModel.CutoutSmall, uri, original, limit, cutout, progress)

    private suspend fun cut(context: Context, model: AiModel, uri: String, original: MediaDeclaration?, limit: Int, cutout: Cutout, progress: AiProgress): AiMedia {
        val small = model == AiModel.CutoutSmall
        var bitmap: Bitmap? = null
        var file: File? = null
        var success = false
        try {
            file = aiFile(context, "png")
            progress(0f, AppText.get(R.string.ai_loading_model))
            val gpu = AiDevice.probeGpu(context, model)
            val side = if (small) CUTOUT_SMALL_SIDE else sideOverride ?: cutoutSide(aiRam(context), gpu)
            coroutineContext.ensureActive()
            val turn = original?.orientation ?: 0
            val stored = decode(context, Uri.parse(uri), limit.coerceAtLeast(1))
            bitmap = stored
            val picture = stored.turned(turn).also { if (it !== stored) { bitmap = it; stored.recycle() } }
            progress(0.2f, AppText.get(R.string.ai_removing_background))
            AiNet.open(context, model, paramName = when { small -> CUTOUT_SMALL_PARAM; side == CUTOUT_LARGE_SIDE -> CUTOUT_PARAM_1024; else -> CUTOUT_PARAM_768 }).use { it.cutout(picture, side) }
            picture.setHasAlpha(true)
            picture.isPremultiplied = false
            if (!cutout.plain) picture.refineAlpha(cutout.turned(turn))
            progress(0.9f, AppText.get(R.string.ai_saving_transparent))
            val result = picture.turned(360 - turn).also { if (it !== picture) { bitmap = it; picture.recycle() } }
            file.outputStream().use { check(result.compress(Bitmap.CompressFormat.PNG, 100, it)) { AppText.get(R.string.ai_cannot_save_image) } }
            coroutineContext.ensureActive()
            return aiMedia(context, file, "image/png", mapOf("width" to "${result.width}", "height" to "${result.height}",
                "orientation" to "${original?.orientation ?: 0}")).also { success = true }
        } finally {
            bitmap?.recycle()
            if (!success) file?.delete()
        }
    }

    private fun Bitmap.refineAlpha(cutout: Cutout) {
        val row = IntArray(width)
        val alpha = ByteArray(width * height)
        for (y in 0 until height) {
            getPixels(row, 0, width, 0, y, width, 1)
            for (x in 0 until width) alpha[y * width + x] = (row[x] ushr 24).toByte()
        }
        val refined = cutout.refine(alpha, width, height)
        for (y in 0 until height) {
            getPixels(row, 0, width, 0, y, width, 1)
            for (x in 0 until width) row[x] = (row[x] and 0x00FFFFFF) or ((refined[y * width + x].toInt() and 0xFF) shl 24)
            setPixels(row, 0, width, 0, y, width, 1)
        }
    }

    private fun decode(context: Context, uri: Uri, limit: Int): Bitmap {
        val resolver = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        check(bounds.outWidth > 0 && bounds.outHeight > 0) { AppText.get(R.string.ai_cannot_read_image) }
        val decoded = checkNotNull(decodePicture(resolver, uri, matteLimit(bounds.outWidth, bounds.outHeight, limit), keepOutOfMemory = true)) { AppText.get(R.string.ai_cannot_decode_image) }
        if (decoded.isMutable && decoded.config == Bitmap.Config.ARGB_8888) return decoded
        return try { checkNotNull(decoded.copy(Bitmap.Config.ARGB_8888, true)) { AppText.get(R.string.ai_cannot_decode_image) } } finally { decoded.recycle() }
    }
}

private fun turnedIndex(x: Int, y: Int, w: Int, h: Int, quarters: Int): Int = when (quarters) {
    1 -> x * h + (h - 1 - y)
    2 -> (h - 1 - y) * w + (w - 1 - x)
    else -> (w - 1 - x) * h + y
}

internal fun Bitmap.turned(degrees: Int): Bitmap {
    val quarters = Math.floorMod(degrees / 90, 4)
    if (quarters == 0) return this
    val w = width
    val h = height
    val source = IntArray(w * h).also { getPixels(it, 0, w, 0, 0, w, h) }
    val target = IntArray(w * h)
    for (y in 0 until h) for (x in 0 until w) target[turnedIndex(x, y, w, h, quarters)] = source[y * w + x]
    val out = Bitmap.createBitmap(if (quarters == 2) w else h, if (quarters == 2) h else w, Bitmap.Config.ARGB_8888)
    out.setHasAlpha(true)
    out.isPremultiplied = isPremultiplied
    out.setPixels(target, 0, out.width, 0, 0, out.width, out.height)
    return out
}

internal fun ByteArray.turned(width: Int, height: Int, degrees: Int): ByteArray {
    val quarters = Math.floorMod(degrees / 90, 4)
    if (quarters == 0) return this
    val target = ByteArray(size)
    for (y in 0 until height) for (x in 0 until width) target[turnedIndex(x, y, width, height, quarters)] = this[y * width + x]
    return target
}
