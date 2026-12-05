package app.absentmotion.audio

import app.absentmotion.model.Layer
import app.absentmotion.model.Scene
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioFxKeyframesTest {
    private val base: Layer = Scene.parse(
        """<scene width="100" height="100" fps="30" totalTime="2000"><audio id="1" startTime="0" endTime="2000" src="file:///a.wav"/></scene>"""
    ).layer(1)!!.withAudioEffects(listOf(AudioFx.of(FxKind.LowPass, "freq" to 500f)))

    @Test fun aKeyframedSettingChangesOverTime() {
        val freq = FxKind.LowPass.params.first { it.key == "freq" }
        val ref = audioFxRef(0, freq)
        fun Layer.at(t: Float) = Layer(node, t, t..t)
        val first = base.at(0f).withKeyframeToggled(ref, "500")
        val second = first.at(1f).withKeyframeToggled(ref, "500").at(1f).withValue(ref, "4000")
        val fx = second.audioEffects.single()
        assertNotNull(fx.keyed(freq))
        assertTrue(fx.animated)
        assertEquals(500f, fx.at(freq, 0f), 1f)
        assertEquals(4000f, fx.at(freq, 1f), 1f)
        val early = second.audioEffects.specAt(0f)!!.values
        val late = second.audioEffects.specAt(1f)!!.values
        assertTrue(early.toList() != late.toList())
    }

    @Test fun aPlainSettingStaysFixed() {
        val fx = base.audioEffects.single()
        assertNull(fx.keyed(FxKind.LowPass.params.first { it.key == "freq" }))
        assertEquals(base.audioEffects.spec()!!.values.toList(), base.audioEffects.specAt(0.7f)!!.values.toList())
    }
}
