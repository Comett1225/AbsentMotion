package app.absentmotion

import app.absentmotion.editor.BoneDynamicsSettings
import app.absentmotion.editor.withBoneDynamics
import app.absentmotion.editor.withLiveBoneDynamics
import app.absentmotion.editor.withoutLiveBoneDynamics
import app.absentmotion.model.Layer
import app.absentmotion.model.PropRef
import app.absentmotion.model.XmlNode
import app.absentmotion.model.keyframes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class BoneDynamicsTest {
    private val bone = PropRef(PropRef.Kind.Property, "bone.1.x")

    private fun layer() = Layer(XmlNode.parse(
        """<model id="1" startTime="0" endTime="2000"><property name="bone.1.x" type="float"><kf t="0" v="0"/><kf t="0.5" v="45"/><kf t="1" v="0"/></property></model>"""
    ))

    @Test fun bakesASpringThatLagsAndSettles() {
        val baked = layer().withBoneDynamics(bone, BoneDynamicsSettings(stiffness = 120f, damping = 6f, delayMs = 100))!!
        val keys = baked.element(bone)!!.keyframes
        assertTrue("bakes at a frame rate", keys.size > 30)
        assertEquals(0f, keys.first().v.toFloat(), 1e-3f)
        assertEquals(0f, keys.last().v.toFloat(), 1e-2f)
        val half = keys.first { abs(it.t - 0.25f) < 0.02f }
        assertTrue("the spring is behind the linear ramp at 500 ms", half.v.toFloat() < 20f)
        assertTrue("all samples are finite", keys.all { it.v.toFloat().isFinite() })
    }

    @Test fun aSingleKeyIsLeftAlone() {
        val single = Layer(XmlNode.parse(
            """<model id="1" startTime="0" endTime="2000"><property name="bone.1.x" type="float"><kf t="0" v="10"/></property></model>"""
        ))
        assertNull(single.withBoneDynamics(bone, BoneDynamicsSettings()))
    }

    @Test fun liveSettingsAreStoredOnTheModel() {
        val live = layer().withLiveBoneDynamics(BoneDynamicsSettings(stiffness = 120f, damping = 6f, delayMs = 100))
        assertEquals("1", live.propText("model.dynamics"))
        assertEquals("120.0", live.propText("model.dynamics.stiffness"))
        assertEquals("6.0", live.propText("model.dynamics.damping"))
        assertEquals("100", live.propText("model.dynamics.delay"))
        assertEquals("0", live.withoutLiveBoneDynamics().propText("model.dynamics"))
    }
}
