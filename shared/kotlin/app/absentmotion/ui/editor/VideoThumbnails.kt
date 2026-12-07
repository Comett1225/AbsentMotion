package app.absentmotion.ui.editor

import android.content.Context
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import app.absentmotion.media.FrameGrabber
import app.absentmotion.media.VideoProxies
import app.absentmotion.media.VideoSources
import app.absentmotion.media.openGrabber
import app.absentmotion.media.ptsAt
import app.absentmotion.model.Layer
import app.absentmotion.model.Scene
import app.absentmotion.model.videoTimeUs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.delay
import kotlin.coroutines.coroutineContext
import kotlin.math.floor
import app.absentmotion.library.openableUri

internal data class FrameKey(val uri: String, val version: String, val timeUs: Long)

private data class StripRequest(val uri: String, val version: String?, val tiles: List<Pair<Int, Long>>)

private const val THUMBNAIL_BUDGET = 8L shl 20

private class ThumbnailCache {
    private class Entry(val image: ImageBitmap, val bytes: Long)

    private val map = LinkedHashMap<FrameKey, Entry>(16, 0.75f, true)
    private var bytes = 0L

    @Synchronized operator fun get(key: FrameKey): ImageBitmap? = map[key]?.image

    @Synchronized operator fun set(key: FrameKey, image: ImageBitmap) {
        val entry = Entry(image, image.width.toLong() * image.height * 4)
        map.put(key, entry)?.let { bytes -= it.bytes }
        bytes += entry.bytes
        val iterator = map.entries.iterator()
        while (bytes > THUMBNAIL_BUDGET && iterator.hasNext()) {
            bytes -= iterator.next().value.bytes
            iterator.remove()
        }
    }

    @Synchronized fun keepOnlyVersion(uri: String, version: String?) {
        val iterator = map.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (entry.key.uri == uri && entry.key.version != version) {
                bytes -= entry.value.bytes
                iterator.remove()
            }
        }
    }

    @Synchronized fun clear() {
        map.clear()
        bytes = 0
    }
}

private val thumbnails = ThumbnailCache()
private val versions = MutableStateFlow(SourceVersions())
private val retrievers = java.util.concurrent.ConcurrentHashMap<String, Mutex>()
private fun retrieving(uri: String) = retrievers.getOrPut(uri) { Mutex() }

internal fun dropVideoThumbnails() = thumbnails.clear()

internal fun distrustVideoThumbnails() {
    versions.update { it.copy(trusted = false) }
    thumbnails.clear()
}

internal suspend fun recheckVideoThumbnails(context: Context) {
    val known = versions.value.versions.keys
    val fresh = withContext(Dispatchers.IO) { known.associateWith { thumbnailVersion(context, it) } }
    versions.update { current -> fresh.entries.fold(current) { next, (uri, version) -> next.with(uri, version) }.copy(trusted = true) }
    fresh.forEach { (uri, version) -> thumbnails.keepOnlyVersion(uri, version) }
}

private fun thumbnailVersion(context: Context, uri: String): String? = app.absentmotion.media.mediaVersion(context, uri)

private fun cachedFrames(uri: String, version: String?, tiles: List<Pair<Int, Long>>): List<Pair<Int, ImageBitmap>> =
    if (version == null) emptyList() else cachedTiles(tiles) { thumbnails[FrameKey(uri, version, it)] }

@Composable
internal fun VideoLayerThumbnail(layer: Layer, modifier: Modifier) {
    val scene = Scene(app.absentmotion.model.XmlNode("scene", mapOf("fps" to "30"), listOf(layer.node)))
    val picture = videoStripPicture(layer, scene, layer.startTime.toFloat(), layer.startTime.toFloat(), 100f)
    picture?.let { Image(it.bitmap, layer.label, modifier) } ?: Box(modifier)
}

