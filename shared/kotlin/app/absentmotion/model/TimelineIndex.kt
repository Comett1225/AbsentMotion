package app.absentmotion.model

class TimelineIndex(layers: List<Layer>) {
    private val byStart: List<Layer> = layers.sortedBy { it.startTime }
    private val starts: IntArray = IntArray(byStart.size) { byStart[it].startTime }
    private val prefixMaxEnd: IntArray = IntArray(byStart.size).also { arr ->
        var best = Int.MIN_VALUE
        for (i in byStart.indices) {
            if (byStart[i].endTime > best) best = byStart[i].endTime
            arr[i] = best
        }
    }
    private val byId: Map<Long, Layer> = layers.associateBy { it.id }

    fun activeAt(timeMs: Int): List<Layer> {
        if (byStart.isEmpty()) return emptyList()
        val hi = upperBound(timeMs)
        if (hi <= 0) return emptyList()
        val out = ArrayList<Layer>()
        val hiddenCache = HashMap<Long, Boolean>()
        for (i in 0 until hi) {
            if (prefixMaxEnd[i] < timeMs) continue
            val layer = byStart[i]
            if (layer.endTime < timeMs) continue
            if (!isHiddenBySelfOrParent(layer, hiddenCache)) {
                out.add(layer)
            }
        }
        return out
    }

    private fun upperBound(timeMs: Int): Int {
        var lo = 0
        var hi = starts.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (starts[mid] <= timeMs) lo = mid + 1 else hi = mid
        }
        return lo
    }

    private fun isHiddenBySelfOrParent(layer: Layer, cache: MutableMap<Long, Boolean>): Boolean {
        cache[layer.id]?.let { return it }
        val seen = HashSet<Long>()
        var cur: Layer? = layer
        var hidden = false
        while (cur != null) {
            if (!seen.add(cur.id)) break
            val cached = cache[cur.id]
            if (cached != null) {
                hidden = cached
                break
            }
            if (cur.node["hidden"] == "true") {
                hidden = true
                break
            }
            val parentId = cur.node["parent"]?.toLongOrNull() ?: break
            cur = byId[parentId]
        }
        for (id in seen) cache[id] = hidden
        return hidden
    }
}
