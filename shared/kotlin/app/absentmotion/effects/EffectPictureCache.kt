package app.absentmotion.effects

internal class PictureLru(limitBytes: Int) {
    private val entries = object : LinkedHashMap<String, ByteArray>(16, 0.75f, true) {}
    private var limit = limitBytes.coerceAtLeast(0)
    private var bytes = 0

    val size: Int get() = synchronized(entries) { bytes }
    val count: Int get() = synchronized(entries) { entries.size }
    val limitBytes: Int get() = synchronized(entries) { limit }

    fun setLimit(value: Int) = synchronized(entries) {
        limit = value.coerceAtLeast(0)
        trim()
    }

    fun get(key: String): ByteArray? = synchronized(entries) {
        entries[key]
    }

    fun put(key: String, value: ByteArray): ByteArray {
        synchronized(entries) {
            entries.remove(key)?.let { bytes -= it.size }
            if (value.size > limit) {
                trim()
                return value
            }
            entries[key] = value
            bytes += value.size
            trim()
        }
        return value
    }

    fun remove(key: String) = synchronized(entries) {
        entries.remove(key)?.let { bytes -= it.size }
    }

    fun clear() = synchronized(entries) {
        entries.clear()
        bytes = 0
    }

    private fun trim() {
        val iterator = entries.entries.iterator()
        while (bytes > limit && iterator.hasNext()) {
            val entry = iterator.next()
            bytes -= entry.value.size
            iterator.remove()
        }
    }
}

internal object EffectPictureCache {
    val thumbs = PictureLru(EffectGalleryBudget.NormalPictureCacheBytes)

    fun applyProfile(profile: MemoryProfile) {
        thumbs.setLimit(EffectGalleryBudget.pictureCacheBytes(profile))
    }
}