@Composable
internal fun videoStripPicture(layer: Layer, scene: Scene, fromMs: Float, toMs: Float, tileMs: Float): StripPicture? {
    val context = LocalContext.current.applicationContext
    val uri = layer.mediaFill?.uri ?: return null
    if (fromMs > layer.endTime || toMs < layer.startTime) return null
    val tiles = remember(layer.node, fromMs, toMs, tileMs, scene.fps) { thumbnailTimes(layer, scene, fromMs, toMs, tileMs) }
    val checked by versions.collectAsState()
    val request = StripRequest(uri, checked.versions[uri], tiles)
    val seed = remember(request, checked.trusted) { cachedFrames(uri, checked.seed(uri), tiles) }
    val spacing = remember { floatArrayOf(tileMs) }
    val shown by produceState(null as Stamped<StripRequest, List<Pair<Int, ImageBitmap>>>?, request) {
        if (value != null && spacing[0] != tileMs) kotlinx.coroutines.delay(120)
        spacing[0] = tileMs
        val version = withContext(Dispatchers.IO) { thumbnailVersion(context, uri) }
        if (version != request.version) { versions.update { it.with(uri, version) }; thumbnails.keepOnlyVersion(uri, version); return@produceState }
        val known = cachedFrames(uri, version, tiles)
        if (version == null || known.size == tiles.size || value?.key?.uri != uri) value = Stamped(request, known)
        if (version != null && known.size < tiles.size) value = Stamped(request, withContext(Dispatchers.IO) { retrieving(uri).withLock { thumbnailsAt(context, uri, version, tiles) } }.ifEmpty { known })
    }
    val pictures = shown.of(request) ?: seed.takeIf { it.size == tiles.size } ?: shown?.takeIf { it.key.uri == uri }?.value?.takeIf { it.size > seed.size } ?: seed
    val bitmap = pictures.firstOrNull()?.second ?: return null
    return StripPicture(bitmap, IntOffset.Zero, IntSize(bitmap.width, bitmap.height), pictures)
}

internal fun thumbnailTimes(layer: Layer, scene: Scene, fromMs: Float, toMs: Float, tileMs: Float): List<Pair<Int, Long>> {
    val step = tileMs.coerceAtLeast(1f)
    val first = floor(((fromMs - layer.startTime).coerceAtLeast(0f)) / step).toInt()
    val last = floor(((toMs.coerceAtMost(layer.endTime.toFloat()) - layer.startTime).coerceAtLeast(0f)) / step).toInt().coerceAtLeast(first)
    val timing = timingOf(layer)
    return (first..last).map { i ->
        val projectTime = (layer.startTime + i * step).toInt()
        projectTime to layer.videoTimeUs(projectTime, scene, timing)
    }
}

internal fun tileReach(tiles: List<Pair<Int, Long>>, index: Int): Long {
    val at = tiles[index].second
    val gaps = listOfNotNull(tiles.getOrNull(index - 1)?.let { at - it.second }, tiles.getOrNull(index + 1)?.let { it.second - at }).map { kotlin.math.abs(it) }
    return (gaps.minOrNull() ?: 0L) / 2
}

internal suspend fun videoFrameSample(context: Context, uri: String, timeUs: Long): ImageBitmap? {
    val version = withContext(Dispatchers.IO) { thumbnailVersion(context, uri) } ?: return null
    return withContext(Dispatchers.IO) { retrieving(uri).withLock { thumbnailsAt(context, uri, version, listOf(0 to timeUs)) } }.firstOrNull()?.second
}

private suspend fun thumbnailsAt(context: Context, uri: String, version: String, tiles: List<Pair<Int, Long>>): List<Pair<Int, ImageBitmap>> {
    var retriever: FrameGrabber? = null
    return try {
        val pts = VideoSources.timestamps(context, uri)
        val source = VideoProxies.ready(context, uri, version) ?: uri
        tiles.withIndex().mapNotNull { (i, tile) ->
            val (projectTime, timeUs) = tile
            coroutineContext.ensureActive()
            while (VideoProxies.paused) {
                retriever?.release()
                retriever = null
                delay(250)
            }
            val time = pts.ptsAt(timeUs)
            val key = FrameKey(uri, version, time)
            val picture = thumbnails[key] ?: (retriever ?: openGrabber(context, Uri.parse(openableUri(source))).also { retriever = it }).tileFrame(time, tileReach(tiles, i), 160, 96)?.asImageBitmap()?.also { thumbnails[key] = it }
            picture?.let { projectTime to it }
        }
    } catch (e: CancellationException) { throw e } catch (_: Exception) { emptyList() } finally { retriever?.release() }
}
