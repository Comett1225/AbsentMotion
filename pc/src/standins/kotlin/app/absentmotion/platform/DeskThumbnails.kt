package app.absentmotion.platform

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeImageBitmap
import androidx.compose.ui.layout.ContentScale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.jetbrains.skia.Codec
import org.jetbrains.skia.Data

private class Animation(val frames: List<ImageBitmap>, val durations: IntArray, val bytes: Long)

private data class AnimationKey(val path: String, val stamp: Long)

private val animations = LinkedHashMap<AnimationKey, Animation>(64, 0.75f, true)
private var animationBytes = 0L

private fun animationKey(path: String): AnimationKey {
    val file = java.io.File(path)
    return AnimationKey(path, if (file.isFile) file.lastModified() * 31 + file.length() else 0L)
}

private fun keep(key: AnimationKey, animation: Animation) = synchronized(animations) {
    animations.remove(key)?.let { animationBytes -= it.bytes }
    animations[key] = animation
    animationBytes += animation.bytes
    val oldest = animations.values.iterator()
    while (animationBytes > CacheBytes && animations.size > 1) { animationBytes -= oldest.next().bytes; oldest.remove() }
}

internal fun decodeFrames(bytes: ByteArray): Pair<List<org.jetbrains.skia.Bitmap>, IntArray>? = runCatching {
    val codec = Codec.makeFromData(Data.makeFromBytes(bytes))
    val info = codec.imageInfo.withColorAlphaType(org.jetbrains.skia.ColorAlphaType.PREMUL)
    val count = codec.frameCount.coerceAtLeast(1).let { if (it * info.width.toLong() * info.height * 4 > AnimationBytes) 1 else it }
    val frames = codec.framesInfo
    val decoded = ArrayList<org.jetbrains.skia.Bitmap>(count)
    for (i in 0 until count) {
        val bitmap = org.jetbrains.skia.Bitmap()
        val prior = frames.getOrNull(i)?.requiredFrame?.takeIf { i > 0 && it in 0 until i }
        if (prior == null) {
            bitmap.allocPixels(info)
            bitmap.erase(0)
            codec.readPixels(bitmap, i)
        } else {
            bitmap.installPixels(info, decoded[prior].readPixels(info, info.minRowBytes, 0, 0), info.minRowBytes)
            if (runCatching { codec.readPixels(bitmap, i, prior) }.isFailure) { bitmap.erase(0); codec.readPixels(bitmap, i) }
        }
        bitmap.setImmutable()
        decoded += bitmap
    }
    decoded to IntArray(count) { frames.getOrNull(it)?.duration?.coerceAtLeast(20) ?: 100 }
}.getOrNull()

private fun decode(bytes: ByteArray): Animation? {
    val (frames, durations) = decodeFrames(bytes) ?: return null
    return Animation(frames.map { it.asComposeImageBitmap() }, durations, frames.sumOf { it.width.toLong() * it.height * 4 })
}

private const val CacheBytes = 48L shl 20
private const val AnimationBytes = 32L shl 20

@Composable
fun EffectPicture(catalog: app.absentmotion.effects.EffectCatalog, path: String?, scale: ContentScale) {
    if (path == null) return
    val cacheKey = animationKey(path)
    val animation by key(path) {
        produceState(synchronized(animations) { animations[cacheKey] }, catalog, cacheKey) {
            if (value == null) value = withContext(Dispatchers.IO) { catalog.bytes(path)?.let(::decode) }?.also { keep(cacheKey, it) }
        }
    }
    val shown = animation ?: return
    var frame by remember(shown) { mutableIntStateOf(0) }
    if (shown.frames.size > 1) LaunchedEffect(shown) {
        while (true) {
            delay(shown.durations[frame].toLong())
            frame = (frame + 1) % shown.frames.size
        }
    }
    Image(shown.frames[frame.coerceIn(0, shown.frames.size - 1)], null, Modifier.fillMaxSize(), contentScale = scale)
}
