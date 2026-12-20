package app.absentmotion.director

import app.absentmotion.model.Scene
import app.absentmotion.model.XmlNode

data class EdlSegment(
    val id: String,
    val clip: String,
    val srcInMs: Int,
    val srcOutMs: Int,
    val dstStartMs: Int,
    val dstEndMs: Int,
    val score: Float = 0.7f,
    val transition: String = "fade",
    val transitionMs: Int = 120,
)

data class DirectorEdl(
    val version: Int = 1,
    val format: String = "9:16",
    val width: Int = 1080,
    val height: Int = 1920,
    val fps: Int = 30,
    val style: String = "dynamic",
    val durationMs: Int,
    val bpm: Float = 120f,
    val beatsMs: List<Int> = emptyList(),
    val segments: List<EdlSegment>,
) {
    fun validate(): List<String> {
        val issues = ArrayList<String>()
        if (version != 1) issues.add("invalid_version")
        if (segments.isEmpty()) issues.add("empty_segments")
        for (seg in segments) {
            if (seg.dstStartMs < 0 || seg.dstEndMs <= seg.dstStartMs) issues.add("bad_dst:${seg.id}")
            if (seg.srcInMs < 0 || seg.srcOutMs <= seg.srcInMs) issues.add("bad_src:${seg.id}")
            if (beatsMs.isNotEmpty() && seg.dstEndMs != durationMs) {
                val nearest = beatsMs.minOf { kotlin.math.abs(it - seg.dstEndMs) }
                if (nearest > 50) issues.add("off_beat:${seg.id}:${seg.dstEndMs}")
            }
        }
        return issues
    }

    fun assembleScene(title: String = "director-$style"): Scene {
        val base = Scene.create(title, width, height, fps, durationMs)
        val layers = ArrayList<XmlNode>(segments.size)
        for ((index, seg) in segments.withIndex()) {
            val attrs = linkedMapOf(
                "id" to (index + 1).toString(),
                "label" to seg.id,
                "fillType" to "media",
                "fillVideo" to seg.clip,
                "inTime" to seg.srcInMs.toString(),
                "outTime" to seg.srcOutMs.toString(),
                "startTime" to seg.dstStartMs.toString(),
                "endTime" to seg.dstEndMs.toString(),
            )
            layers.add(XmlNode("shape", attrs))
        }
        return Scene(base.node.copy(children = base.node.children + layers))
    }
}
