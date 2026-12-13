package app.absentmotion.userbugs1213

import app.absentmotion.editor.BoneDynamicsSettings
import app.absentmotion.editor.boneBakeRefs
import app.absentmotion.editor.liveBoneDynamicsSettings
import app.absentmotion.editor.withBoneDynamics
import app.absentmotion.editor.withLiveBoneDynamics
import app.absentmotion.editor.withoutLiveBoneDynamics
import app.absentmotion.model.Layer
import app.absentmotion.model.PropRef
import app.absentmotion.model.XmlNode
import app.absentmotion.model.keyframes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class N4BoneDynamicsTest {
    private val boneX = PropRef.shape("bone.1.x")
    private val boneZ = PropRef.shape("bone.1.z")

    private fun layer() = Layer(XmlNode.parse(
        """<model id="1" startTime="0" endTime="2000"><property name="bone.1.x" type="float"><kf t="0" v="0"/><kf t="0.5" v="60"/><kf t="1" v="0"/></property></model>""",
    ))

    @Test fun rebakingAnAlreadyBakedBoneStillProducesUpdatedKeyframes() {
        val first = layer().withBoneDynamics(boneX, BoneDynamicsSettings(stiffness = 120f, damping = 6f, delayMs = 80))
        assertNotNull(first)
        val second = first!!.withBoneDynamics(boneX, BoneDynamicsSettings(stiffness = 40f, damping = 12f, delayMs = 150))
        assertNotNull(second)
        val k1 = first.element(boneX)!!.keyframes
        val k2 = second!!.element(boneX)!!.keyframes
        assertEquals(k1.size, k2.size)
        assertTrue(k1.zip(k2).any { (a, b) -> a.v != b.v })
    }

    @Test fun liveSettingsRoundTripAndBakeRefsFindKeyedSiblingAxis() {
        val base = layer()
        assertNull(base.liveBoneDynamicsSettings())
        val settings = BoneDynamicsSettings(stiffness = 140f, damping = 11f, delayMs = 130)
        val live = base.withLiveBoneDynamics(settings)
        assertEquals(settings, live.liveBoneDynamicsSettings())
        assertNull(live.withoutLiveBoneDynamics().liveBoneDynamicsSettings())
        assertEquals(listOf(boneX), base.boneBakeRefs(1, boneZ))
        assertEquals(listOf(boneX), base.boneBakeRefs(1, boneX))
    }
}
