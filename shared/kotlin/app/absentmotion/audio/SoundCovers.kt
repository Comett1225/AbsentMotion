package app.absentmotion.audio

import android.content.Context
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import app.absentmotion.platform.readSoundCover
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal data class SoundCoverSource(val uri: String, val albumArt: Boolean, val date: Long = 0)

internal suspend fun <T : Any> SoundShelf.findCover(group: SoundGroup, load: suspend (SoundCoverSource) -> T?): T? {
    if (group == SoundGroup.Folders || group == SoundGroup.Songs) return null
    val tried = HashSet<SoundCoverSource>()
    for (sound in sounds) {
        currentCoroutineContext().ensureActive()
        val source = sound.albumArtUri?.let { SoundCoverSource(it, albumArt = true) }
            ?: SoundCoverSource(sound.uri, albumArt = false, date = sound.date)
        if (tried.add(source)) load(source)?.let { return it }
    }
    return null
}

private class CachedCover(val image: ImageBitmap?, val bytes: Int)

private val covers by lazy {
    object : LruCache<SoundCoverSource, CachedCover>(12 * 1024 * 1024) {
        override fun sizeOf(key: SoundCoverSource, value: CachedCover) = value.bytes
    }
}
private val coverWorkers = Dispatchers.IO.limitedParallelism(3)
private val coverLocks = Array(16) { Mutex() }

internal suspend fun SoundShelf.cover(context: Context, group: SoundGroup): ImageBitmap? = withContext(coverWorkers) {
    findCover(group) { source ->
        coverLocks[source.hashCode().mod(coverLocks.size)].withLock {
            val cached = covers.get(source)
            if (cached != null) return@withLock cached.image
            try {
                val bitmap = readSoundCover(context, source, 320)
                val image = bitmap?.asImageBitmap()
                covers.put(source, CachedCover(image, bitmap?.allocationByteCount ?: 1024))
                image
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            } catch (_: OutOfMemoryError) {
                null
            }
        }
    }
}
