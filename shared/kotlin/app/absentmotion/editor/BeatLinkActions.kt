package app.absentmotion.editor

import android.content.Context
import app.absentmotion.audio.PcmDecoder
import app.absentmotion.model.VideoTiming
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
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
        runCatching { PcmDecoder(context, uri).use { analyzeBeats(it, band, fromMedia, toMedia) { isActive } } }.getOrDefault(emptyList())
    }
    if (beats.isEmpty()) return 0
    val project = beats.map { beat ->
        Beat(audio.startTime + timing.localMs(beat.atMs.toDouble()).roundToInt(), beat.strength)
    }
    var applied = 0
    edit {
        var next = it
        val existing = next.layer(audioId) ?: return@edit it
        for (record in existing.beatLinks) {
            if (record.targetId == targetId) next = next.unlinkBeatLink(audioId, record)
        }
        val target = next.layer(targetId) ?: return@edit next
        val keyedBefore = target.hasBeatKeys(property)
        val base = if (keyedBefore) null else target.beatBase(property) ?: return@edit next
        next = next.withBeatLink(targetId, project, property, strength, tag = beatTag(audioId))
        if (next.layer(targetId)?.hasBeatKeys(property) != true) return@edit next
        val record = BeatLinkRecord(targetId, property, band, strength, markers, project.map { beat -> beat.atMs }, base)
        next = next.update(audioId) { layer -> layer.withBeatLinkRecord(record) }
        if (markers) next = next.withBookmarks(project.map { beat -> beat.atMs })
        applied = beats.size
        next
    }
    return applied
}

internal fun EditorState.unlinkBeatLink(audioId: Long, record: BeatLinkRecord) {
    edit { it.unlinkBeatLink(audioId, record) }
}

internal fun EditorState.unlinkAllBeatLinks(audioId: Long): Int {
    val records = scene.layer(audioId)?.beatLinks.orEmpty()
    if (records.isEmpty()) return 0
    edit {
        var next = it
        for (record in records) next = next.unlinkBeatLink(audioId, record)
        next
    }
    return records.size
}
