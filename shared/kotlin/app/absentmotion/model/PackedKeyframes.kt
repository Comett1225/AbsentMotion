package app.absentmotion.model

import kotlin.math.roundToInt

class PackedKeyframes private constructor(
    val count: Int,
    val arity: Int,
    val times: FloatArray,
    val values: FloatArray,
    private val easingCodes: IntArray,
    private val easings: List<String?>,
    private val fallback: List<Keyframe>?,
) {
    val isPacked: Boolean get() = fallback == null

    fun timeAt(index: Int): Float = if (fallback != null) fallback[index].t else times[index]

    fun valueAt(index: Int, channel: Int = 0): Float {
        if (fallback != null) return fallback[index].v.toFloatOrNull() ?: 0f
        return values[index * arity + channel]
    }

    fun easingAt(index: Int): String? {
        if (fallback != null) return fallback[index].e
        return easings[easingCodes[index]]
    }

    fun toKeyframes(): List<Keyframe> {
        if (fallback != null) return fallback
        val out = ArrayList<Keyframe>(count)
        for (i in 0 until count) {
            val base = i * arity
            val vText = if (arity == 1) {
                formatFloat(values[base])
            } else {
                buildString {
                    for (c in 0 until arity) {
                        if (c > 0) append(',')
                        append(formatFloat(values[base + c]))
                    }
                }
            }
            out.add(Keyframe(times[i], vText, easings[easingCodes[i]]))
        }
        return out
    }

    fun estimatedBytes(): Long {
        if (fallback != null) return fallback.size * 96L
        return times.size * 4L + values.size * 4L + easingCodes.size * 4L + easings.size * 32L
    }

    companion object {
        fun pack(frames: List<Keyframe>): PackedKeyframes {
            if (frames.isEmpty()) {
                return PackedKeyframes(0, 1, FloatArray(0), FloatArray(0), IntArray(0), listOf(null), null)
            }
            val parsedRows = ArrayList<FloatArray>(frames.size)
            var arity = -1
            for (kf in frames) {
                if (kf.gen != null || kf.extra.isNotEmpty()) {
                    return PackedKeyframes(frames.size, 0, FloatArray(0), FloatArray(0), IntArray(0), emptyList(), frames)
                }
                val parts = kf.v.split(',')
                if (arity == -1) arity = parts.size
                if (parts.size != arity || arity == 0) {
                    return PackedKeyframes(frames.size, 0, FloatArray(0), FloatArray(0), IntArray(0), emptyList(), frames)
                }
                val row = FloatArray(arity)
                for (c in 0 until arity) {
                    val f = parts[c].trim().toFloatOrNull()
                    if (f == null || !f.isFinite()) {
                        return PackedKeyframes(frames.size, 0, FloatArray(0), FloatArray(0), IntArray(0), emptyList(), frames)
                    }
                    row[c] = f
                }
                parsedRows.add(row)
            }
            val times = FloatArray(frames.size)
            val values = FloatArray(frames.size * arity)
            val easingCodes = IntArray(frames.size)
            val easingIndex = LinkedHashMap<String?, Int>()
            val easings = ArrayList<String?>()
            for (i in frames.indices) {
                val kf = frames[i]
                times[i] = kf.t
                val row = parsedRows[i]
                row.copyInto(values, destinationOffset = i * arity)
                val code = easingIndex.getOrPut(kf.e) {
                    easings.add(kf.e)
                    easings.lastIndex
                }
                easingCodes[i] = code
            }
            return PackedKeyframes(frames.size, arity, times, values, easingCodes, easings, null)
        }

        private fun formatFloat(v: Float): String {
            val rounded = v.roundToInt()
            return if (v == rounded.toFloat()) rounded.toString() else v.toString()
        }
    }
}
