package app.absentmotion

import app.absentmotion.editor.CycleMode
import app.absentmotion.editor.CycleSettings
import app.absentmotion.editor.keyframedRefs
import app.absentmotion.editor.withCycleLoop
import app.absentmotion.editor.withRuntimeLoop
import app.absentmotion.editor.withoutRuntimeLoop
import app.absentmotion.model.Layer
import app.absentmotion.model.PropRef
import app.absentmotion.model.XmlNode
import app.absentmotion.model.keyframes
import app.absentmotion.model.retimed
import app.absentmotion.model.valueAt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
        assertEquals("step 1.0 0.0", keys[2].e)
        assertEquals(0.625f, keys[3].t, 1e-5f)
    }

    @Test fun elasticSetsTheCycleEnd() {
        val looped = layer().withCycleLoop(PropRef.Scale, CycleSettings(mode = CycleMode.Repeat, repeats = 2, elastic = true, elasticStrength = 0.5f))!!
        val keys = keysOf(looped)
        assertEquals(null, keys[1].e)
        assertTrue(keys[3].e.orEmpty().startsWith("elastic"))
    }

    @Test fun animationsWithoutEnoughKeysAreLeftAlone() {
        val single = Layer(XmlNode.parse(
            """<shape id="1" startTime="0" endTime="4000"><transform><scale><kf t="0" v="1,1"/></scale></transform></shape>"""
        ))
        assertEquals(null, single.withCycleLoop(PropRef.Scale, CycleSettings()))
    }

    @Test fun pingPongPlaysEachEasedSegmentBackwards() {
        val eased = Layer(XmlNode.parse(
            """<shape id="1" startTime="0" endTime="4000"><transform><scale><kf t="0" v="1,1"/><kf t="0.1" v="2,2" e="cubicBezier 0.4 0 1 1"/><kf t="0.2" v="3,3" e="reverse cubicBezier 0 0 0.6 1"/></scale></transform></shape>"""
        ))
        val keys = keysOf(eased.withCycleLoop(PropRef.Scale, CycleSettings(mode = CycleMode.PingPong, repeats = 1))!!)
        assertEquals(listOf(1f, 2f, 3f, 2f, 1f), keys.map { it.v.substringBefore(',').toFloat() })
        assertEquals("cubicBezier 0 0 0.6 1", keys[3].e)
        assertEquals("reverse cubicBezier 0.4 0 1 1", keys[4].e)
    }

    @Test fun copiesDropGeneratedTagsAndTheLastCycleIsKept() {
        val tagged = Layer(XmlNode.parse(
            """<shape id="1" startTime="0" endTime="3000"><transform><scale><kf t="0" v="1,1" gen="beatlink:5"/><kf t="0.333333" v="2,2" gen="beatlink:5"/></scale></transform></shape>"""
        ))
        val keys = keysOf(tagged.withCycleLoop(PropRef.Scale, CycleSettings(mode = CycleMode.Repeat, repeats = 3))!!)
        assertEquals(2, keys.count { it.gen != null })
        assertTrue(keys.last().t <= 1f)
        assertEquals(2f, keys.last().v.substringBefore(',').toFloat(), 1e-3f)
    }

    @Test fun runtimeLoopIsStoredOnTheProperty() {
        val live = layer().withRuntimeLoop(PropRef.Scale, CycleMode.PingPong, 250)!!
        assertEquals("pingpong", live.element(PropRef.Scale)!!["loop"])
        assertTrue((live.element(PropRef.Scale)!!["loopPause"]?.toFloatOrNull() ?: 0f) > 0f)
        assertNull(live.withoutRuntimeLoop(PropRef.Scale)!!.element(PropRef.Scale)!!["loop"])
    }

    @Test fun shownValueFollowsTheRuntimeLoop() {
        val repeat = XmlNode.parse("""<property name="radius" type="float" loop="repeat"><kf t="0" v="0"/><kf t="0.25" v="10"/></property>""")
        assertEquals(2f, repeat.valueAt(0.3f)!!.toFloat(), 1e-3f)
        val pingPong = XmlNode.parse("""<property name="radius" type="float" loop="pingpong"><kf t="0" v="0"/><kf t="0.25" v="10"/></property>""")
        assertEquals(8f, pingPong.valueAt(0.3f)!!.toFloat(), 1e-3f)
        val plain = XmlNode.parse("""<property name="radius" type="float"><kf t="0" v="0"/><kf t="0.25" v="10"/></property>""")
        assertEquals(10f, plain.valueAt(0.3f)!!.toFloat(), 1e-3f)
    }

    @Test fun effectParametersAreLoopable() {
        val effect = Layer(XmlNode.parse(
            """<shape id="1" startTime="0" endTime="4000"><effect id="absent.blur" owner="1"><property name="radius" type="float"><kf t="0" v="0"/><kf t="0.25" v="10"/></property></effect></shape>"""
        ))
        val ref = PropRef(PropRef.Kind.Effect, "radius", 0)
        assertTrue(effect.keyframedRefs().contains(ref))
        val keys = effect.element(ref)!!.keyframes
        val looped = effect.withCycleLoop(ref, CycleSettings(mode = CycleMode.Repeat, repeats = 2))!!
        assertTrue(looped.element(ref)!!.keyframes.size > keys.size)
    }

    @Test fun trimmingOrSplittingKeepsTheLoopPauseInMilliseconds() {
        val property = XmlNode("property", mapOf("name" to "location", "loopPause" to "0.05"))
        assertEquals(0.1f, property.retimed(0, 10_000, 5_000, 10_000)["loopPause"]!!.toFloat(), 1e-6f)
        assertEquals(0.025f, property.retimed(0, 10_000, 0, 20_000)["loopPause"]!!.toFloat(), 1e-6f)
        assertEquals(0.95f, property.retimed(0, 10_000, 9_900, 10_000)["loopPause"]!!.toFloat(), 1e-6f)
    }
}
