package app.absentmotion.editor

import app.absentmotion.R
import app.absentmotion.audio.BeatAnalysis
import app.absentmotion.audio.BeatBand
import app.absentmotion.audio.BeatHit
import app.absentmotion.audio.BeatMode
import app.absentmotion.audio.Beats
import app.absentmotion.audio.OfflineMix
import app.absentmotion.audio.Resampler
import app.absentmotion.audio.soundUri
import app.absentmotion.export.FloatMix
import app.absentmotion.i18n.AppText
import app.absentmotion.model.Layer
import app.absentmotion.model.Scene
import app.absentmotion.platform.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.Closeable
import kotlin.coroutines.coroutineContext
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

fun EditorState.toggleBookmark() = edit { it.withBookmarkToggled(frame) }

fun EditorState.removeAllBookmarks() = edit { it.withoutBookmarks() }

internal fun hasBookmarkNear(sorted: List<Int>, time: Int, tolerance: Double): Boolean {
    val at = sorted.binarySearch(time)
    if (at >= 0) return true
    val next = -at - 1
    return next < sorted.size && abs(sorted[next] - time) <= tolerance || next > 0 && abs(sorted[next - 1] - time) <= tolerance
}

internal fun Scene.isClipBeat(layer: Layer, t: Int): Boolean = frameAt(t) in frameAt(layer.startTime)..frameAt(layer.endTime)

internal suspend fun analyzeLayerBeats(context: Context, scene: Scene, layer: Layer): BeatAnalysis {
    if (layer.soundUri == null) error(AppText.get(R.string.edit_beats_select_layer))
    val lengthMs = layer.endTime - layer.startTime
    if (lengthMs <= 0) error(AppText.get(R.string.edit_beats_no_sound))
    val alone = Scene(
        scene.node.copy(
            children = scene.node.children.filter { it.name !in Scene.LAYER_TAGS } +
                layer.node.with("hidden", null).let { node ->
                    node.copy(children = node.children.filterNot { it.name == "gain" })
                },
        ),
    )
    val rate = Beats.ANALYSIS_RATE
    val mix = withContext(Dispatchers.IO) { OfflineMix.of(context, alone, Resampler.HIGH, rate = rate) }
        ?: error(AppText.get(R.string.edit_beats_no_sound))
    val stream = Beats.Stream(rate)
    val floatMix = mix as? FloatMix
    try {
        withContext(Dispatchers.IO) {
            val stepMs = 1000
            var cursor = layer.startTime
            val end = layer.endTime
            var mono = FloatArray(rate + 256)
            while (cursor < end) {
                coroutineContext.ensureActive()
                val next = min(end, cursor + stepMs)
                val startUs = cursor * 1000L
                val endUs = next * 1000L
                if (floatMix != null) {
                    val stereo = floatMix.floats(startUs, endUs)
                    val frames = stereo.size / 2
                    if (frames > mono.size) mono = FloatArray(frames)
                    for (i in 0 until frames) mono[i] = 0.5f * (stereo[2 * i] + stereo[2 * i + 1])
                    if (frames > 0) stream.add(mono, frames)
                } else {
                    val stereo = mix(startUs, endUs)
                    val frames = stereo.size / 2
                    if (frames > mono.size) mono = FloatArray(frames)
                    for (i in 0 until frames) mono[i] = (stereo[2 * i] + stereo[2 * i + 1]) / 65536f
                    if (frames > 0) stream.add(mono, frames)
                }
                cursor = next
            }
        }
    } finally {
        (mix as? Closeable)?.close()
    }
    return withContext(Dispatchers.Default) { stream.analyze() }
}

internal fun EditorState.applyBeatMarkers(
    layer: Layer,
    hits: List<BeatHit>,
    replaceInClip: Boolean = true,
): Int {
    val fps = scene.fps
    val first = scene.frameAt(layer.startTime)
    val last = scene.frameAt(layer.endTime)
    val frames = hits.map { ((layer.startTime + it.atMs) * fps / 1000.0).roundToInt() }
        .filter { it in first..last }
        .distinct()
    var added = 0
    edit { s ->
        val base = if (replaceInClip) {
            Scene(
                s.node.copy(
                    children = s.node.children.filterNot { c ->
                        c.name == "bookmark" && c["beat"] == "1" && c["t"]?.toIntOrNull()?.let { s.isClipBeat(layer, it) } == true
                    },
                ),
            )
        } else s
        val existing = base.bookmarks
        val times = frames.map(base::frameStart).filter { t -> !hasBookmarkNear(existing, t, 1000.0 / fps) }
        added = times.size
        base.withBookmarks(times, beat = true)
    }
    return added
}

internal fun EditorState.clearClipBookmarks(layer: Layer): Int {
    var removed = 0
    edit { s ->
        val filtered = s.node.children.filterNot { c ->
            val drop = c.name == "bookmark" && c["beat"] == "1" && c["t"]?.toIntOrNull()?.let { s.isClipBeat(layer, it) } == true
            if (drop) removed++
            drop
        }
        if (removed == 0) s else Scene(s.node.copy(children = filtered))
    }
    return removed
}

suspend fun EditorState.markBeatsNote(context: Context): String = try {
    markBeats(context).let {
        if (it == 0) context.getString(R.string.menu_no_new_beats)
        else context.resources.getQuantityString(R.plurals.menu_beats_marked, it, it.toString())
    }
} catch (e: kotlinx.coroutines.CancellationException) {
    throw e
} catch (e: Exception) {
    app.absentmotion.i18n.failureText(context.getString(R.string.menu_beats_not_found), e)
}

suspend fun EditorState.markBeats(
    context: Context,
    band: BeatBand = BeatBand.All,
    mode: BeatMode = BeatMode.Beats,
    sensitivity: Float = 0.5f,
): Int {
    val layer = selectedId?.let(scene::layer)?.takeIf { it.soundUri != null } ?: error(AppText.get(R.string.edit_beats_select_layer))
    val path = groupPath
    val analysis = analyzeLayerBeats(context, scene, layer)
    val hits = analysis.pick(band, mode, sensitivity)
    if (groupPath != path) return 0
    return applyBeatMarkers(layer, hits, replaceInClip = false)
}
