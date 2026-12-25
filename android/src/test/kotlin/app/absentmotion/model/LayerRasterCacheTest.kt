package app.absentmotion.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class LayerRasterCacheTest {
    @Test fun quantizesFourKMediaDownToDisplayBucket() {
        val (w, h) = LayerRasterCache.quantizedSize(3840, 2160, 200, 120, step = 64)
        assertEquals(256, w)
        assertEquals(128, h)
        val (sw, sh) = LayerRasterCache.quantizedSize(100, 80, 500, 500, step = 64)
        assertEquals(100, sw)
        assertEquals(80, sh)
    }

    @Test fun evictsLeastRecentlyUsedEntriesWithinByteBudget() {
        val cache = LayerRasterCache<String>(maxBytes = 100L)
        val k1 = RasterCacheKey(1L, 10, 256, 256)
        val k2 = RasterCacheKey(2L, 20, 256, 256)
        val k3 = RasterCacheKey(3L, 30, 256, 256)
        cache.put(k1, "a", 40L)
        cache.put(k2, "b", 40L)
        assertNotNull(cache.get(k1))
        cache.put(k3, "c", 40L)
        assertNull(cache.get(k2))
        assertNotNull(cache.get(k1))
        assertNotNull(cache.get(k3))
        assertEquals(80L, cache.bytesUsed())
        cache.invalidateLayer(1L)
        assertNull(cache.get(k1))
        assertEquals(40L, cache.bytesUsed())
    }
}
