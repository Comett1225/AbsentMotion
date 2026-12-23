package app.absentmotion

import app.absentmotion.model.Layer
import app.absentmotion.model.PropRef
import app.absentmotion.model.XmlNode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class EaseOutsideKeysTest {
    private fun kf(t: String) = XmlNode("kf", mapOf("t" to t, "v" to "1.0"))

    private fun layer(at: Float, vararg keys: String): Layer {
        val base = shapeLayer(end = 1999, children = listOf(XmlNode("transform", children = listOf(XmlNode("rotation", children = keys.map(::kf))))))
        return base.copy(t = at, snap = at..at)
    }

    @Test fun playheadAfterLastKeyStillFindsTheSegment() {
        val l = layer(0.9f, "0.200000", "0.600000")
        assertNull(l.easing(PropRef.Rotation))
        assertEquals(0.4f, l.nearestStretchMiddle(PropRef.Rotation)!!, 1e-5f)
    }

    @Test fun playheadBeforeFirstKeyUsesFirstSegment() {
        assertEquals(0.4f, layer(0.05f, "0.200000", "0.600000", "0.900000").nearestStretchMiddle(PropRef.Rotation)!!, 1e-5f)
    }

    @Test fun oneKeyHasNoSegment() {
        assertNull(layer(0.5f, "0.200000").nearestStretchMiddle(PropRef.Rotation))
        assertNotNull(layer(0.5f, "0.2", "0.6").nearestStretchMiddle(PropRef.Rotation))
    }
}
