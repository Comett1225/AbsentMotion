package app.absentmotion.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VersionCacheTest {
    @Test fun aVersionIsReusedUntilTheTtlExpires() {
        var now = 0L
        val cache = VersionCache(ttlNanos = 1_000, clock = { now })
        assertNull(cache.get("a"))
        cache.put("a", "v1")
        assertEquals("v1", cache.get("a"))
        now = 999
        assertEquals("v1", cache.get("a"))
        now = 1_000
        assertNull(cache.get("a"))
        cache.put("a", "v2")
        assertEquals("v2", cache.get("a"))
        cache.forget("a")
        assertNull(cache.get("a"))
    }
}
