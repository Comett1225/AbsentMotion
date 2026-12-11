package app.absentmotion.editor

import app.absentmotion.media.FaceSpot
import app.absentmotion.media.ObjectTracker
import app.absentmotion.media.RgbFrame
import kotlin.math.sqrt

internal const val OBJECT_EFFECT = "absent.objecttrack"
internal const val LOST_SECONDS = 1f

internal class ObjectPick(val frame: Int, val x: Float, val y: Float, val width: Float, val height: Float)

internal class ObjectFollow(val samples: List<Pair<Long, FaceSpot>>, val from: Long, val to: Long)

internal suspend fun followObject(
    pick: FacePick, width: Float, height: Float, wanted: List<Long>, lostAfter: Int, mediaWidth: Int, mediaHeight: Int, tracker: ObjectTracker,
    read: suspend (List<Long>, suspend (Long, RgbFrame) -> Unit) -> Unit,
    progress: suspend (Float) -> Unit = {},
): ObjectFollow {
    val all = (wanted + pick.pts).distinct().sorted()
    val runs = listOf(all.filter { it >= pick.pts }, all.filter { it <= pick.pts }.reversed())
    val total = runs.sumOf { it.size }.coerceAtLeast(1)
    val kept = HashMap<Long, FaceSpot>()
    val ends = LongArray(2) { if (it == 0) Long.MAX_VALUE else Long.MIN_VALUE }
    var done = 0
    for ((r, run) in runs.withIndex()) {
        var started = false
        var gap = 0
        var last = pick.pts
        for (batch in run.chunked(BATCH)) {
            if (gap > lostAfter) break
            val frames = HashMap<Long, RgbFrame>()
            read(batch.sorted()) { p, frame -> frames[p] = frame }
            for (p in batch) {
                if (gap > lostAfter) break
                val frame = frames[p]
                if (frame == null) {
                    gap++
                    continue
                }
                val sx = mediaWidth.toFloat() / frame.width
                val sy = mediaHeight.toFloat() / frame.height
                if (!started) {
                    tracker.start(frame, pick.spot.x / sx, pick.spot.y / sy, width / sx, height / sy)
                    kept[p] = pick.spot
                    started = true
                    continue
                }
                val box = tracker.track(frame)
                if (box.size < 5 || box[4] < ObjectTracker.KEEP) gap++ else {
                    kept[p] = FaceSpot(box[0] * sx, box[1] * sy, sqrt(box[2] * sx * box[3] * sy))
                    last = p
                    gap = 0
                }
            }
            done += batch.size
            progress(done.toFloat() / total)
        }
        if (gap > lostAfter) ends[r] = last
    }
    progress(1f)
    return ObjectFollow(kept.entries.sortedBy { it.key }.map { it.key to it.value }, ends[1], ends[0])
}
