package app.absentmotion

import app.absentmotion.editor.CycleMode
import app.absentmotion.editor.CycleSettings
import app.absentmotion.editor.withCycleLoop
import app.absentmotion.model.Layer
import app.absentmotion.model.PropRef
import app.absentmotion.model.XmlNode
import app.absentmotion.model.keyframes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CycleLoopTest {
    private fun layer() = Layer(XmlNode.parse(
        """<shape id="1" startTime="0" endTime="4000"><transform><scale><kf t="0" v="1,1"/><kf t="0.25" v="2,2"/></scale></transform></shape>"""
    ))

    private fun keysOf(layer: Layer) = layer.element(PropRef.Scale)!!.keyframes

    @Test fun repeatCopiesTheBlock() {
        val looped = layer().withCycleLoop(PropRef.Scale, CycleSettings(mode = CycleMode.Repeat, repeats = 3))!!
        val keys = keysOf(looped)
        assertEquals(6, keys.size)
        assertEquals(1f, keys[0].v.substringBefore(',').toFloat(), 1e-3f)
        assertEquals(2f, keys[1].v.substringBefore(',').toFloat(), 1e-3f)
        assertEquals(1f, keys[2].v.substringBefore(',').toFloat(), 1e-3f)
        assertEquals(2f, keys[3].v.substringBefore(',').toFloat(), 1e-3f)
        assertEquals(1f, keys[4].v.substringBefore(',').toFloat(), 1e-3f)
        assertEquals(2f, keys[5].v.substringBefore(',').toFloat(), 1e-3f)
        assertTrue(keys[2].t > keys[1].t)
    }

    @Test fun pingPongMirrorsTheBlock() {
        val looped = layer().withCycleLoop(PropRef.Scale, CycleSettings(mode = CycleMode.PingPong, repeats = 2))!!
        val keys = keysOf(looped)
        assertEquals(5, keys.size)
        assertEquals(listOf(0f, 0.25f, 0.5f, 0.75f, 1f), keys.map { it.t })
        assertEquals(listOf(1f, 2f, 1f, 2f, 1f), keys.map { it.v.substringBefore(',').toFloat() })
    }

    @Test fun pauseHoldsTheEndValue() {
        val looped = layer().withCycleLoop(PropRef.Scale, CycleSettings(mode = CycleMode.Repeat, repeats = 2, pauseMs = 500))!!
        val keys = keysOf(looped)
        assertEquals(4, keys.size)
        assertEquals(0.375f, keys[2].t, 1e-5f)
        assertTrue(keys[2].e.orEmpty().startsWith("step"))
        assertEquals(0.625f, keys[3].t, 1e-5f)
    }

    @Test fun elasticSetsTheCycleEnd() {
        val looped = layer().withCycleLoop(PropRef.Scale, CycleSettings(mode = CycleMode.Repeat, repeats = 2, elastic = true, elasticStrength = 0.5f))!!
        val keys = keysOf(looped)
        assertTrue(keys[1].e.orEmpty().startsWith("elastic"))
        assertTrue(keys[3].e.orEmpty().startsWith("elastic"))
    }

    @Test fun animationsWithoutEnoughKeysAreLeftAlone() {
        val single = Layer(XmlNode.parse(
            """<shape id="1" startTime="0" endTime="4000"><transform><scale><kf t="0" v="1,1"/></scale></transform></shape>"""
        ))
        assertEquals(null, single.withCycleLoop(PropRef.Scale, CycleSettings()))
    }
}
