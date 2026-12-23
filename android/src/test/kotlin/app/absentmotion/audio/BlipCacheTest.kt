package app.absentmotion.audio

import app.absentmotion.model.XmlNode
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BlipCacheTest {
    @Test fun timesFollowTheLayerAndEffectIdentity() {
        val layer = XmlNode("text")
        val effect = XmlNode("effect")
        val cache = BlipCache(2)
        assertNull(cache.get(layer, effect))
        cache.put(layer, effect, floatArrayOf(0f, 0.5f))
        assertArrayEquals(floatArrayOf(0f, 0.5f), cache.get(layer, effect), 0f)
        assertNull(cache.get(XmlNode("text"), effect))
        cache.put(XmlNode("text"), effect, floatArrayOf(1f))
        cache.put(XmlNode("text"), effect, floatArrayOf(2f))
        assertNull(cache.get(layer, effect))
    }
}
