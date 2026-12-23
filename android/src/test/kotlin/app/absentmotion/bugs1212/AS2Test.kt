package app.absentmotion.bugs1212

import app.absentmotion.editor.CycleMode
import app.absentmotion.editor.CycleSettings
import app.absentmotion.editor.MAX_LOOP_KEYS
import app.absentmotion.editor.changedMs
import app.absentmotion.editor.withCycleLoop
import app.absentmotion.editor.withRecordedPivot
import app.absentmotion.model.Layer
import app.absentmotion.model.PropRef
import app.absentmotion.model.XmlNode
import app.absentmotion.model.keyframes
import app.absentmotion.sceneOf
import app.absentmotion.shapeNode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class AS2Test {
    private fun prop(name: String, vararg keys: Pair<Float, String>, attrs: Map<String, String> = emptyMap()) =
        XmlNode(name, attrs, keys.map { (t, v) -> XmlNode("kf", linkedMapOf("t" to "$t", "v" to v)) })

    private fun layer(vararg props: XmlNode) = shapeNode(start = 0, end = 10_000, children = listOf(XmlNode("transform", children = props.toList())))

    @Test fun loopRefusesResultsOverTheKeyLimit() {
        val count = MAX_LOOP_KEYS / 16 + 1
        val keys = (0 until count).map { it.toFloat() / (count - 1) to "${it % 7},1" }.toTypedArray()
        val big = Layer(layer(prop("scale", *keys)))
        assertNull(big.withCycleLoop(PropRef.Scale, CycleSettings(mode = CycleMode.PingPong, repeats = 8)))
        assertNotNull(big.withCycleLoop(PropRef.Scale, CycleSettings(mode = CycleMode.Repeat, repeats = 2)))
    }

    @Test fun changedPivotSpanStopsAtTheUnchangedNeighbours() {
        val old = prop("pivot", 0f to "0,0,0", 0.2f to "0,0,0", 0.4f to "0,0,0", 0.6f to "0,0,0", 0.8f to "0,0,0", 1f to "0,0,0")
        val new = prop("pivot", 0f to "0,0,0", 0.2f to "0,0,0", 0.4f to "0,0,0", 0.5f to "5,0,0", 0.6f to "20,10,0", 0.8f to "0,0,0", 1f to "0,0,0")
        val host = Layer(layer(old))
        assertEquals(4000.0 to 8000.0, host.changedMs(old, new)!!.let { (a, b) -> Math.round(a).toDouble() to Math.round(b).toDouble() })
        assertEquals(0.0 to 0.0, host.changedMs(old, old))
        val firstMoved = prop("pivot", 0f to "9,0,0", 0.2f to "0,0,0", 0.4f to "0,0,0", 0.6f to "0,0,0", 0.8f to "0,0,0", 1f to "0,0,0")
        assertEquals(Double.NEGATIVE_INFINITY, host.changedMs(old, firstMoved)!!.first, 0.0)
        assertNull(host.changedMs(old, prop("pivot", 0f to "0,0,0", 1f to "1,0,0", attrs = mapOf("loop" to "repeat"))))
    }

    @Test fun recordedPivotKeepsLocationKeysOutsideTheChangeAndTheLayerInPlace() {
        val oldPivot = prop("pivot", 0f to "0,0,0", 0.2f to "0,0,0", 0.4f to "0,0,0", 0.6f to "0,0,0", 0.8f to "0,0,0", 1f to "0,0,0")
        val newPivot = prop("pivot", 0f to "0,0,0", 0.2f to "0,0,0", 0.4f to "0,0,0", 0.6f to "20,10,0", 0.8f to "0,0,0", 1f to "0,0,0")
        val location = prop("location", 0f to "0,0,0", 0.3f to "30,0,0", 0.9f to "90,0,0", 1f to "100,0,0")
        val before = sceneOf(layer(location, oldPivot))
        val after = before.withRecordedPivot(1, newPivot)
        val keys = after.layer(1)!!.element(PropRef.Location)!!.keyframes
        val original = location.keyframes
        assertEquals(original.first(), keys.first())
        assertEquals(original[1], keys.first { it.t == original[1].t })
        assertEquals(original[2], keys.first { it.t == original[2].t })
        assertEquals(original.last(), keys.last())
        for (ms in listOf(1000, 3500, 5000, 6000, 7000, 9500)) {
            val a = before.layerAt(1, ms)!!
            val b = after.layerAt(1, ms)!!
            assertEquals("x at $ms", a.location[0] - a.pivot[0], b.location[0] - b.pivot[0], 0.1f)
            assertEquals("y at $ms", a.location[1] - a.pivot[1], b.location[1] - b.pivot[1], 0.1f)
        }
    }
}
