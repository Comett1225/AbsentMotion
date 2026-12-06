package app.absentmotion.editor

import android.content.Context
import app.absentmotion.audio.PcmDecoder
import app.absentmotion.model.VideoTiming
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

internal suspend fun EditorState.applyBeatLink(
    context: Context,
    audioId: Long,
    targetId: Long,
    band: BeatBand,
    property: BeatProperty,
    strength: Float,
    markers: Boolean,
): Int {
    val audio = scene.layer(audioId)?.takeIf { it.kind == "audio" } ?: return 0
    val uri = audio.node["src"] ?: return 0
    if (scene.layer(targetId) == null) return 0
    val length = audio.endTime - audio.startTime
    if (length <= 0) return 0
    val timing = VideoTiming(audio)
    val fromMedia = timing.mediaMs(0.0).toInt().coerceAtLeast(0)
    val toMedia = timing.mediaMs(length.toDouble()).toInt()
    val beats = withContext(Dispatchers.IO) {
        runCatching { PcmDecoder(context, uri).use { analyzeBeats(it, band, fromMedia, toMedia) } }.getOrDefault(emptyList())
    }
    if (beats.isEmpty()) return 0
    val project = beats.map { beat ->
        Beat(audio.startTime + timing.localMs(beat.atMs.toDouble()).roundToInt(), beat.strength)
    }
    edit {
        var next = it.withBeatLink(targetId, project, property, strength)
        if (markers) next = next.withBookmarks(project.map { beat -> beat.atMs })
        next
    }
    return beats.size
}
