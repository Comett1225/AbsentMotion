package app.absentmotion.media

import app.absentmotion.model.LayerTrack
import app.absentmotion.model.Scene
import app.absentmotion.model.XmlNode
import app.absentmotion.model.layerTracks

internal data class PreviewVideoStamp(val scene: Scene, val timeMs: Int, val playing: Boolean, val uri: String? = null) {
    fun matches(scene: Scene, timeMs: Int, playing: Boolean): Boolean =
        (this.scene.node === scene.node || this.scene == scene) && if (playing) this.playing || this.timeMs == timeMs else this.timeMs == timeMs
}

internal data class VideoSample(val track: LayerTrack, val timeMs: Double) {
    val layer get() = track.layer
    val scene get() = track.scene
}

private const val WARM_MS = 1000

private class VideoSampleCache(
    val node: XmlNode,
    val timeMs: Int,
    val playing: Boolean,
    val warm: Boolean,
    val samples: List<VideoSample>,
)

private class VideoTracksCache(val node: XmlNode, val tracks: List<LayerTrack>)

@Volatile private var videoTracksCache: VideoTracksCache? = null
@Volatile private var videoSampleCache: VideoSampleCache? = null

internal fun Scene.videoSamples(timeMs: Int, playing: Boolean, warm: Boolean): List<VideoSample> {
    val cached = videoSampleCache
    if (cached != null && cached.node === node && cached.timeMs == timeMs && cached.playing == playing && cached.warm == warm) return cached.samples
    val samples = samplesAt(timeMs, playing, warm)
    videoSampleCache = VideoSampleCache(node, timeMs, playing, warm, samples)
    return samples
}

private fun Scene.videoTracks(): List<LayerTrack> {
    val cached = videoTracksCache
    if (cached != null && cached.node === node) return cached.tracks
    return layerTracks().filter { track -> track.layer.mediaFill?.let { it.video && !isMissing(it.uri) } == true }
        .also { videoTracksCache = VideoTracksCache(node, it) }
}

private fun Scene.samplesAt(timeMs: Int, playing: Boolean, warm: Boolean): List<VideoSample> {
    val tracks = videoTracks()
    fun at(ms: Int, among: List<LayerTrack>) = among.mapNotNull { track -> track.timeAt(ms.toDouble(), true)?.let { VideoSample(track, it.ms) } }
    val now = at(timeMs, tracks)
    if (!warm) return now
    val rest = tracks.filter { track -> now.none { it.track === track } && track.endMs > timeMs - WARM_MS && track.startMs <= timeMs + WARM_MS }
    if (rest.isEmpty()) return now
    val frame = frameAt(timeMs)
    val steps = if (playing) listOf(1) else listOf(1, -1)
    val near = steps.flatMap { step ->
        (1..fps * WARM_MS / 1000).asSequence().map { frame + step * it }.takeWhile { it >= 0 }
            .map { at(frameStart(it), rest) }.firstOrNull { it.isNotEmpty() }.orEmpty()
    }
    return now + near.distinctBy { it.layer.id }.filter { sample -> now.none { it.layer.id == sample.layer.id } }
}
