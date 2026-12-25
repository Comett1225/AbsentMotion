package app.absentmotion.model

import kotlin.math.max
import kotlin.math.min

data class RasterCacheKey(val layerId: Long, val contentHash: Int, val width: Int, val height: Int)

class LayerRasterCache<V>(private val maxBytes: Long = 64L * 1024L * 1024L) {
    private class Entry<V>(val value: V, val bytes: Long)

    private val entries = LinkedHashMap<RasterCacheKey, Entry<V>>(64, 0.75f, true)
    private var usedBytes: Long = 0L
    var hits: Long = 0L
        private set
    var misses: Long = 0L
        private set

    @Synchronized fun get(key: RasterCacheKey): V? {
        val found = entries[key]
        if (found != null) {
            hits++
            return found.value
        }
        misses++
        return null
    }

    @Synchronized fun put(key: RasterCacheKey, value: V, bytes: Long) {
        if (bytes <= 0L || bytes > maxBytes) return
        entries.remove(key)?.let { usedBytes -= it.bytes }
        entries[key] = Entry(value, bytes)
        usedBytes += bytes
        val iter = entries.entries.iterator()
        while (usedBytes > maxBytes && iter.hasNext()) {
            val evicted = iter.next()
            usedBytes -= evicted.value.bytes
            iter.remove()
        }
    }

    @Synchronized fun invalidateLayer(layerId: Long) {
        val iter = entries.entries.iterator()
        while (iter.hasNext()) {
            val entry = iter.next()
            if (entry.key.layerId == layerId) {
                usedBytes -= entry.value.bytes
                iter.remove()
            }
        }
    }

    @Synchronized fun clear() {
        entries.clear()
        usedBytes = 0L
    }

    @Synchronized fun bytesUsed(): Long = usedBytes

    @Synchronized fun size(): Int = entries.size

    companion object {
        fun quantizedSize(sourceWidth: Int, sourceHeight: Int, displayWidth: Int, displayHeight: Int, step: Int = 64): Pair<Int, Int> {
            val sw = max(1, sourceWidth)
            val sh = max(1, sourceHeight)
            val targetW = min(sw, max(step, ((max(1, displayWidth) + step - 1) / step) * step))
            val targetH = min(sh, max(step, ((max(1, displayHeight) + step - 1) / step) * step))
            return targetW to targetH
        }
    }
}
